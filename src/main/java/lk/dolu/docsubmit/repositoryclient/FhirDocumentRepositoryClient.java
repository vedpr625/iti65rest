package lk.dolu.docsubmit.repositoryclient;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.hl7.fhir.r4.model.Bundle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;

/**
 * Real Adapter &rarr; Central Document Repository client: builds the ITI-65
 * transaction Bundle for the accepted submission and POSTs it as
 * application/fhir+json to the Repository's FHIR base URL.
 * <p>
 * This is the default {@link DocumentRepositoryClient} bean (used whenever
 * {@code repository.use-mock} is not set to {@code true} -- see
 * {@link MockDocumentRepositoryClient}). {@code repository.fhir.base-url} is
 * a placeholder until the real Repository endpoint is known; calls will
 * fail with a clear connection error until it's set to the real URL. When
 * {@code imaging.vami.token-url}/{@code client-id}/{@code client-secret} (or a static
 * {@code imaging.vami.token}) are set, the call carries a bearer token; with none set it
 * sends no Authorization header, as before.
 */
@Component
@ConditionalOnProperty(name = "repository.use-mock", havingValue = "false", matchIfMissing = true)
public class FhirDocumentRepositoryClient implements DocumentRepositoryClient {

    private static final Logger log = LoggerFactory.getLogger(FhirDocumentRepositoryClient.class);

    private final Iti65BundleBuilder bundleBuilder;
    private final RestClient restClient;
    private final IParser fhirJsonParser;
    private final String baseUrl;
    /** Same renewing client-credentials token the imaging poller uses; none configured means no header (vami dev profile). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private lk.dolu.docsubmit.imaging.VamiTokenProvider tokenProvider;

    public FhirDocumentRepositoryClient(
            Iti65BundleBuilder bundleBuilder,
            @Value("${repository.fhir.base-url:https://repository.example.invalid/fhir}") String baseUrl) {
        this.bundleBuilder = bundleBuilder;
        this.baseUrl = baseUrl;
        // A caller (HHIMS) now waits for this call, so it must not hang: fail within a few seconds.
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(20000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.fhirJsonParser = FhirContext.forR4().newJsonParser().setPrettyPrint(false);
    }

    @Override
    public void submit(String documentId, DocumentSubmissionRequest request) throws DocumentRepositorySubmissionException {
        Bundle bundle;
        try {
            bundle = bundleBuilder.build(request);
        } catch (Exception e) {
            // A transformation bug is not a transient Repository failure -- don't
            // let HandoffService retry something that will fail identically 3 times.
            throw new DocumentRepositorySubmissionException(
                    "Failed to build ITI-65 Bundle for documentId=" + documentId + ": " + e.getMessage(), e);
        }

        String json = fhirJsonParser.encodeResourceToString(bundle);
        log.debug("Submitting ITI-65 Bundle for documentId={} ({} bytes) to {}", documentId, json.length(), baseUrl);

        String bearer = tokenProvider == null ? null : tokenProvider.bearer();
        try {
            restClient.post()
                    .uri(baseUrl)
                    .headers(h -> { if (bearer != null) h.setBearerAuth(bearer); })
                    .contentType(MediaType.parseMediaType("application/fhir+json"))
                    .body(json)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        // Read the body BEFORE throwing -- the Repository's
                        // OperationOutcome (e.g. "SubmissionSet (List) is missing
                        // its ihe-sourceId extension", or "XDSDuplicateUniqueIdInRegistry"
                        // for a masterIdentifier collision) is the one piece of
                        // information that actually explains a rejection. Losing
                        // it down to just the status code was a real gap found
                        // while debugging ITI-65 conformance: HandoffService could
                        // only ever report e.g. "Repository returned 400 BAD_REQUEST"
                        // on the admin page, with no way to tell a missing-extension
                        // bug from a transient failure without re-reading the
                        // Repository's own source/logs by hand.
                        String body;
                        try {
                            body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        } catch (Exception readFailure) {
                            body = "(could not read response body: " + readFailure.getMessage() + ")";
                        }
                        throw new DocumentRepositoryHttpException(res.getStatusCode().value(), body, documentId);
                    })
                    .toBodilessEntity();
        } catch (DocumentRepositoryHttpException e) {
            throw new DocumentRepositorySubmissionException(e.getMessage(), e.httpStatus, e);
        } catch (RestClientException e) {
            throw new DocumentRepositorySubmissionException(
                    "Could not reach Central Document Repository at " + baseUrl + ": " + e.getMessage(), e);
        }

        log.info("ITI-65 Bundle accepted by Central Document Repository for documentId={}", documentId);
    }

    /** Internal unchecked wrapper so onStatus's lambda (which can't throw checked exceptions) can signal a failure. */
    private static class DocumentRepositoryHttpException extends RuntimeException {
        final int httpStatus;

        DocumentRepositoryHttpException(int httpStatus, String responseBody, String documentId) {
            super("Repository returned " + httpStatus + " for documentId=" + documentId
                    + (responseBody == null || responseBody.isBlank() ? "" : ": " + truncate(responseBody)));
            this.httpStatus = httpStatus;
        }

        /** Bounded so a huge/garbled error body can't bloat handoffMessage (a @Lob column, but still). */
        private static String truncate(String s) {
            return s.length() > 2000 ? s.substring(0, 2000) + "...(truncated)" : s;
        }
    }
}
