package lk.dolu.docsubmit.controller;

import lk.dolu.docsubmit.dto.ErrorResponse;
import lk.dolu.docsubmit.imaging.ReferralJob;
import lk.dolu.docsubmit.imaging.ReferralService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Referral API: push a study to the Central Orthanc and follow the job. */
@RestController
@RequestMapping("/api/imaging/referrals")
@ConditionalOnProperty(name = "imaging.orthanc.enabled", havingValue = "true")
public class ReferralController {
    public record Request(String referralId, String studyInstanceUid, String phn, String reason) {}
    public record View(String referralId, String studyInstanceUid, String phn, String status, String message, int attempts,
                       String createdAt, String updatedAt) {
        static View of(ReferralJob j) {
            return new View(j.getId(), j.getStudyUid(), j.getPhn(), j.getStatus(), j.getMessage(), j.getAttempts(),
                    j.getCreatedAt().toString(), j.getUpdatedAt().toString());
        }
    }

    private final ReferralService service;
    public ReferralController(ReferralService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<View> raise(@RequestBody Request r) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(View.of(service.start(r.referralId(), r.studyInstanceUid(), r.phn(), r.reason())));
    }
    @GetMapping("/{id}") public View status(@PathVariable String id) { return View.of(service.get(id)); }
    @PostMapping("/{id}/retry") public ResponseEntity<View> retry(@PathVariable String id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(View.of(service.retry(id)));
    }
    @GetMapping public List<View> list() { return service.recent().stream().map(View::of).toList(); }

    @ExceptionHandler(ReferralService.ReferralException.class)
    ResponseEntity<ErrorResponse> failed(ReferralService.ReferralException e) {
        return ResponseEntity.status(e.status).body(new ErrorResponse(e.getMessage()));
    }
}
