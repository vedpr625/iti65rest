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
 * only contentType and contentLength are kept, to keep this table small.
 * This also means the recovery sweep below cannot resend a lost file after a
 * crash; it can only flag the row as failed for someone to chase up a
 * resubmission with HHIMS.
 * <p>
 * {@code status} records whether HHIMS's submission itself was accepted
 * ("success"/"error"). {@code handoffStatus} is a separate axis: whether this
 * Adapter has successfully forwarded an accepted submission on to the
 * Central Document Repository ("pending"/"sent"/"failed"). Only
 * {@code status = success} rows ever get a handoff attempted.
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

    /** "pending", "sent" or "failed" — null for rows where status != success (no handoff attempted). */
    private String handoffStatus;

    @Lob
    private String handoffMessage;

    private int handoffAttempts;

    private OffsetDateTime lastHandoffAt;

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

    public String getHandoffStatus() { return handoffStatus; }
    public void setHandoffStatus(String handoffStatus) { this.handoffStatus = handoffStatus; }

    public String getHandoffMessage() { return handoffMessage; }
    public void setHandoffMessage(String handoffMessage) { this.handoffMessage = handoffMessage; }

    public int getHandoffAttempts() { return handoffAttempts; }
    public void setHandoffAttempts(int handoffAttempts) { this.handoffAttempts = handoffAttempts; }

    public OffsetDateTime getLastHandoffAt() { return lastHandoffAt; }
    public void setLastHandoffAt(OffsetDateTime lastHandoffAt) { this.lastHandoffAt = lastHandoffAt; }
}
