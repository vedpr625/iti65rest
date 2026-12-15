package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Bearer token for vami-plain-fhir. When {@code imaging.vami.token-url}, {@code client-id} and
 * {@code client-secret} are set, a token is fetched from the identity provider with the OAuth2
 * client-credentials grant and renewed shortly before it expires (Keycloak access tokens last
 * minutes, so a fixed token stops working). Otherwise the optional static
 * {@code imaging.vami.token} is used, or no token at all (vami dev profile).
 */
@Component
public class VamiTokenProvider {
    private static final Logger log = LoggerFactory.getLogger(VamiTokenProvider.class);
    private static final long RENEW_BEFORE_MS = 30_000;

    private final String tokenUrl, clientId, clientSecret, staticToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private String cached;
    private long expiresAtMs;

    public VamiTokenProvider(
            @Value("${imaging.vami.token-url:}") String tokenUrl,
            @Value("${imaging.vami.client-id:}") String clientId,
            @Value("${imaging.vami.client-secret:}") String clientSecret,
            @Value("${imaging.vami.token:}") String staticToken) {
        this.tokenUrl = tokenUrl; this.clientId = clientId; this.clientSecret = clientSecret; this.staticToken = staticToken;
    }

    /** The token to send, or null when none is configured. Never throws. */
    public synchronized String bearer() {
        if (tokenUrl == null || tokenUrl.isBlank() || clientId == null || clientId.isBlank()) {
            return staticToken == null || staticToken.isBlank() ? null : staticToken;
        }
        long now = System.currentTimeMillis();
        if (cached != null && now < expiresAtMs - RENEW_BEFORE_MS) return cached;
        try {
            String form = "grant_type=client_credentials&client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret);
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) throw new IllegalStateException("token endpoint answered " + r.statusCode());
            JsonNode j = mapper.readTree(r.body());
            cached = j.path("access_token").asText(null);
            expiresAtMs = now + j.path("expires_in").asLong(60) * 1000;
            if (cached == null) throw new IllegalStateException("no access_token in response");
        } catch (Exception e) {
            log.warn("Could not obtain a vami token: {}", e.getMessage());   // keep the old one if any; the call then fails visibly with 401
        }
        return cached;
    }

    private static String enc(String s) { return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8); }
}
