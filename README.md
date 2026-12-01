# Document Submission Service

HHIMS-facing document submission API. This service **is** the Adapter: it
accepts a document from HHIMS synchronously (plain JSON in and out — no FHIR,
no ITI-65 shape on this side), then builds/sends the ITI-65 transaction
Bundle to the Central Document Repository **asynchronously**, on a
background thread, after already responding to HHIMS. A slow or unreachable
Repository never blocks or delays the HHIMS-facing response.

## Run it

Requires Java 21+ and Maven.

```bash
mvn clean package
java -jar target/document-submission-service.jar
```

The service starts on port **8080**.

- Submission form: `http://localhost:8080/`
- Admin / audit log: `http://localhost:8080/admin.html`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- H2 console: off by default (see "Security notes" below). With
  `--spring.profiles.active=local`: `http://localhost:8080/h2-console`
  (JDBC URL: `jdbc:h2:file:./data/document-submissions`)

## Security notes

None of these endpoints currently require authentication — that's a
deliberate, temporary choice (no auth scheme has been decided yet), not an
oversight. A few things are hardened regardless:

- **H2 console is disabled by default** (`spring.h2.console.enabled: false`)
  — it's a full DB admin UI and unsafe to expose with no auth in front of
  it. Enable it locally only, via `--spring.profiles.active=local`
  (`application-local.yml`); never in the deployed container.
- **CORS is closed by default** (`cors.allowed-origins` is empty). The
  bundled form/admin page is same-origin and works regardless. Set
  `CORS_ALLOWED_ORIGINS` (comma-separated) only if a caller on a different
  origin needs to call the API directly.
- **Every submission is audited, including ones rejected by validation**
  (e.g. a missing required field) — these previously fell through a gap
  where Spring's `@Valid` handling bypassed the audit log entirely.

Before this handles real traffic from outside a trusted network, add
authentication in front of `/document/submit` (e.g. an API key for HHIMS)
and the admin/Swagger/H2 endpoints (e.g. basic auth) — this was deferred by
design, not forgotten.

## Endpoints

### `POST /document/submit`

HHIMS submits a document with its simple fields. Returns a plain JSON
acknowledgement — not a FHIR Bundle.

```json
{
  "patientPhn": "123456",
  "authorName": "SLMC-12345",
  "facilityName": "Colombo South Teaching Hospital",
  "encounterId": "ENC-2026-00482",
  "documentTypeCode": "18842-5",
  "documentTypeDisplay": "Discharge summary",
  "title": "discharge_summary.pdf",
  "contentType": "application/pdf",
  "contentBase64": "<base64-encoded file content>"
}
```

Response `200`:

```json
{ "status": "success", "documentId": "...", "message": "Document accepted for submission" }
```

Response `400` on missing/invalid fields:

```json
{ "status": "error", "message": "contentBase64 is not valid base64" }
```

Of these fields, only `documentTypeCode`/`documentTypeDisplay` (the user's
document-type choice) and the file itself are genuine user actions.
`patientPhn` (PHN Number), `authorName` (Provider ID), `facilityName`
(Facility ID) and `encounterId` (Encounter ID) are auto-filled from the
EMR/HHIMS session context.

`documentTypeCode`/`documentTypeDisplay` are optional — a submission without
a selected document type is still accepted (stored with a null type).

**What happens after acceptance** — building the ITI-65 transaction Bundle
(`Patient`, `Binary`, `DocumentReference`, `List`/SubmissionSet) and
submitting it to the Central Document Repository — happens **asynchronously**
on a background thread pool (`HandoffService`), after this response has
already been returned to HHIMS. See "Async handoff to the Repository" below.

### `GET /document` — admin / audit view

Every call to `/document/submit` (accepted or rejected) is persisted and
listed here, most recent first, along with the outcome of its handoff to the
Repository. The file content itself is **not** stored, only its type and
size.

Optional filters: `?status=success|error`, `?patientPhn=...`

## Async handoff to the Central Document Repository

After a submission is accepted and persisted, `POST /document/submit`
returns to HHIMS immediately. Separately, `HandoffService.handOffAsync(...)`
runs on its own thread pool (`handoffExecutor`, 2–8 threads) and calls
`DocumentRepositoryClient.submit(...)` — the real ITI-65/FHIR build-and-send
goes here. It retries up to 3 times with a short backoff before giving up.

Each `DocumentSubmission` row tracks the outcome independently of the HHIMS
acceptance status:

| Field | Meaning |
|---|---|
| `handoffStatus` | `pending` (not yet attempted/in flight), `sent`, `failed`, or `null` (submission itself was rejected — no handoff attempted) |
| `handoffAttempts` | how many attempts were made |
| `handoffMessage` | outcome detail, e.g. the Repository's rejection reason |
| `lastHandoffAt` | when the status was last updated |

**Recovery sweep**: every 5 minutes, any row still `pending` more than 10
minutes after being received (e.g. the service restarted mid-flight) is
flagged `failed` with an explanatory message. The file content is never
persisted (see above), so this sweep **cannot resend the file** — it only
surfaces the stuck submission on the admin page so someone can arrange a
resubmission from HHIMS.

**The real ITI-65 transformation is implemented** in `Iti65BundleBuilder` +
`FhirDocumentRepositoryClient` (the default `DocumentRepositoryClient` bean):
it builds the transaction Bundle (`Patient` + `Binary` + `DocumentReference`
+ `List`/SubmissionSet, with `urn:uuid` cross-references) from the accepted
submission and POSTs it as `application/fhir+json` to
`repository.fhir.base-url`.

That URL is a **placeholder** (`https://repository.example.invalid/fhir`)
until the real Central Document Repository endpoint is known — set it via
the `REPOSITORY_FHIR_BASEURL` environment variable or
`--repository.fhir.base-url=...`. Until then, every handoff will fail with a
clear connection error (visible in `handoffMessage` on the admin page), which
is expected. Authentication (e.g. a bearer token) still needs to be added to
`FhirDocumentRepositoryClient` once the Repository's security requirements
are known.

Set `repository.use-mock: true` (env var `REPOSITORY_USE-MOCK`, or
`--repository.use-mock=true`) to use `MockDocumentRepositoryClient` instead —
it only logs what it would send and never makes a real HTTP call, useful for
local testing without a reachable Repository. It can simulate intermittent
failures via `repository.mock.fail-rate` (0.0–1.0), for exercising the
retry/sweep logic.

### `GET /emr-context`, `GET /emr-context/document-types`

Mocked EMR/HHIMS session context and the LOINC document-type picklist, used
only to auto-fill the standalone demo form. Swap for the real session source
when embedding the form inside HHIMS.

## Persistence

Submissions are stored in a file-based H2 database (`./data/document-submissions.mv.db`),
so the audit log survives restarts. To move to Postgres/MySQL later, change
the `spring.datasource.*` properties in `application.yml` and the driver
dependency in `pom.xml`.

## Project layout

```
src/main/java/lk/dolu/docsubmit/
  DocumentSubmissionServiceApplication.java   — Spring Boot entry point
  config/WebConfig.java                       — configurable CORS (closed by default)
  config/AsyncConfig.java                     — @EnableAsync/@EnableScheduling + handoffExecutor pool
  controller/DocumentSubmissionController.java — POST /document/submit, GET /document
  controller/EmrContextController.java        — demo EMR context + document-type picklist
  dto/DocumentSubmissionRequest.java          — request payload
  dto/DocumentSubmissionResponse.java         — plain success response
  dto/ErrorResponse.java                      — plain error response
  entity/DocumentSubmission.java              — persisted audit + handoff-status record
  repository/DocumentSubmissionRepository.java
  service/HandoffService.java                 — @Async handoff + @Scheduled recovery sweep
  repositoryclient/DocumentRepositoryClient.java        — seam to the Central Document Repository
  repositoryclient/Iti65BundleBuilder.java              — builds the real ITI-65 transaction Bundle
  repositoryclient/FhirDocumentRepositoryClient.java    — default impl: builds + POSTs the Bundle
  repositoryclient/MockDocumentRepositoryClient.java    — opt-in (repository.use-mock=true), logs only
  repositoryclient/DocumentRepositorySubmissionException.java
src/main/resources/
  application.yml       — defaults (H2 console off, CORS closed)
  application-local.yml — local-dev overrides (H2 console on)
  static/index.html   — submission form
  static/admin.html   — audit log / admin view, with handoff status
```
