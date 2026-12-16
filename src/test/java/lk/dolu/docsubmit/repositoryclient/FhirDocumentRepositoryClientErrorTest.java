package lk.dolu.docsubmit.repositoryclient;

import com.sun.net.httpserver.HttpServer;
import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/** How the hand-off reports a refusal or an unreachable repository: the status, the repository's own message, and whether to retry. */
class FhirDocumentRepositoryClientErrorTest {

    private static DocumentSubmissionRequest req() {
        DocumentSubmissionRequest r = new DocumentSubmissionRequest();
        r.setPatientPhn("1234567890"); r.setAuthorName("A"); r.setFacilityName("F"); r.setEncounterId("E1");
        r.setDocumentTypeCode("18842-5"); r.setDocumentTypeDisplay("Discharge summary"); r.setTitle("t.pdf");
        r.setContentType("application/pdf"); r.setContentBase64(Base64.getEncoder().encodeToString("x".getBytes()));
        return r;
    }

    private DocumentRepositorySubmissionException failWith(int status, String body) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            if (b.length > 0) ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        try {
            var client = new FhirDocumentRepositoryClient(new Iti65BundleBuilder("urn:oid:2.25.1"), "http://127.0.0.1:" + s.getAddress().getPort() + "/fhir");
            return assertThrows(DocumentRepositorySubmissionException.class, () -> client.submit("doc-1", req()));
        } finally { s.stop(0); }
    }

    @Test void clientErrorCarriesStatusAndRepositoryMessageAndIsNotRetried() throws Exception {
        var e = failWith(400, "OperationOutcome: SubmissionSet is missing its ihe-sourceId");
        assertEquals(400, e.httpStatus());
        assertTrue(e.isNonRetryable());
        assertTrue(e.getMessage().contains("400") && e.getMessage().contains("doc-1") && e.getMessage().contains("ihe-sourceId"), e.getMessage());
    }

    @Test void serverErrorIsRetryable() throws Exception {
        var e = failWith(503, "");
        assertEquals(503, e.httpStatus());
        assertFalse(e.isNonRetryable());
        assertTrue(e.getMessage().contains("503"));
    }

    @Test void authenticationRefusalIsReportedAs401() throws Exception {
        var e = failWith(401, "");
        assertEquals(401, e.httpStatus());
        assertTrue(e.isNonRetryable());
    }

    @Test void oversizedErrorBodyIsTruncated() throws Exception {
        var e = failWith(500, "x".repeat(5000));
        assertTrue(e.getMessage().contains("(truncated)"));
        assertTrue(e.getMessage().length() < 2300);
    }

    @Test void unreachableRepositoryHasNoStatusAndIsRetryable() {
        var client = new FhirDocumentRepositoryClient(new Iti65BundleBuilder("urn:oid:2.25.1"), "http://127.0.0.1:1/fhir");
        var e = assertThrows(DocumentRepositorySubmissionException.class, () -> client.submit("doc-2", req()));
        assertNull(e.httpStatus());
        assertFalse(e.isNonRetryable());
        assertTrue(e.getMessage().contains("Could not reach"));
    }

    @Test void exceptionConstructorsKeepMessageCauseAndStatus() {
        var cause = new RuntimeException("boom");
        assertNull(new DocumentRepositorySubmissionException("m").httpStatus());
        assertSame(cause, new DocumentRepositorySubmissionException("m", cause).getCause());
        var withStatus = new DocumentRepositorySubmissionException("m", 404, cause);
        assertEquals(404, withStatus.httpStatus());
        assertTrue(withStatus.isNonRetryable());
        assertFalse(new DocumentRepositorySubmissionException("m", 399, cause).isNonRetryable());
        assertFalse(new DocumentRepositorySubmissionException("m", 500, cause).isNonRetryable());
    }
}
