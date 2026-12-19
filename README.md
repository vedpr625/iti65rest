# Document Submission Service

HHIMS-facing document submission API. This service **is** the Adapter: it
accepts a document from HHIMS synchronously (plain JSON in and out — no FHIR,
no ITI-65 shape on this side), then builds/sends the ITI-65 transaction
Bundle to the Central Document Repository. By default the answer to HHIMS is
given **after** the Repository has taken the document (`handoff.synchronous: true`),
so `success` is never a false one: if the Repository cannot be reached the
service answers `503`, and if it rejects the document `422`, and nothing is
stored. Set `HANDOFF_SYNCHRONOUS=false` for the earlier behaviour (acknowledge
first, hand off on a background thread with retries).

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

### Authentication

`POST /document/submit` and `GET /document` (and `GET /document/{id}`, if
added later) require a JWT **bearer token**, issued by the same Keycloak
realm used across the stack (`bundle-5`), validated via Spring Security's
OAuth2 Resource Server support — the same pattern `vami-plain-fhir` uses,
not the simpler header-trust model `vami-fhir-bff` uses.

Authorization is scope-based, following the stack's `<service>:read` /
`<service>:write` convention:

| Endpoint | Method | Required scope |
|---|---|---|
| `/document/submit` | `POST` | `docsubmit:write` |
| `/document`, `/document/**` | `GET` | `docsubmit:read` |

A request with no token, an invalid/expired token, or a token missing the
required scope gets a `401`/`403` with a standard
`WWW-Authenticate: Bearer` challenge header — no stack trace, no leaked
detail.

Get a token the same way documented for `vami-plain-fhir`'s Keycloak setup —
client-credentials grant against the realm:

```bash
curl -s -X POST \
  'https://keycloak.registry.dev.internal.asthrahealthtech.com/realms/bundle-5/protocol/openid-connect/token' \
  -d 'grant_type=client_credentials' \
  -d 'client_id=<your-client-id>' \
  -d 'client_secret=<your-client-secret>' \
  | jq -r .access_token
```

...then call the API with `-H "Authorization: Bearer $TOKEN"`, or paste the
token into Swagger UI's "Authorize" button (`http://localhost:8080/swagger-ui.html`).

The Keycloak issuer is configurable via `IDP_ISSUER_URI` (defaults to the
`bundle-5` realm above) — `spring.security.oauth2.resourceserver.jwt.issuer-uri`
in `application.yml`.

**What's deliberately left open (no token needed):**
- Static reference pages (`/`, `/index.html`, `/admin.html`) and API docs
  (`/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**`) — they make their
  own unauthenticated browser `fetch()` calls with no login flow, so they
  cannot call the now-locked-down real API as-is. **They're reference/demo
  tools only now, not production-usable without manually attaching a token**
  (e.g. via curl or Swagger's "Authorize" button).
- `/emr-context`, `/emr-context/**` — returns only hardcoded mock/demo data
  (fake PHN, fake facility name, a LOINC picklist), explicitly documented as
  a stand-in for "what the HHIMS session already knows." No real data, so no
  reason to gate it.

**Local development without Keycloak:** run with `--spring.profiles.active=dev`
to bypass auth entirely (`permitAll()` on every endpoint). A loud startup
warning is logged when this profile is active, specifically so it's hard to
miss if it's ever accidentally left on in a non-dev environment. **Never run
the `dev` profile in production or on the deployed VM.**

### Other hardening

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

## Endpoints

### `POST /document/submit`

HHIMS submits a document with its simple fields. Returns a plain JSON
acknowledgement — not a FHIR Bundle.

```json
{
  "patientPhn": "123456",
  "authorName": "SLMC-12345",
  "facilityName": "Colombo South Teaching Hospital",
  "authorId": "SLMC-12345",
  "facilityCode": "HIN-0001",
  "encounterId": "ENC-2026-00482",
  "documentTypeCode": "18842-5",
  "documentTypeDisplay": "Discharge summary",
  "title": "discharge_summary.pdf",
  "contentType": "application/pdf",
  "contentBase64": "<base64-encoded file content>",
  "accessionNumbers": ["CR2612090001", "CR2612090002"],
  "studyInstanceUids": ["1.2.826.0.1.3680043.2.1125.1.1234", "1.2.826.0.1.3680043.2.1125.1.1235"]
}
```

Response `200`:

```json
{ "status": "success", "documentId": "...", "message": "Document accepted and stored by the Document Repository" }
```

Response `503` when the Document Repository cannot be reached (nothing was stored, submit again),
and `422` when it rejected the submission (for example a duplicate `masterIdentifier`):

```json
{ "status": "error", "message": "The Document Repository could not be reached or is not responding; nothing was stored. Submit the document again." }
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

`authorId` (the provider licence number) is optional. When sent it goes into the bundle as the author identifier
so a Record Locator that checks the client registry can verify the practitioner. `authorName` stays the display text.

`facilityCode` (the facility's HIN, 1-32 letters, digits, `.`, `-`, `_`) is optional. It is sent to the
Repository as `DocumentReference.context.facilityType.coding.code`, which is what the Record Locator's
`facility=` filter matches. When a request leaves it out, the service's `ADAPTER_FACILITY_CODE` setting is used if set.

`documentTypeCode`/`documentTypeDisplay` are optional — a submission without
a selected document type is still accepted (stored with a null type).

**Sending to vami when vami requires authentication.** The hand-off to vami carries a bearer token when one is configured, using the same settings as the imaging poller: `IMAGING_VAMI_TOKEN_URL`, `IMAGING_VAMI_CLIENT_ID` and `IMAGING_VAMI_CLIENT_SECRET` (a renewing client-credentials token; the Keycloak client needs the `vami:write` scope), or a fixed `IMAGING_VAMI_TOKEN`. With none set no Authorization header is sent, as before, so a vami that enforces authentication answers 401 and the submission shows handoff status `failed`.

**Linking a report to its imaging studies (optional).** `accessionNumbers`
and `studyInstanceUids` are optional lists (one report can cover several
procedures). HHIMS already holds both for each procedure and sends them to the
PACS worklist, so the study carries the same values. They are stored on the
document as `DocumentReference.context.related` (the MHD form of the XDS
`referenceIdList`; IHE ITI TF-3 4.2.3.2.28) as identifier-only references with
the system `urn:ihe:iti:xds:2013:accession` or
`urn:ihe:iti:xds:2016:studyInstanceUID`, so a viewer can match the report to its
studies by identifier. Rules (400 on failure): at most 20 entries per list, no
duplicates, no null entries; a StudyInstanceUID is dotted-numeric (no leading
zeros) and at most 64 characters; an accession number is 1 to 16 characters with
no backslash or control characters. The studies do not have to exist yet.

Two things to know:
* The links are **not** part of the document's identity (`masterIdentifier`). A
  resubmission of the same file with different links is treated as a replay of
  the first by the Repository, and the new links are not added. Send the lists
  with the first submission.
* A viewer must only show a linked study when it belongs to the same patient as
  the report. The identifiers come from the sender and are not checked here.

**What happens after acceptance** — building the ITI-65 transaction Bundle
(`Patient`, `Binary`, `DocumentReference`, `List`/SubmissionSet) and
submitting it to the Central Document Repository — happens, by default, **before** the response is returned (`handoff.synchronous: true`): one attempt with a 3 s
connect and 20 s read timeout, recorded in `GET /document`. With `HANDOFF_SYNCHRONOUS=false` it happens
**asynchronously** on a background thread pool (`HandoffService`) after the response. See "Async handoff to the Repository" below (asynchronous mode).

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

### Idempotency (duplicate-submission protection)

The IHE ITI-65 transaction itself defines no retry/dedup mechanism — only a
`.hash`/`.size` integrity check on document content, which is a different
concern. `vami-plain-fhir` (the real Repository) already implements real
dedup on its side, keyed on `DocumentReference.masterIdentifier`
(`PointerFactory.ensure()`): the same `masterIdentifier` + same content
replays idempotently (`200`, no duplicate created); same `masterIdentifier` +
different content is rejected (`409 Conflict`,
`XDSDuplicateUniqueIdInRegistry`).

So this Adapter's job is to populate `masterIdentifier` correctly, not to
build a separate dedup mechanism of its own. `Iti65BundleBuilder` sets:

- **`masterIdentifier.system`** — a configurable OID placeholder
  (`adapter.home-community-id`, env var `ADAPTER_HOME_COMMUNITY_ID`,
  defaulting to `urn:oid:2.25.100000000000000000000000000000000000001`)
  representing this Adapter's "home community," matching the
  `urn:oid:...`-shaped convention `vami-plain-fhir` validates against. No
  stack-wide `HOME_COMMUNITY_ID` convention exists for an external sender
  like this one, so it's independently configurable.
- **`masterIdentifier.value`** — derived from submission content
  (`"adapter-" + SHA-256(patientPhn|encounterId|documentTypeCode|contentBase64)`),
  not an HHIMS-sent header. A retried HHIMS submission with identical
  content produces the same value (safe replay); a genuinely different
  document produces a different one. **Accepted trade-off:** two distinct
  documents sharing identical `patientPhn` + `encounterId` +
  `documentTypeCode` + bytes would collide and be treated as a replay — judged
  acceptable since that combination describes the same document in practice.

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
  config/SecurityConfig.java                  — JWT/OAuth2 resource server, scope-based authorization
  config/OpenApiConfig.java                   — lets Swagger UI's "Authorize" button send a bearer token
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
