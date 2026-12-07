package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP client that pushes a new imaging-study pointer to the National Record
 * Locator (record-locator-b6) via {@code POST /pointer-events}.
 *
 * <p>The RL runs in {@code dev} profile in the local stack (no JWT required).
 * For production deployments, set {@code imaging.rl.token} to a static bearer
 * token obtained via Keycloak {@code client_credentials}, or swap this for a
 * token-refreshing OAuth2 client. The token is sent as {@code Authorization:
 * Bearer …} and is blank by default (dev profile accepts anonymous calls).
 *
 * <p>Only active when {@code imaging.orthanc.enabled=true} (same gate as
 * {@link OrthancPoller}).
 */
@Component
@ConditionalOnProperty(name = "imaging.orthanc.enabled", havingValue = "true", matchIfMissing = false)
public class RecordLocatorClient {

    private static final Logger log = LoggerFactory.getLogger(RecordLocatorClient.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String pointerEventsUrl;

    public RecordLocatorClient(
            ObjectMapper objectMapper,
            @Value("${imaging.rl.base-url}") String rlBaseUrl,
            @Value("${imaging.rl.token:}") String rlToken) {
        this.objectMapper = objectMapper;
        String base = rlBaseUrl.endsWith("/") ? rlBaseUrl.substring(0, rlBaseUrl.length() - 1) : rlBaseUrl;
        this.pointerEventsUrl = base + "/pointer-events";

        RestClient.Builder builder = RestClient.builder();
        if (rlToken != null && !rlToken.isBlank()) {
            builder.defaultHeader("Authorization", "Bearer " + rlToken);
        }
        this.restClient = builder.build();
    }

    /**
     * POSTs a {@code PointerEventRequest} to the RL. Returns true when the
     * pointer was accepted (201 Created or 200 OK / already known). Returns
     * false on any error so the caller can log and continue without aborting
     * the poll cycle.
     */
    public boolean push(PointerEventPayload payload) {
        try {
            String body = objectMapper.writeValueAsString(toMap(payload));
            restClient.post()
                    .uri(pointerEventsUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        byte[] bytes = res.getBody().readAllBytes();
                        String responseBody = new String(bytes);
                        throw new RuntimeException("RL returned " + res.getStatusCode().value()
                                + " for study " + payload.id() + ": "
                                + (responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody));
                    })
                    .toBodilessEntity();
            return true;
        } catch (Exception e) {
            log.warn("record-locator push failed for study {}: {}", payload.id(), e.getMessage());
            return false;
        }
    }

    /** Maps the payload record to the JSON shape record-locator-b6's PointerEventRequest expects. */
    private Map<String, Object> toMap(PointerEventPayload p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id",           p.id());
        m.put("phn",          p.phn());
        if (p.patientName() != null) m.put("patientName", p.patientName());
        m.put("resourceType", p.resourceType());
        m.put("docTypeLoinc", p.docTypeLoinc());
        m.put("contentType",  p.contentType());
        m.put("contentUrl",   p.contentUrl());
        m.put("facilityHin",  p.facilityHin());
        if (p.facilityName() != null) m.put("facilityName", p.facilityName());
        return m;
    }
}
