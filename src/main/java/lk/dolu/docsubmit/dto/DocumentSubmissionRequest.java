package lk.dolu.docsubmit.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Plain, HHIMS-facing submission payload. Not FHIR-shaped — this is simply
 * what the "Submit clinical document" form sends.
 * <p>
 * Of these fields, only documentTypeCode / documentTypeDisplay (the user's
 * document-type choice) and the file itself (title, contentType, contentBase64)
 * are genuine user actions. patientPhn, authorName, facilityName and
 * encounterId are auto-filled from the EMR/HHIMS session context — shown to
 * the user as "PHN Number", "Provider ID", "Facility ID" and "Encounter ID"
 * respectively, read-only, not typed by the user.
 * <p>
 * Building the ITI-65 transaction Bundle (Patient, Binary, DocumentReference,
 * List/SubmissionSet) and submitting it to the Document Repository is NOT
 * done here — that is the Adapter's responsibility, downstream of this API.
 */
public class DocumentSubmissionRequest {

    @Schema(description = "PHN Number — patient's national Patient Health Number, from EMR context.",
            example = "123456", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String patientPhn;

    @Schema(description = "Provider ID — the logged-in clinician's identifier, from EMR context.",
            example = "SLMC-12345", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String authorName;

    @Schema(description = "Facility ID — the current facility, from EMR context.",
            example = "Colombo South Teaching Hospital", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String facilityName;

    @Schema(description = "Encounter ID, from EMR context.",
            example = "ENC-2026-00482", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String encounterId;

    @Schema(description = "LOINC code for the document type — user-selected. Optional.",
            example = "18842-5")
    private String documentTypeCode;

    @Schema(description = "Human-readable display text for the LOINC document type code — user-selected. Optional.",
            example = "Discharge summary")
    private String documentTypeDisplay;

    @Schema(description = "Document title / file name.", example = "discharge_summary.pdf")
    private String title;

    @Schema(description = "MIME type of the uploaded document content.",
            example = "application/pdf", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String contentType;

    @Schema(description = "Base64-encoded document content (the uploaded file) — user action.",
            requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank
    private String contentBase64;

    /**
     * The date/time the document was created or the clinical event occurred, in ISO-8601 format
     * (e.g. "2024-11-15" or "2024-11-15T14:30:00Z"). Optional — when supplied, stored as
     * DocumentReference.context.period.start in the ITI-65 Bundle, so the BFF can show the
     * actual document/event date in the timeline rather than the submission timestamp.
     * When absent the BFF falls back to DocumentReference.date (indexing time).
     */
    /**
     * The date/time the document was created or the clinical event occurred, in ISO-8601 format
     * (e.g. "2024-11-15" or "2024-11-15T14:30:00Z"). Optional — when supplied, stored as
     * DocumentReference.context.period.start in the ITI-65 Bundle, so the BFF can show the
     * actual document/event date in the timeline rather than the submission timestamp.
     * When absent the BFF falls back to DocumentReference.date (indexing time).
     */
    @Schema(description = "Date/time the document was created or the clinical event occurred (ISO-8601 date or date-time). " +
            "When supplied, stored as DocumentReference.context.period.start in the ITI-65 Bundle. " +
            "Examples: \"2024-11-15\" or \"2024-11-15T14:30:00Z\". Optional.",
            example = "2024-11-15T14:30:00Z")
    @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}(T.*)?$",
             message = "uploadDateTime must be an ISO-8601 date or date-time (e.g. '2024-11-15' or '2024-11-15T14:30:00Z')")
    private String uploadDateTime;

    public String getPatientPhn() { return patientPhn; }
    public void setPatientPhn(String patientPhn) { this.patientPhn = patientPhn; }

    public String getAuthorName() { return authorName; }
    public void setAuthorName(String authorName) { this.authorName = authorName; }

    public String getFacilityName() { return facilityName; }
    public void setFacilityName(String facilityName) { this.facilityName = facilityName; }

    public String getEncounterId() { return encounterId; }
    public void setEncounterId(String encounterId) { this.encounterId = encounterId; }

    public String getDocumentTypeCode() { return documentTypeCode; }
    public void setDocumentTypeCode(String documentTypeCode) { this.documentTypeCode = documentTypeCode; }

    public String getDocumentTypeDisplay() { return documentTypeDisplay; }
    public void setDocumentTypeDisplay(String documentTypeDisplay) { this.documentTypeDisplay = documentTypeDisplay; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }

    public String getContentBase64() { return contentBase64; }
    public void setContentBase64(String contentBase64) { this.contentBase64 = contentBase64; }

    public String getUploadDateTime() { return uploadDateTime; }
    public void setUploadDateTime(String uploadDateTime) { this.uploadDateTime = uploadDateTime; }
}
