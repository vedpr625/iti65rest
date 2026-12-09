package lk.dolu.docsubmit.imaging;

import lk.dolu.docsubmit.imaging.ReferralService.ReferralException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** Referral job lifecycle against a mock Orthanc and Record Locator: queued/pushing/failed/on-central, retry, idempotency, consent. */
class ReferralServiceTest {
    static final String UID = "1.2.826.0.1.3680043.8.274.0.17962078.50802156.400";
    static final String PHN = "BHH0001149";
    static final String O = "http://orthanc:8042", V = "http://vami:8081";

    final Map<String, ReferralJob> db = new LinkedHashMap<>();
    ReferralJobRepository repo = mock(ReferralJobRepository.class);
    MockRestServiceServer server;
    ReferralService svc;

    @BeforeEach void init() {
        when(repo.save(any())).thenAnswer(i -> { ReferralJob j = i.getArgument(0); db.put(j.getId(), j); return j; });
        when(repo.findById(anyString())).thenAnswer(i -> Optional.ofNullable(db.get(i.<String>getArgument(0))));
        when(repo.existsById(anyString())).thenAnswer(i -> db.containsKey(i.<String>getArgument(0)));
        when(repo.findFirstByStudyUidOrderByCreatedAtDesc(anyString())).thenAnswer(i ->
                db.values().stream().filter(j -> j.getStudyUid().equals(i.getArgument(0))).reduce((a, b) -> b));
        RestClient.Builder b = RestClient.builder();
        server = MockRestServiceServer.bindTo(b).ignoreExpectOrder(false).build();
        svc = new ReferralService(b.build(), repo, O, "central", false, V, "");
    }

    void studyInOrthanc(String patientId) {
        server.expect(requestTo(O + "/tools/lookup")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("[{\"ID\":\"o1\",\"Type\":\"Study\",\"Path\":\"/studies/o1\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(O + "/studies/o1"))
                .andRespond(withSuccess("{\"PatientMainDicomTags\":{\"PatientID\":\"" + patientId + "\"}}", MediaType.APPLICATION_JSON));
    }
    void storeAccepted(String jobId) {
        server.expect(requestTo(O + "/peers/central/store")).andExpect(method(HttpMethod.POST)).andExpect(jsonPath("$.Resources[0]").value("o1"))
                .andRespond(withSuccess("{\"ID\":\"" + jobId + "\"}", MediaType.APPLICATION_JSON));
    }
    void orthancJob(String id, String state, String err) {
        server.reset();    // a new phase: earlier requests are done
        server.expect(requestTo(O + "/jobs/" + id)).andRespond(withSuccess("{\"State\":\"" + state + "\"" + (err == null ? "" : ",\"ErrorDescription\":\"" + err + "\"") + "}", MediaType.APPLICATION_JSON));
    }

    @Test void referralRunsThenReachesCentral() {
        studyInOrthanc(PHN); storeAccepted("j1");
        ReferralJob j = svc.start("REF-1", UID, PHN, "second opinion");
        assertEquals("pushing", j.getStatus());
        orthancJob("j1", "Running", null);
        assertEquals("pushing", svc.get("REF-1").getStatus());
        orthancJob("j1", "Success", null);
        assertEquals("on-central", svc.get("REF-1").getStatus());
        server.verify();
    }

    @Test void failedCentralCopyThenRetryCompletesWithOneJobAndNoDuplicateRows() {      // QA TC22
        studyInOrthanc(PHN);
        server.expect(requestTo(O + "/peers/central/store")).andRespond(withServerError());       // Central down
        ReferralJob j = svc.start("REF-2", UID, PHN, null);
        assertEquals("failed", j.getStatus());
        assertTrue(j.getMessage().contains("Central"));

        server.reset();
        studyInOrthanc(PHN); storeAccepted("j2");                                                // Central restored: retry
        assertEquals("pushing", svc.retry("REF-2").getStatus());
        orthancJob("j2", "Success", null);
        ReferralJob done = svc.get("REF-2");
        assertEquals("on-central", done.getStatus());
        assertEquals(2, done.getAttempts());                      // the failed attempt and the retry
        assertEquals(1, db.size());                               // still one referral for the study
        server.verify();
    }

    @Test void orthancJobFailureShowsFailedAndCanBeRetried() {
        studyInOrthanc(PHN); storeAccepted("j3");
        svc.start("REF-3", UID, PHN, null);
        orthancJob("j3", "Failure", "connection refused");
        ReferralJob f = svc.get("REF-3");
        assertEquals("failed", f.getStatus());
        assertTrue(f.getMessage().contains("connection refused"));
    }

    @Test void raisingTheSameStudyAgainIsIdempotent() {
        studyInOrthanc(PHN); storeAccepted("j4");
        svc.start("REF-4", UID, PHN, null);
        orthancJob("j4", "Success", null);
        ReferralJob again = svc.start(null, UID, PHN, null);      // already on Central: no new push, no new job
        assertEquals("REF-4", again.getId());
        assertEquals("on-central", again.getStatus());
        assertEquals(1, db.size());
        server.verify();
    }

    @Test void phnMustMatchTheStudy() {
        studyInOrthanc("0250000094");
        ReferralException e = assertThrows(ReferralException.class, () -> svc.start("REF-5", UID, PHN, null));
        assertEquals(HttpStatus.CONFLICT, e.status);
        assertTrue(db.isEmpty());
    }

    @Test void unknownStudyIs404AndBadInputIs400() {
        server.expect(requestTo(O + "/tools/lookup")).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ReferralException.class, () -> svc.start("R", UID, PHN, null)).status);
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ReferralException.class, () -> svc.start("R", "not-a-uid", PHN, null)).status);
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ReferralException.class, () -> svc.start("R", UID, "x", null)).status);
    }

    @Test void onlyAFailedReferralCanBeRetried() {
        studyInOrthanc(PHN); storeAccepted("j6");
        svc.start("REF-6", UID, PHN, null);
        orthancJob("j6", "Running", null);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ReferralException.class, () -> svc.retry("REF-6")).status);
    }

    /* ── consent: the study's pointer must be visible with consent-accessible=true ── */
    ReferralService withConsent(MockRestServiceServer[] out) {
        RestClient.Builder b = RestClient.builder();
        out[0] = MockRestServiceServer.bindTo(b).build();
        return new ReferralService(b.build(), repo, O, "central", true, V, "");
    }
    static String pointer(boolean accessible) {
        return "{\"entry\":[{\"resource\":{\"content\":[{\"attachment\":{\"url\":\"https://h/dicom-web/studies/" + UID + "\"}}],"
                + "\"extension\":[{\"url\":\"https://dhp.gov.lk/fhir/StructureDefinition/consent-accessible\",\"valueBoolean\":" + accessible + "}]}}]}";
    }
    void consentCase(MockRestServiceServer s, String bundle) {
        s.expect(requestTo(O + "/tools/lookup")).andRespond(withSuccess("[{\"ID\":\"o1\",\"Type\":\"Study\"}]", MediaType.APPLICATION_JSON));
        s.expect(requestTo(O + "/studies/o1")).andRespond(withSuccess("{\"PatientMainDicomTags\":{\"PatientID\":\"" + PHN + "\"}}", MediaType.APPLICATION_JSON));
        s.expect(requestTo(org.hamcrest.Matchers.startsWith(V + "/fhir/DocumentReference"))).andRespond(withSuccess(bundle, MediaType.valueOf("application/fhir+json")));
    }

    @Test void consentAllowsWhenPointerIsAccessible() {
        MockRestServiceServer[] s = new MockRestServiceServer[1]; ReferralService c = withConsent(s);
        consentCase(s[0], pointer(true));
        s[0].expect(requestTo(O + "/peers/central/store")).andRespond(withSuccess("{\"ID\":\"jc\"}", MediaType.APPLICATION_JSON));
        assertEquals("pushing", c.start("REF-7", UID, PHN, null).getStatus());
    }
    @Test void consentRefusesWhenPointerIsNotAccessible() {
        MockRestServiceServer[] s = new MockRestServiceServer[1]; ReferralService c = withConsent(s);
        consentCase(s[0], pointer(false));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ReferralException.class, () -> c.start("REF-8", UID, PHN, null)).status);
        assertTrue(db.isEmpty());
    }
    @Test void consentRefusesWhenNoPointerIsVisible() {
        MockRestServiceServer[] s = new MockRestServiceServer[1]; ReferralService c = withConsent(s);
        consentCase(s[0], "{\"entry\":[]}");
        assertEquals(HttpStatus.CONFLICT, assertThrows(ReferralException.class, () -> c.start("REF-9", UID, PHN, null)).status);
    }

    @Test void centralPointerIsRegisteredOnceWhenTheStudyReachesCentral() {                // QA TC20 step 5
        List<String> registered = new ArrayList<>();
        svc.setRegistrar((oid, uid, phn) -> { registered.add(oid + "|" + uid + "|" + phn); return true; });
        studyInOrthanc(PHN); storeAccepted("j6");
        svc.start("REF-6", UID, PHN, null);
        orthancJob("j6", "Success", null);
        ReferralJob done = svc.get("REF-6");
        assertEquals("on-central", done.getStatus());
        assertNull(done.getMessage());
        svc.get("REF-6"); svc.get("REF-6");
        assertEquals(List.of("o1|" + UID + "|" + PHN), registered);      // not repeated on later reads
    }

    @Test void pointerFailureKeepsOnCentralAndRetriesOnNextRead() {
        int[] calls = {0};
        svc.setRegistrar((oid, uid, phn) -> ++calls[0] > 1);              // first try fails, second works
        studyInOrthanc(PHN); storeAccepted("j7");
        svc.start("REF-7", UID, PHN, null);
        orthancJob("j7", "Success", null);
        ReferralJob first = svc.get("REF-7");
        assertEquals("on-central", first.getStatus());                    // the images are on Central: not "failed"
        assertEquals(ReferralService.PENDING_POINTER, first.getMessage());
        ReferralJob second = svc.get("REF-7");
        assertNull(second.getMessage());
        assertEquals(2, calls[0]);
    }
}
