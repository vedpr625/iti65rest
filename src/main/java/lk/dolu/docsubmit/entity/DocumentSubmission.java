package lk.dolu.docsubmit.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

/**
 * A persisted record of one call to POST /document/submit — both successful
 * and rejected calls are recorded, so the admin page shows a full audit trail
 * of what HHIMS sent, not just what succeeded.
 * <p>
 * The actual file content (contentBase64) is deliberately NOT stored here —
 * only contentType and contentLength are kept, to keep this table small and
 * because the file itself is the Adapter's concern once handed off, not an
 * audit-log concern.
 */
@Entity
@Table(name = "document_submission")
public class DocumentSubmission {

    @Id
    private String documentId;

    private String patientPhn;
    private String authorName;
    private String facilityName;
    private String encounterId;
    private String documentTypeCode;
    private String documentTypeDisplay;
    private String title;
    private String contentType;
    private long contentLength;

    /** "success" or "error". */
    @Column(nullable = false)
    private String status;

    @Lob
    private String message;

    @Column(nullable = false)
    private OffsetDateTime receivedAt;

    public DocumentSubmission() {
    }

    public DocumentSubmission(String documentId, String patientPhn, String authorName, String facilityName,
                               String encounterId, String documentTypeCode, String documentTypeDisplay,
                               String title, String contentType, long contentLength,
                               String status, String message, OffsetDateTime receivedAt) {
        this.documentId = documentId;
        this.patientPhn = patientPhn;
        this.authorName = authorName;
        this.facilityName = facilityName;
        this.encounterId = encounterId;
        this.documentTypeCode = documentTypeCode;
        this.documentTypeDisplay = documentTypeDisplay;
        this.title = title;
        this.contentType = contentType;
        this.contentLength = contentLength;
        this.status = status;
        this.message = message;
        this.receivedAt = receivedAt;
    }

    public String getDocumentId() { return documentId; }
    public void setDocumentId(String documentId) { this.documentId = documentId; }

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

    public long getContentLength() { return contentLength; }
    public void setContentLength(long contentLength) { this.contentLength = contentLength; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public OffsetDateTime getReceivedAt() { return receivedAt; }
    public void setReceivedAt(OffsetDateTime receivedAt) { this.receivedAt = receivedAt; }
}
