package lk.dolu.docsubmit.service;

import lk.dolu.docsubmit.config.ServiceClock;
import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import lk.dolu.docsubmit.entity.DocumentSubmission;
import lk.dolu.docsubmit.repository.DocumentSubmissionRepository;
import lk.dolu.docsubmit.repositoryclient.DocumentRepositoryClient;
import lk.dolu.docsubmit.repositoryclient.DocumentRepositorySubmissionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Sends an accepted submission on to the Central Document Repository,
 * off the HTTP request thread, and tracks the outcome on the same
 * {@link DocumentSubmission} row via handoffStatus/handoffMessage/handoffAttempts.
 * <p>
 * The file content (contentBase64) is never persisted, so this only works
 * while the original request's in-memory {@link DocumentSubmissionRequest}
 * is still reachable — i.e. within the async task kicked off from the
 * controller. If the JVM crashes before that task runs or completes, the
 * file is gone; recoverStuckHandoffs() below can only detect and flag that,
 * not resend it.
 */
@Service
public class HandoffService {

    private static final Logger log = LoggerFactory.getLogger(HandoffService.class);

    /** How many attempts within a single async task before giving up and marking failed. */
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF_MS = 1000;

    /** Rows still "pending" after this long never got a handoff attempt (e.g. crash before the async task ran). */
    private static final long STUCK_AFTER_MINUTES = 10;

    private final DocumentSubmissionRepository repository;
    private final DocumentRepositoryClient repositoryClient;

    public HandoffService(DocumentSubmissionRepository repository, DocumentRepositoryClient repositoryClient) {
        this.repository = repository;
        this.repositoryClient = repositoryClient;
    }

    /**
     * Fired right after the controller persists an accepted submission and
     * returns its response to HHIMS. Not transactional with that persist —
     * by design, so a slow/failing Repository can never hold up or roll back
     * the synchronous HHIMS-facing response.
     */
    @Async("handoffExecutor")
    public void handOffAsync(String documentId, DocumentSubmissionRequest request) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                repositoryClient.submit(documentId, request);
                markResult(documentId, "sent", attempt, "Accepted by Central Document Repository");
                return;
            } catch (DocumentRepositorySubmissionException e) {
                log.warn("Handoff attempt {}/{} failed for documentId={}: {}", attempt, MAX_ATTEMPTS, documentId, e.getMessage());

                // A 4xx means the Repository looked at this exact request and
                // definitively rejected it (e.g. 409 masterIdentifier collision
                // with different content, or a 400 non-conformant Bundle).
                // Retrying sends the identical Bundle again and gets the
                // identical rejection -- it only delays reaching "failed" and
                // adds noise to the log. Only a connection failure, timeout,
                // or a 5xx (the Repository's own transient trouble) is worth
                // the retry/backoff below.
                if (e.isNonRetryable()) {
                    markResult(documentId, "failed", attempt,
                            "Repository rejected this submission (not retried -- retrying would get the same "
                                    + "rejection): " + e.getMessage());
                    return;
                }
                if (attempt == MAX_ATTEMPTS) {
                    markResult(documentId, "failed", attempt, "Repository unreachable/erroring after " + MAX_ATTEMPTS + " attempts: " + e.getMessage());
                    return;
                }
                sleep(RETRY_BACKOFF_MS * attempt);
            } catch (Exception e) {
                // Unexpected error (not a declared Repository rejection) — don't silently retry forever on a bug.
                log.error("Unexpected error during handoff for documentId={}", documentId, e);
                markResult(documentId, "failed", attempt, "Unexpected error: " + e.getMessage());
                return;
            }
        }
    }

    /** Result of one synchronous hand-off. */
    public record Outcome(boolean sent, boolean nonRetryable, Integer httpStatus, String message) { }

    /**
     * Sends the submission to the Repository now, on the caller's thread, with a single attempt, and
     * records the result. Used so the answer to HHIMS tells the truth: it is only "success" when the
     * Repository actually took the document. On failure the submission row is marked as an error and
     * nothing is retried in the background, so the caller can simply submit again.
     */
    public Outcome handOffNow(String documentId, DocumentSubmissionRequest request) {
        try {
            repositoryClient.submit(documentId, request);
            markResult(documentId, "sent", 1, "Accepted by Central Document Repository");
            return new Outcome(true, false, null, "Accepted by Central Document Repository");
        } catch (DocumentRepositorySubmissionException e) {
            log.warn("Synchronous handoff failed for documentId={}: {}", documentId, e.getMessage());
            markFailed(documentId, e.isNonRetryable()
                    ? "Repository rejected this submission: " + e.getMessage()
                    : "Repository unreachable or erroring: " + e.getMessage());
            return new Outcome(false, e.isNonRetryable(), e.httpStatus(), e.getMessage());
        } catch (Exception e) {
            log.error("Unexpected error during synchronous handoff for documentId={}", documentId, e);
            markFailed(documentId, "Unexpected error: " + e.getMessage());
            return new Outcome(false, false, null, "Unexpected error");
        }
    }

    @Transactional
    void markFailed(String documentId, String message) {
        repository.findById(documentId).ifPresent(record -> {
            record.setStatus("error");
            record.setMessage(message);
            record.setHandoffStatus("failed");
            record.setHandoffAttempts(1);
            record.setHandoffMessage(message);
            record.setLastHandoffAt(now());
            repository.save(record);
        });
    }

    @Transactional
    void markResult(String documentId, String handoffStatus, int attempts, String message) {
        repository.findById(documentId).ifPresent(record -> {
            record.setHandoffStatus(handoffStatus);
            record.setHandoffAttempts(attempts);
            record.setHandoffMessage(message);
            record.setLastHandoffAt(now());
            repository.save(record);
        });
    }

    /**
     * Safety net, not a resend mechanism: catches submissions whose handoff
     * never started or finished (e.g. the app restarted mid-flight) and
     * flags them "failed" with an explanatory message, since the file
     * content is gone and cannot be resent automatically.
     */
    @Scheduled(fixedDelay = 5 * 60 * 1000) // every 5 minutes
    @Transactional
    public void recoverStuckHandoffs() {
        OffsetDateTime cutoff = now().minusMinutes(STUCK_AFTER_MINUTES);
        List<DocumentSubmission> stuck = repository.findByHandoffStatusAndReceivedAtBefore("pending", cutoff);
        for (DocumentSubmission record : stuck) {
            log.warn("Submission {} stuck in pending handoff since {} — flagging failed (file content cannot be resent)",
                    record.getDocumentId(), record.getReceivedAt());
            record.setHandoffStatus("failed");
            record.setHandoffMessage("Handoff never completed (likely a service restart mid-flight). " +
                    "File content is not retained, so this cannot be retried automatically — resubmission from HHIMS is required.");
            record.setLastHandoffAt(now());
            repository.save(record);
        }
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ServiceClock.ZONE);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
