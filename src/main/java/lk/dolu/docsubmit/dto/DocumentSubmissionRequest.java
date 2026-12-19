package lk.dolu.docsubmit.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.HashSet;
import java.util.List;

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

    @Schema(description = "Facility code (HIN) of the current facility, for example HIN-0001. Optional: when it is "
            + "left out the service's configured default (ADAPTER_FACILITY_CODE) is used, if any. It lets the Record "
            + "Locator filter and group documents by facility code.",
            example = "HIN-0001")
    @Pattern(regexp = "^[A-Za-z0-9._-]{1,32}$", message = "facilityCode must be 1-32 letters, digits, dot, dash or underscore")
    private String facilityCode;

    @Schema(description = "Provider licence number (for example SLMC-12345) in the provider registry. Optional; when given "
            + "it is sent as the author identifier so a Record Locator that checks practitioners can verify it.",
            example = "SLMC-12345")
    @Size(max = 64, message = "authorId must be at most 64 characters")
    @Pattern(regexp = "^[^\\p{Cntrl}]*$", message = "authorId must not contain control characters")
    private String authorId;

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

    /**
     * DICOM accession numbers of the procedures this document reports on. Optional. One report can
     * cover several procedures, so this is a list. Carried as DocumentReference.context.related
     * (the MHD form of the XDS referenceIdList) with the identifier system
     * {@code urn:ihe:iti:xds:2013:accession}, so a viewer can match the report to its imaging studies.
     * An accession number is a DICOM SH value: at most 16 characters, no backslash, no control characters.
     */
    @Schema(description = "DICOM accession numbers of the procedures this document reports on (optional, at most 20, "
            + "each up to 16 characters). Lets the viewer show the report together with its imaging studies.",
            example = "[\"CR2612090001\", \"CR2612090002\"]")
    @Size(max = MAX_LINKS, message = "accessionNumbers may hold at most 20 entries")
    private List<@NotNull(message = "accessionNumbers must not contain null entries") @Pattern(regexp = "^[^\\\\\\p{Cntrl}]{1,16}$",
            message = "each accession number must be 1 to 16 characters, with no backslash or control characters") String> accessionNumbers;

    /**
     * DICOM StudyInstanceUIDs of the imaging studies this document reports on. Optional; a list for the
     * same reason. Carried as DocumentReference.context.related with the identifier system
     * {@code urn:ihe:iti:xds:2016:studyInstanceUID}. The studies need not exist in the PACS yet.
     */
    @Schema(description = "DICOM StudyInstanceUIDs of the imaging studies this document reports on (optional, at most 20, "
            + "each a dotted-numeric UID of up to 64 characters). The studies need not exist yet.",
            example = "[\"1.2.826.0.1.3680043.2.1125.1.1234\", \"1.2.826.0.1.3680043.2.1125.1.1235\"]")
    @Size(max = MAX_LINKS, message = "studyInstanceUids may hold at most 20 entries")
    private List<@NotNull(message = "studyInstanceUids must not contain null entries") @Pattern(regexp = "^(0|[1-9][0-9]*)(\\.(0|[1-9][0-9]*))*$",
            message = "each studyInstanceUid must be a dotted-numeric DICOM UID (digits and dots, no leading zeros)")
            @Size(max = 64, message = "each studyInstanceUid must be at most 64 characters") String> studyInstanceUids;

    public static final int MAX_LINKS = 20;

    public String getPatientPhn() { return patientPhn; }
    public void setPatientPhn(String patientPhn) { this.patientPhn = patientPhn; }

    public String getAuthorName() { return authorName; }
    public void setAuthorName(String authorName) { this.authorName = authorName; }

    public String getFacilityCode() { return facilityCode; }
    public void setFacilityCode(String facilityCode) { this.facilityCode = facilityCode; }

    public String getAuthorId() { return authorId; }
    public void setAuthorId(String authorId) { this.authorId = authorId; }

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

    public List<String> getAccessionNumbers() { return accessionNumbers; }
    public void setAccessionNumbers(List<String> accessionNumbers) { this.accessionNumbers = accessionNumbers; }

    public List<String> getStudyInstanceUids() { return studyInstanceUids; }
    public void setStudyInstanceUids(List<String> studyInstanceUids) { this.studyInstanceUids = studyInstanceUids; }

    @JsonIgnore
    @Schema(hidden = true)
    @AssertTrue(message = "accessionNumbers must not contain duplicates")
    public boolean isAccessionNumbersDistinct() { return distinct(accessionNumbers); }

    @JsonIgnore
    @Schema(hidden = true)
    @AssertTrue(message = "studyInstanceUids must not contain duplicates")
    public boolean isStudyInstanceUidsDistinct() { return distinct(studyInstanceUids); }

    private static boolean distinct(List<String> l) {
        return l == null || new HashSet<>(l).size() == l.size();
    }
}
