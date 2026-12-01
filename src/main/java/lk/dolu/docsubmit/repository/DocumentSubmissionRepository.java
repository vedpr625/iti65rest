package lk.dolu.docsubmit.repository;

import lk.dolu.docsubmit.entity.DocumentSubmission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.List;

public interface DocumentSubmissionRepository extends JpaRepository<DocumentSubmission, String> {

    List<DocumentSubmission> findAllByOrderByReceivedAtDesc();

    List<DocumentSubmission> findByStatusOrderByReceivedAtDesc(String status);

    List<DocumentSubmission> findByPatientPhnOrderByReceivedAtDesc(String patientPhn);

    /** Rows whose handoff never completed (crashed before/during the async attempt) — the sweep's target. */
    List<DocumentSubmission> findByHandoffStatusAndReceivedAtBefore(String handoffStatus, OffsetDateTime cutoff);
}
