package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * vami-plain-fhir keys a pointer on DocumentReference.masterIdentifier.value alone, so a study
 * with the same StudyInstanceUID on a hospital Orthanc and on Central needs distinct keys.
 * The default (no prefix) must stay byte-identical so existing pointers replay idempotently.
 */
class VamiFhirClientKeyNamespaceTest {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final String UID = "1.2.276.0.7230010.3.1.2.346818048.1.1796766676.117897";

    /** Pushes one payload through a client with the given prefix and returns [masterIdentifier, submissionSetId]. */
    private static String[] push(String prefix) throws Exception { return push(prefix, null); }

    private static String[] push(String prefix, String callPrefix) throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        try (var vami = new ItiTransactionFlowTest.MockHttpServer()) {
            vami.handle("/fhir", req -> {
                body.set(req.rawBody());
                return new ItiTransactionFlowTest.MockHttpServer.Response(200,
                        Map.of("Content-Type", "application/fhir+json"),
                        "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\",\"entry\":[]}");
            });
            VamiFhirClient client = new VamiFhirClient("http://127.0.0.1:" + vami.port(), "", "urn:oid:2.25.test-only");
            if (prefix != null) ReflectionTestUtils.setField(client, "pointerKeyPrefix", prefix);

            assertTrue(client.push(new PointerEventPayload(UID, "0250000094", "Perera Suresh", "ImagingStudy",
                    "18748-4", "application/dicom+json", "https://example.test/dicom-web/studies/" + UID,
                    "HIN-X", "Facility X", Instant.parse("2026-12-09T01:00:00Z")), callPrefix), "vami mock must accept the bundle");
        }
        assertNotNull(body.get(), "bundle was not delivered");
        JsonNode bundle = OM.readTree(body.get());
        String master = null, ssId = null;
        for (JsonNode e : bundle.path("entry")) {
            JsonNode r = e.path("resource");
            if ("DocumentReference".equals(r.path("resourceType").asText())) master = r.path("masterIdentifier").path("value").asText();
            if ("List".equals(r.path("resourceType").asText())) ssId = r.path("identifier").get(0).path("value").asText();
        }
        return new String[] { master, ssId };
    }

    @Test
    void noPrefix_keepsOriginalKeys() throws Exception {
        String[] k = push(null);
        assertEquals("imaging-" + UID, k[0]);
        assertEquals("img-ss-" + UID.substring(UID.length() - 42), k[1]);
    }

    @Test
    void blankPrefix_behavesLikeNoPrefix() throws Exception {
        String[] k = push("   ");
        assertEquals("imaging-" + UID, k[0]);
        assertEquals("img-ss-" + UID.substring(UID.length() - 42), k[1]);
    }

    @Test
    void centralPrefix_givesDistinctKeys_withinVamiLimits() throws Exception {
        String[] plain = push(null);
        String[] central = push("central");
        assertEquals("imaging-central-" + UID, central[0]);
        assertTrue(central[1].startsWith("img-ss-central-"), central[1]);
        assertTrue(central[1].length() <= 64, "submission_set_id is varchar(64): " + central[1]);
        assertTrue(!plain[0].equals(central[0]), "master identifiers must differ");
        assertTrue(!plain[1].equals(central[1]), "submission set ids must differ");
    }

    @Test
    void perCallPrefix_overridesTheConfiguredOne_forTheReferralCentralPointer() throws Exception {
        String[] k = push(null, "central");           // the referral service passes "central" per call
        assertEquals("imaging-central-" + UID, k[0]);
        assertTrue(k[1].startsWith("img-ss-central-"), k[1]);
        assertEquals("imaging-" + UID, push("   ", null)[0]);   // no override: configured prefix as before
    }
}
