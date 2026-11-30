# Document Submission Service

HHIMS-facing document submission API. One endpoint, plain JSON in and out —
no FHIR, no ITI-65 shape here. The Adapter is responsible for taking the
accepted submission and building/sending the ITI-65 transaction Bundle to the
Document Repository.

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
- H2 console: `http://localhost:8080/h2-console` (JDBC URL: `jdbc:h2:file:./data/document-submissions`)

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

**What happens after acceptance** — building the ITI-65 transaction Bundle
(`Patient`, `Binary`, `DocumentReference`, `List`/SubmissionSet) and
submitting it to the Document Repository — is the **Adapter's** job, not this
service's. This API does not build or send any FHIR resource.

### `GET /document` — admin / audit view

Every call to `/document/submit` (accepted or rejected) is persisted and
listed here, most recent first. The file content itself is **not** stored,
only its type and size.

Optional filters: `?status=success|error`, `?patientPhn=...`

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
  config/WebConfig.java                       — CORS
  controller/DocumentSubmissionController.java — POST /document/submit, GET /document
  controller/EmrContextController.java        — demo EMR context + document-type picklist
  dto/DocumentSubmissionRequest.java          — request payload
  dto/DocumentSubmissionResponse.java         — plain success response
  dto/ErrorResponse.java                      — plain error response
  entity/DocumentSubmission.java              — persisted audit record
  repository/DocumentSubmissionRepository.java
src/main/resources/
  application.yml
  static/index.html   — submission form
  static/admin.html   — audit log / admin view
```
