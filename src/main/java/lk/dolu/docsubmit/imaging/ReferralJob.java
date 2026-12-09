package lk.dolu.docsubmit.imaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/** One referral: a request to push a study from this hospital's Orthanc to the Central Orthanc. */
@Entity
@Table(name = "referral_job")
public class ReferralJob {
    public static final String QUEUED = "queued", PUSHING = "pushing", FAILED = "failed", ON_CENTRAL = "on-central";

    @Id @Column(length = 64, nullable = false) private String id;
    @Column(length = 64, nullable = false) private String studyUid;
    @Column(length = 64, nullable = false) private String phn;
    @Column(length = 16, nullable = false) private String status;
    @Column(length = 1000) private String message;
    @Column(length = 500) private String reason;
    @Column(length = 64) private String orthancStudyId;
    @Column(length = 64) private String orthancJobId;
    private int attempts;
    @Column(nullable = false) private OffsetDateTime createdAt;
    @Column(nullable = false) private OffsetDateTime updatedAt;

    protected ReferralJob() {}

    public ReferralJob(String id, String studyUid, String phn, String reason, OffsetDateTime now) {
        this.id = id; this.studyUid = studyUid; this.phn = phn; this.reason = reason;
        this.status = QUEUED; this.createdAt = now; this.updatedAt = now;
    }

    public String getId() { return id; }
    public String getStudyUid() { return studyUid; }
    public String getPhn() { return phn; }
    public String getStatus() { return status; }
    public String getMessage() { return message; }
    public String getReason() { return reason; }
    public String getOrthancStudyId() { return orthancStudyId; }
    public String getOrthancJobId() { return orthancJobId; }
    public int getAttempts() { return attempts; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }

    void attempt() { attempts++; }
    void update(String status, String message, OffsetDateTime now) { this.status = status; this.message = message; this.updatedAt = now; }
    void pushStarted(String orthancStudyId, String orthancJobId, OffsetDateTime now) {
        this.orthancStudyId = orthancStudyId; this.orthancJobId = orthancJobId;
        update(PUSHING, null, now);
    }
}
