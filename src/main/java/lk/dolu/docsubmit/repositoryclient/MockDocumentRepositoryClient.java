package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Placeholder Repository client: logs what it would send and simulates
 * network latency, so the async handoff path can be built, tested and
 * demoed before the real Central Document Repository endpoint exists.
 * <p>
 * Replace with a real implementation (e.g. one that builds the ITI-65
 * transaction Bundle and POSTs it to the Repository's FHIR endpoint) by
 * providing a different @Component/@Primary bean — nothing that calls
 * {@link DocumentRepositoryClient} needs to change.
 * <p>
 * Set {@code repository.mock.fail-rate} (0.0–1.0) in application.yml to
 * simulate intermittent failures for testing the retry/sweep logic.
 */
@Component
public class MockDocumentRepositoryClient implements DocumentRepositoryClient {

    private static final Logger log = LoggerFactory.getLogger(MockDocumentRepositoryClient.class);

    private final double failRate;

    public MockDocumentRepositoryClient(@Value("${repository.mock.fail-rate:0.0}") double failRate) {
        this.failRate = failRate;
    }

    @Override
    public void submit(String documentId, DocumentSubmissionRequest request) throws DocumentRepositorySubmissionException {
        log.info("[MOCK REPOSITORY] Would submit documentId={} patientPhn={} documentType={} ({}) contentType={} size={}B to Central Document Repository",
                documentId, request.getPatientPhn(), request.getDocumentTypeCode(), request.getDocumentTypeDisplay(),
                request.getContentType(), request.getContentBase64() == null ? 0 : request.getContentBase64().length());

        try {
            Thread.sleep(300); // simulate network latency
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        if (failRate > 0 && Math.random() < failRate) {
            throw new DocumentRepositorySubmissionException(
                    "Mock Repository simulated failure for documentId=" + documentId);
        }

        log.info("[MOCK REPOSITORY] Accepted documentId={}", documentId);
    }
}
