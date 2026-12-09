package lk.dolu.docsubmit.imaging;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface ReferralJobRepository extends JpaRepository<ReferralJob, String> {
    Optional<ReferralJob> findFirstByStudyUidOrderByCreatedAtDesc(String studyUid);
    List<ReferralJob> findTop50ByOrderByCreatedAtDesc();
}
