package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class OrthancPollerPhnAndRescanTest {

    private static final ObjectMapper OM = new ObjectMapper();

    /** A study whose PatientID is a non-numeric PHN (BHH0001149, as received at Hospital B) must be registered. */
    @Test
    void alphanumericPhn_isPushedToVami() throws Exception {
        String orthancId = "11112222-33334444-55556666-77778888-9999aaaa";
        try (var orthanc = new ItiTransactionFlowTest.MockHttpServer();
             var vami = new ItiTransactionFlowTest.MockHttpServer()) {
            orthanc.handle("/changes", req -> json(Map.of("Changes", List.of(Map.of("ChangeType", "StableStudy", "ID", orthancId, "ResourceType", "Study")),
                    "Last", 2, "Done", true)));
            orthanc.handle("/studies/" + orthancId, req -> json(Map.of("ID", orthancId,
                    "MainDicomTags", Map.of("StudyInstanceUID", "1.2.826.0.1.3680043.8.274.0.17962078.50802156.400", "ModalitiesInStudy", "CR",
                            "StudyDate", "20261202", "StudyTime", "103906"),
                    "PatientMainDicomTags", Map.of("PatientID", "BHH0001149", "PatientName", "SERA"))));
            AtomicReference<String> body = new AtomicReference<>();
            vami.handle("/fhir", req -> {
                body.set(req.rawBody());
                return new ItiTransactionFlowTest.MockHttpServer.Response(200, Map.of("Content-Type", "application/fhir+json"),
                        "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\",\"entry\":[]}");
            });

            String o = "http://127.0.0.1:" + orthanc.port();
            OrthancPollerTestHelper.runOnePollCycle(o, o + "/dicom-web", "http://127.0.0.1:" + vami.port(), "HIN-TEST", "Test Hospital");

            assertNotNull(body.get(), "a study with PHN BHH0001149 must be pushed, not skipped");
            String phn = null;
            for (JsonNode e : OM.readTree(body.get()).path("entry")) {
                if ("Patient".equals(e.path("resource").path("resourceType").asText())) phn = e.path("resource").path("identifier").get(0).path("value").asText();
            }
            assertEquals("BHH0001149", phn);
        }
    }

    private static ItiTransactionFlowTest.MockHttpServer.Response json(Object o) {
        try {
            return new ItiTransactionFlowTest.MockHttpServer.Response(200, Map.of("Content-Type", "application/json"), OM.writeValueAsString(o));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static long startCursor(String restartCursorAt) {
        var ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).setName("cursor-" + java.util.UUID.randomUUID()).build();
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE orthanc_cursor (id VARCHAR(32) NOT NULL PRIMARY KEY, seq BIGINT NOT NULL, updated_at TIMESTAMP)");
        var repo = new OrthancCursorRepository(jdbc);
        repo.save(50);
        var poller = new OrthancPoller(OM, repo, null);
        ReflectionTestUtils.setField(poller, "orthancBaseUrl", "https://orthanc.invalid");
        if (restartCursorAt != null) ReflectionTestUtils.setField(poller, "restartCursorAt", restartCursorAt);
        poller.loadCursor();
        return ((AtomicLong) ReflectionTestUtils.getField(poller, "since")).get();
    }

    @Test void noRestartSetting_resumesFromPersistedCursor() { assertEquals(50, startCursor(null)); }
    @Test void blankRestartSetting_resumesFromPersistedCursor() { assertEquals(50, startCursor("  ")); }
    @Test void restartSetting_rescansFromThatSequence()        { assertEquals(0, startCursor("0")); assertEquals(7, startCursor(" 7 ")); }
    @Test void invalidRestartSetting_isIgnored()               { assertEquals(50, startCursor("abc")); }
}
