package lk.dolu.docsubmit.dto;

/** Plain success response — not a FHIR Bundle, not a transaction-response. */
public class DocumentSubmissionResponse {
    private final String status;
    private final String documentId;
    private final String message;

    public DocumentSubmissionResponse(String status, String documentId, String message) {
        this.status = status;
        this.documentId = documentId;
        this.message = message;
    }

    public String getStatus() { return status; }
    public String getDocumentId() { return documentId; }
    public String getMessage() { return message; }
}
