package lk.dolu.docsubmit.repositoryclient;

import com.sun.net.httpserver.HttpServer;
import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import lk.dolu.docsubmit.imaging.VamiTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** The hand-off to vami carries the bearer token when one is configured, and no Authorization header otherwise. */
class FhirDocumentRepositoryClientAuthTest {

    private static DocumentSubmissionRequest req() {
        DocumentSubmissionRequest r = new DocumentSubmissionRequest();
        r.setPatientPhn("1234567890"); r.setAuthorName("A"); r.setFacilityName("F"); r.setEncounterId("E1");
        r.setDocumentTypeCode("18842-5"); r.setDocumentTypeDisplay("Discharge summary"); r.setTitle("t.pdf");
        r.setContentType("application/pdf"); r.setContentBase64(Base64.getEncoder().encodeToString("x".getBytes()));
        return r;
    }

    private String sentAuthorization(VamiTokenProvider provider) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>("(none)");
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            String a = ex.getRequestHeaders().getFirst("Authorization");
            seen.set(a == null ? "(none)" : a);
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, -1); ex.close();
        });
        s.start();
        try {
            var client = new FhirDocumentRepositoryClient(new Iti65BundleBuilder("urn:oid:2.25.1"), "http://127.0.0.1:" + s.getAddress().getPort() + "/fhir");
            if (provider != null) ReflectionTestUtils.setField(client, "tokenProvider", provider);
            client.submit("doc-1", req());
        } finally { s.stop(0); }
        return seen.get();
    }

    @Test void sendsBearerWhenATokenIsConfigured() throws Exception {
        assertEquals("Bearer tok-123", sentAuthorization(new VamiTokenProvider("", "", "", "tok-123")));
    }

    @Test void sendsNoAuthorizationHeaderWhenNoTokenIsConfigured() throws Exception {
        assertEquals("(none)", sentAuthorization(new VamiTokenProvider("", "", "", "")));
        assertEquals("(none)", sentAuthorization(null));
    }
}
