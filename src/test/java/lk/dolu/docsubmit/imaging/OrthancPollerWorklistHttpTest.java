package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** The worklist lookup against a real HTTP server standing in for dcm4chee. */
class OrthancPollerWorklistHttpTest {

    private static final String ITEM = "[{\"00080090\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"Andrew Silva\"}]},"
            + "\"00100021\":{\"vr\":\"LO\",\"Value\":[\"Base Hospital Homagama 1\"]}}]";

    private OrthancPoller pollerFor(HttpServer srv) {
        OrthancPoller p = new OrthancPoller(new ObjectMapper(), null, null);
        ReflectionTestUtils.setField(p, "worklistBaseUrl", "http://localhost:" + srv.getAddress().getPort() + "/dcm4chee-arc");
        ReflectionTestUtils.setField(p, "worklistAet", "WORKLIST");
        return p;
    }

    @Test
    void findsTheOrderByAccessionNumber() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        HttpServer srv = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        srv.createContext("/", ex -> {
            seen.set(ex.getRequestURI().toString());
            byte[] b = ITEM.getBytes();
            ex.getResponseHeaders().add("Content-Type", "application/dicom+json");
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        srv.start();
        try {
            OrthancPoller.Order o = pollerFor(srv).lookupOrder("CT26112500001");
            assertEquals("/dcm4chee-arc/aets/WORKLIST/rs/mwlitems?AccessionNumber=CT26112500001", seen.get());
            assertEquals("Andrew Silva", o.physician());
            assertEquals("Base Hospital Homagama 1", o.facility());
        } finally { srv.stop(0); }
    }

    @Test
    void noMatchServerErrorAndSlowServerAllGiveNoOrderData() throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        srv.createContext("/dcm4chee-arc/aets/WORKLIST/rs/mwlitems", ex -> {
            String q = ex.getRequestURI().getQuery();
            try {
                if (q.contains("NOMATCH")) { ex.sendResponseHeaders(204, -1); }
                else if (q.contains("BOOM")) { ex.sendResponseHeaders(500, -1); }
                else { Thread.sleep(6000); ex.sendResponseHeaders(200, -1); }
            } catch (InterruptedException ignored) { }
            ex.close();
        });
        srv.start();
        try {
            OrthancPoller p = pollerFor(srv);
            assertEquals(OrthancPoller.Order.NONE, p.lookupOrder("NOMATCH"));
            assertEquals(OrthancPoller.Order.NONE, p.lookupOrder("BOOM"));
            long t0 = System.currentTimeMillis();
            assertEquals(OrthancPoller.Order.NONE, p.lookupOrder("SLOW"));
            assertTrue(System.currentTimeMillis() - t0 < 5000, "must give up after about 3 seconds");
        } finally { srv.stop(0); }
    }

    /** The facility coding on the pushed DocumentReference: [code, display, author]. */
    private static String[] pushedFacility(String physician, String orderingFacility) throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> body = new java.util.concurrent.atomic.AtomicReference<>();
        try (var vami = new ItiTransactionFlowTest.MockHttpServer()) {
            vami.handle("/fhir", req -> {
                body.set(req.rawBody());
                return new ItiTransactionFlowTest.MockHttpServer.Response(200,
                        java.util.Map.of("Content-Type", "application/fhir+json"),
                        "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\",\"entry\":[]}");
            });
            VamiFhirClient client = new VamiFhirClient("http://127.0.0.1:" + vami.port(), "", "urn:oid:2.25.test-only");
            assertTrue(client.push(new PointerEventPayload("1.2.3.4.5", "0250000094", "Perera Suresh", "ImagingStudy",
                    "18748-4", "application/dicom+json", "https://example.test/dicom-web/studies/1.2.3.4.5",
                    "HIN-HOSPITAL-B", "Hospital B", java.time.Instant.parse("2026-12-09T01:00:00Z"),
                    physician, orderingFacility)));
        }
        for (var e : new ObjectMapper().readTree(body.get()).path("entry")) {
            var r = e.path("resource");
            if ("DocumentReference".equals(r.path("resourceType").asText())) {
                var c = r.path("context").path("facilityType").path("coding").path(0);
                return new String[] { c.path("code").asText(""), c.path("display").asText(""),
                        r.path("author").path(0).path("display").asText("") };
            }
        }
        return fail("no DocumentReference in the pushed bundle");
    }

    @Test
    void withoutOrderData_facilityIsTheConfiguredCodeAndName() throws Exception {
        assertArrayEquals(new String[] { "HIN-HOSPITAL-B", "Hospital B", "" }, pushedFacility(null, null));
    }

    @Test
    void doctorFromOrderIsTheAuthor_facilityKeepsConfiguredValues() throws Exception {
        assertArrayEquals(new String[] { "HIN-HOSPITAL-B", "Hospital B", "Andrew Silva" }, pushedFacility("Andrew Silva", null));
    }

    @Test
    void facilityFromOrder_hasNameOnly_noCodeOfAnotherHospital() throws Exception {
        assertArrayEquals(new String[] { "", "Base Hospital Homagama 1", "Andrew Silva" },
                pushedFacility("Andrew Silva", "Base Hospital Homagama 1"));
    }
}
