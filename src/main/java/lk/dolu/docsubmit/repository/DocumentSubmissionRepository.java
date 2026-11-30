package lk.dolu.docsubmit.repository;

import lk.dolu.docsubmit.entity.DocumentSubmission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DocumentSubmissionRepository extends JpaRepository<DocumentSubmission, String> {

    List<DocumentSubmission> findAllByOrderByReceivedAtDesc();

    List<DocumentSubmission> findByStatusOrderByReceivedAtDesc(String status);

    List<DocumentSubmission> findByPatientPhnOrderByReceivedAtDesc(String patientPhn);
}
