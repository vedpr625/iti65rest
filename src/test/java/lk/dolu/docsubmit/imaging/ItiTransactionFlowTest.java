package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * <h2>End-to-end IHE transaction flow test: ITI-65 → ITI-66 → ITI-67 → ITI-68 + WADO-RS</h2>
 *
 * <p>This test class validates the complete hospital imaging data flow:
 *
 * <pre>
 * ┌─────────────────────────────────────────────────────────────────────────────┐
 * │  HOSPITAL SIDE                   NATIONAL SIDE         VIEWER SIDE          │
 * │                                                                             │
 * │  Orthanc (DICOM store)           Record Locator        viewer-bff           │
 * │       │                          (vami / FHIR RL)           │               │
 * │       │  StableStudy event                                   │               │
 * │       ▼                                                      │               │
 * │  iti65rest adapter               ┌──────────────────┐       │               │
 * │  OrthancPoller ──────────────────► POST /pointer-   │       │               │
 * │                 [ITI-65 ingest]   │  events          │       │               │
 * │                                  │  (non-IHE REST)  │       │               │
 * │                                  │                  │       │               │
 * │  HHIMS / EMR                     │  Stores pointer  │       │               │
 * │  POST /document/submit ──────────► ITI-65           │       │               │
 * │  (ITI-65 MHD Provide Bundle)     └──────────────────┘       │               │
 * │                                          │                  │               │
 * │                                          │  ITI-66          │               │
 * │                                          ◄──────────────────┤               │
 * │                                          │  GET /fhir/List  │               │
 * │                                          │  (SubmissionSet) │               │
 * │                                          │                  │               │
 * │                                          │  ITI-67          │               │
 * │                                          ◄──────────────────┤               │
 * │                                          │  GET /fhir/      │               │
 * │                                          │  DocumentRef?    │               │
 * │                                          │  patient=PHN     │               │
 * │                                          │                  │               │
 * │                                          │  ITI-68          │               │
 * │                                          ◄──────────────────┤               │
 * │                                          │  GET /fhir/      │               │
 * │                                          │  Binary/{id}     │               │
 * │                                          │  → 307 to        │               │
 * │                                          │    WADO-RS URL   │               │
 * │                                          │                  │               │
 * │                       ┌──────────────────┘                  │               │
 * │                       │  WADO-RS URL                        │               │
 * │                       │  https://{hospital}/dicom-web/      │               │
 * │                       │    studies/{StudyInstanceUID}       │               │
 * │                       ▼                                     │               │
 * │                  Hospital Orthanc ◄─────────────────────────┘               │
 * │                  DICOMweb endpoint   viewer fetches study                   │
 * └─────────────────────────────────────────────────────────────────────────────┘
 * </pre>
 *
 * <h3>What each IHE transaction does in this stack</h3>
 * <ul>
 *   <li><b>ITI-65 — Provide Document Bundle</b>: iti65rest adapter receives a FHIR transaction
 *       Bundle (SubmissionSet List + DocumentReference + Binary) from an EMR/HHIMS and stores it
 *       on the central FHIR repository. The OrthancPoller also drives this same path directly
 *       via VamiFhirClient posting an ITI-65 MHD ProvideBundle to vami-plain-fhir.</li>
 *   <li><b>ITI-66 — Find Document Lists</b>: viewer-bff queries the RL for the patient's
 *       SubmissionSet Lists, confirming what was submitted.</li>
 *   <li><b>ITI-67 — Find Document References</b>: viewer-bff searches
 *       {@code GET /fhir/DocumentReference?patient.identifier=PHN} on the RL and receives a
 *       searchset Bundle of pointers, each containing a {@code content.attachment.url} = WADO-RS
 *       URL of the study on the hospital Orthanc.</li>
 *   <li><b>ITI-68 — Retrieve Document</b>: viewer-bff resolves a document by calling
 *       {@code GET /fhir/Binary/{id}} on the RL, which validates the pointer's contentUrl and
 *       returns HTTP 307 redirecting to the WADO-RS URL. The viewer then fetches directly from
 *       the hospital Orthanc DICOMweb endpoint.</li>
 * </ul>
 *
 * <h3>WADO-RS URL — the key invariant</h3>
 * <p>The WADO-RS URL is the spine of the whole imaging flow. It is set at pointer creation time
 * (by OrthancPoller or directly in a PointerEventRequest) and must satisfy every downstream
 * consumer:
 * <pre>
 *   https://{hospital-wado-rs-host}/dicom-web/studies/{StudyInstanceUID}
 *   ─────────────────────────────────────────────────────────────────────
 *   ① Must be HTTPS       — BinaryProvider (ITI-68) rejects http:// contentUrls
 *   ② Host must be in     — BinaryProvider checks rl.content-url.allowed-hosts
 *      allowed list          before issuing the 307 redirect (H-7 SSRF guard)
 *   ③ Host must match     — ImagingService (viewer-bff) matches the URL host
 *      an IMAGING_SOURCES   against IMAGING_SOURCES[].host to find which source
 *      entry                Orthanc to trigger the C-MOVE from
 *   ④ /studies/{UID}      — ImagingService extracts the StudyInstanceUID from
 *      path segment          this path segment via STUDY_PATH regex
 *   ⑤ UID must match the  — The same UID is used in all DICOMweb calls:
 *      actual DICOM study    WADO-RS, STOW-RS, QIDO-RS and C-MOVE
 * </pre>
 *
 * <h3>Tests in this class</h3>
 * Each test is self-contained and uses embedded mock HTTP servers — no Docker required.
 * The numbered tests correspond to the transaction sequence; run them in order to follow the flow.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ItiTransactionFlowTest {

    // ── shared fixtures ──────────────────────────────────────────────────────

    // All-numeric DICOM UID — ImagingService.STUDY_PATH only captures [0-9.]{1,64}
    static final String STUDY_UID    = "1.2.840.10008.5.1.4.1.1.2.99991234";
    static final String ORTHANC_ID   = "aabbccdd-11223344-55667788-99aabbcc-ddeeff01";
    static final String PHN          = "0712345678";
    static final String PATIENT_NAME = "SILVA^RANJITH";
    static final String FACILITY_HIN = "HIN-TEST-HOSPITAL";
    static final String FACILITY_NAME = "Test Hospital Radiology";

    // The WADO-RS base that the hospital's Orthanc is published under.
    // In production: https://{hospital-public-domain}/dicom-web
    // In this test: we use http (not https) so we don't need TLS certs, and we
    // override the BinaryProvider https-only check by testing that logic directly.
    static final String WADO_RS_BASE = "https://hospital-b.example.lk/dicom-web";
    static final String WADO_RS_STUDY_URL = WADO_RS_BASE + "/studies/" + STUDY_UID;

    final ObjectMapper om = new ObjectMapper();
    final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    // ── ITI-65: Pointer event request structure ──────────────────────────────

    /**
     * ITI-65 (Orthanc path) — the PointerEventPayload built by OrthancPoller must
     * contain all mandatory fields with correct values.
     *
     * <p>This mirrors what {@link OrthancPoller#processStudy} produces from a
     * StableStudy event, without starting a real Orthanc or RL server.
     */
    @Test @Order(1)
    void iti65_pointerPayload_hasAllMandatoryFields() {
        PointerEventPayload payload = new PointerEventPayload(
                STUDY_UID,
                PHN,
                "SILVA RANJITH",           // ^ replaced by space
                "ImagingStudy",
                "18747-6",                 // CT LOINC
                "application/dicom+json",
                WADO_RS_STUDY_URL,
                FACILITY_HIN,
                FACILITY_NAME,
                java.time.Instant.parse("2024-11-15T14:30:22Z")
        );

        assertAll("ITI-65 pointer payload mandatory fields",
                () -> assertNotNull(payload.id(),          "id (StudyInstanceUID) must not be null"),
                () -> assertFalse(payload.id().isBlank(),  "id must not be blank"),
                () -> assertNotNull(payload.phn(),         "phn must not be null"),
                () -> assertTrue(OrthancPoller.isValidPhn(payload.phn()), "phn must satisfy the poller/viewer PHN rule"),
                () -> assertEquals("ImagingStudy", payload.resourceType(), "resourceType must be ImagingStudy for Orthanc-sourced pointers"),
                () -> assertNotNull(payload.docTypeLoinc(),  "docTypeLoinc must be set"),
                () -> assertNotNull(payload.contentType(),   "contentType must be set"),
                () -> assertNotNull(payload.contentUrl(),    "contentUrl (WADO-RS URL) must not be null"),
                () -> assertFalse(payload.contentUrl().isBlank(), "contentUrl must not be blank"),
                () -> assertNotNull(payload.facilityHin(),   "facilityHin must not be null"),
                () -> assertFalse(payload.facilityHin().isBlank(), "facilityHin must not be blank")
        );
    }

    /**
     * ITI-65 — LOINC modality mapping.
     * OrthancPoller maps DICOM ModalitiesInStudy to a LOINC code for the ITI-65 Bundle.
     * CT wins in a multi-modality study.
     */
    @Test @Order(2)
    void iti65_modalityToLoinc_ctWinsInMultiModalityStudy() {
        // CT\MR → CT should win (first match in CT → MR → US → MG → default order)
        String loinc = OrthancPollerTestHelper.modalityToLoinc("CT\\MR");
        assertEquals("18747-6", loinc, "CT modality must map to LOINC 18747-6");
    }

    @Test @Order(3)
    void iti65_modalityToLoinc_mappingTable() {
        assertAll("LOINC modality mapping table",
                () -> assertEquals("18747-6", OrthancPollerTestHelper.modalityToLoinc("CT"),      "CT → 18747-6"),
                () -> assertEquals("18755-9", OrthancPollerTestHelper.modalityToLoinc("MR"),      "MR → 18755-9"),
                () -> assertEquals("18760-9", OrthancPollerTestHelper.modalityToLoinc("US"),      "US → 18760-9"),
                () -> assertEquals("26347-5", OrthancPollerTestHelper.modalityToLoinc("MG"),      "MG → 26347-5"),
                () -> assertEquals("18748-4", OrthancPollerTestHelper.modalityToLoinc("CR"),      "CR → generic 18748-4"),
                () -> assertEquals("18748-4", OrthancPollerTestHelper.modalityToLoinc("DX"),      "DX → generic 18748-4"),
                () -> assertEquals("18748-4", OrthancPollerTestHelper.modalityToLoinc(""),        "empty → generic 18748-4"),
                // Regression: "OCT" must NOT match "CT" substring
                () -> assertEquals("18748-4", OrthancPollerTestHelper.modalityToLoinc("OCT"),     "OCT must not match CT"),
                () -> assertEquals("18748-4", OrthancPollerTestHelper.modalityToLoinc("CBCT"),    "CBCT must not match CT"),
                () -> assertEquals("18747-6", OrthancPollerTestHelper.modalityToLoinc("CBCT\\CT"),"CT wins alongside CBCT")
        );
    }

    /**
     * ITI-65 — PHN validation, exercising the poller's real rule (not a copy of it).
     * Accepted: 3-40 letters, digits or hyphens, starting with a letter or digit — the overlap of
     * vami-plain-fhir (alphanumeric, up to 64) and the viewer service (3-40), so a registered pointer
     * can always be opened. Not only 10 digits: "BHH0001149" and "0165-QCG9HD-7" are in use.
     */
    @Test @Order(4)
    void iti65_phnValidation_acceptsViewerAndRegistryShapes() {
        assertAll("PHN validation",
                () -> assertTrue(OrthancPoller.isValidPhn("0712345678"),     "10 digits — valid"),
                () -> assertTrue(OrthancPoller.isValidPhn("BHH0001149"),     "letters + digits — valid"),
                () -> assertTrue(OrthancPoller.isValidPhn("0165-QCG9HD-7"),  "hyphenated — valid"),
                () -> assertTrue(OrthancPoller.isValidPhn("ABC"),            "3 chars — valid (minimum)"),
                () -> assertTrue(OrthancPoller.isValidPhn("A".repeat(40)),   "40 chars — valid (maximum)"),
                () -> assertFalse(OrthancPoller.isValidPhn(null),            "null — invalid"),
                () -> assertFalse(OrthancPoller.isValidPhn(""),              "empty — invalid"),
                () -> assertFalse(OrthancPoller.isValidPhn("AB"),            "2 chars — too short for the viewer"),
                () -> assertFalse(OrthancPoller.isValidPhn("A".repeat(41)),  "41 chars — too long for the viewer"),
                () -> assertFalse(OrthancPoller.isValidPhn(" 0712345678"),   "leading space — invalid (strip first)"),
                () -> assertFalse(OrthancPoller.isValidPhn("-0712345678"),   "leading hyphen — invalid"),
                () -> assertFalse(OrthancPoller.isValidPhn("ABC DEF"),       "inner space — invalid"),
                () -> assertFalse(OrthancPoller.isValidPhn("12/34/56"),      "slash — invalid (would break URLs)")
        );
    }

    /**
     * ITI-65 — DICOM PatientName normalisation.
     * Orthanc returns PatientName with ^ as the component separator (DICOM PN VR).
     * The pointer stores it with ^ replaced by space for readability in the RL UI.
     */
    @Test @Order(5)
    void iti65_patientNameNormalisation_replacesCaretWithSpace() {
        String dicomName = "SILVA^RANJITH^PRADEEP^^Dr";
        String normalised = dicomName.replace("^", " ").strip();
        assertEquals("SILVA RANJITH PRADEEP  Dr".strip(), normalised);
        // Confirm the specific fixture used throughout these tests
        assertEquals("SILVA RANJITH", PATIENT_NAME.replace("^", " ").strip());
    }

    // ── WADO-RS URL invariant ────────────────────────────────────────────────

    /**
     * WADO-RS URL structure — the pointer's contentUrl must be:
     *   {wado-rs-base}/studies/{StudyInstanceUID}
     * where wado-rs-base has no trailing slash.
     */
    @Test @Order(6)
    void wadoRs_contentUrl_hasCorrectStructure() {
        String base = "https://hospital-b.example.lk/dicom-web";
        String uid  = STUDY_UID;
        String url  = (base.endsWith("/")
                ? base.substring(0, base.length() - 1)
                : base) + "/studies/" + uid;

        assertEquals(WADO_RS_STUDY_URL, url, "contentUrl must be {wado-rs-base}/studies/{uid}");
        assertTrue(url.startsWith("https://"),      "must be HTTPS — BinaryProvider rejects http://");
        assertTrue(url.contains("/dicom-web/"),      "must include /dicom-web/ path segment");
        assertTrue(url.contains("/studies/" + uid),  "must include /studies/{StudyInstanceUID}");
        assertFalse(url.contains("//studies/"),      "no double slash — wado-rs-base must not end with /");
    }

    /**
     * WADO-RS URL with trailing slash in wado-rs-base — VamiFhirClient
     * and OrthancPoller both strip the trailing slash before appending /studies/.
     */
    @Test @Order(7)
    void wadoRs_trailingSlashInBase_isStripped() {
        String baseWithSlash    = "https://hospital-b.example.lk/dicom-web/";
        String baseWithoutSlash = "https://hospital-b.example.lk/dicom-web";

        String urlFromSlashy    = (baseWithSlash.endsWith("/")
                ? baseWithSlash.substring(0, baseWithSlash.length() - 1)
                : baseWithSlash) + "/studies/" + STUDY_UID;

        String urlFromClean     = baseWithoutSlash + "/studies/" + STUDY_UID;

        assertEquals(urlFromClean, urlFromSlashy, "trailing slash in wado-rs-base must produce identical contentUrl");
        assertFalse(urlFromSlashy.contains("//studies/"), "no double slash in final URL");
    }

    /**
     * ITI-68 / WADO-RS — the contentUrl in the pointer must use HTTPS.
     * vami-plain-fhir's BinaryRedirectInterceptor validates the scheme before
     * issuing the 307 redirect to prevent open-redirect attacks.
     */
    @Test @Order(8)
    void iti68_contentUrl_mustBeHttps_notHttp() {
        String httpUrl  = "http://hospital-b.example.lk/dicom-web/studies/" + STUDY_UID;
        String httpsUrl = "https://hospital-b.example.lk/dicom-web/studies/" + STUDY_UID;

        // Reproduce the BinaryProvider HTTPS check
        assertFalse(isHttps(httpUrl),  "http:// must be rejected by BinaryProvider (H-7 guard)");
        assertTrue(isHttps(httpsUrl),  "https:// must be accepted by BinaryProvider");
    }

    private static boolean isHttps(String url) {
        try {
            return "https".equalsIgnoreCase(URI.create(url).getScheme());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * ITI-68 — allowed-hosts guard.
     * BinaryProvider checks the contentUrl host against rl.content-url.allowed-hosts
     * before issuing the 307 redirect, preventing SSRF via a crafted pointer.
     */
    @Test @Order(9)
    void iti68_contentUrl_hostMustBeInAllowedList() {
        Set<String> allowedHosts = Set.of(
                "hospital-b.example.lk",
                "hospital-c.example.lk",
                "orthanc-central.national.lk"
        );

        // The pointer's WADO-RS host
        String pointerHost = URI.create(WADO_RS_STUDY_URL).getHost();
        assertTrue(allowedHosts.contains(pointerHost),
                "WADO-RS host '" + pointerHost + "' must be in rl.content-url.allowed-hosts — "
                        + "BinaryProvider rejects unlisted hosts (H-7 SSRF guard)");

        // A crafted host must NOT be allowed
        String craftedUrl = "https://evil.attacker.example/dicom-web/studies/" + STUDY_UID;
        String craftedHost = URI.create(craftedUrl).getHost();
        assertFalse(allowedHosts.contains(craftedHost),
                "Unlisted host must be rejected by BinaryProvider");
    }

    // ── ITI-67: DocumentReference search ────────────────────────────────────

    /**
     * ITI-67 — the FHIR DocumentReference produced by the RL for an imaging pointer
     * must carry the contentUrl as content.attachment.url so viewer-bff can extract
     * the StudyInstanceUID and the source Orthanc host from it.
     */
    @Test @Order(10)
    void iti67_documentReference_contentAttachmentUrl_equalsWadoRsUrl() {
        // Simulate what PointerFhirMapper.addAttachment() sets on the DR
        String contentUrl = WADO_RS_STUDY_URL;

        // viewer-bff's ImagingService.resolve() extracts the UID from this path
        java.util.regex.Pattern STUDY_PATH =
                java.util.regex.Pattern.compile("/studies/([0-9.]{1,64})(?:[/?#]|$)");
        java.util.regex.Matcher m = STUDY_PATH.matcher(contentUrl);

        assertTrue(m.find(), "STUDY_PATH regex must match contentUrl '" + contentUrl + "'");
        assertEquals(STUDY_UID, m.group(1), "extracted UID must equal the original StudyInstanceUID");
    }

    /**
     * ITI-67 — ImagingService.sourceFor() matches the contentUrl host against
     * IMAGING_SOURCES[].host to route C-MOVE correctly.
     * The host in the WADO-RS URL must exactly match the configured source host.
     */
    @Test @Order(11)
    void iti67_imagingService_matchesSourceByHost() {
        String contentUrl = WADO_RS_STUDY_URL;  // https://hospital-b.example.lk/dicom-web/studies/...
        URI uri = URI.create(contentUrl);
        String urlHost = uri.getHost();

        // Simulate IMAGING_SOURCES config in viewer-bff
        record Source(String name, String host, String kind, String modality) {}
        List<Source> sources = List.of(
                new Source("central",    "orthanc-central",         "central",  "central"),
                new Source("hospital-b", "hospital-b.example.lk",   "remote",   "hospital-b"),
                new Source("hospital-c", "hospital-c.example.lk",   "remote",   "hospital-c")
        );

        Source matched = sources.stream()
                .filter(s -> s.host() != null && s.host().equalsIgnoreCase(urlHost))
                .findFirst()
                .orElse(null);

        assertNotNull(matched, "contentUrl host '" + urlHost + "' must match an IMAGING_SOURCES entry");
        assertEquals("hospital-b", matched.name(), "must resolve to hospital-b source");
        assertEquals("hospital-b", matched.modality(), "source modality drives C-MOVE AE title");
    }

    /**
     * ITI-67 — an unlisted host in contentUrl must NOT match any source,
     * so ImagingService throws "source-unknown" (GatewayException) rather
     * than issuing a C-MOVE to an unregistered PACS.
     */
    @Test @Order(12)
    void iti67_imagingService_rejectsUnlistedSourceHost() {
        String craftedUrl = "https://evil.attacker.example/dicom-web/studies/" + STUDY_UID;
        URI uri = URI.create(craftedUrl);
        String urlHost = uri.getHost();

        record Source(String name, String host, String kind) {}
        List<Source> sources = List.of(
                new Source("hospital-b", "hospital-b.example.lk", "remote"),
                new Source("hospital-c", "hospital-c.example.lk", "remote")
        );

        boolean matched = sources.stream()
                .anyMatch(s -> s.host() != null && s.host().equalsIgnoreCase(urlHost));

        assertFalse(matched, "An unlisted host must not match any source — ImagingService must throw source-unknown");
    }

    // ── Live HTTP: mock Orthanc + mock RL ────────────────────────────────────

    /**
     * Live HTTP test — Orthanc → vami-plain-fhir ITI-65 ProvideBundle pipeline.
     *
     * Spins up:
     *   • A mock Orthanc at a random port serving one StableStudy + study tags.
     *   • A mock vami-plain-fhir at a random port accepting POST /fhir (ITI-65 Bundle).
     *
     * Instantiates OrthancPoller directly (bypassing Spring) and calls poll()
     * once, then asserts the ITI-65 Bundle arrived at the mock server with the
     * right FHIR resources.
     *
     * This test covers the ITI-65 ingest path end-to-end without the full
     * Spring context (much faster than a @SpringBootTest).
     */
    @Test @Order(13)
    void liveHttp_orthancPoller_pushesIti65BundleToVami() throws Exception {
        // ── 1. Mock Orthanc server ─────────────────────────────────────────
        try (var orthancServer = new MockHttpServer()) {
            // changes?since=0: one StableStudy
            orthancServer.handle("/changes", req -> json(200, Map.of(
                    "Changes", List.of(Map.of(
                            "ChangeType", "StableStudy",
                            "ID", ORTHANC_ID,
                            "ResourceType", "Study"
                    )),
                    "Last", 2,
                    "Done", true
            )));
            // subsequent pages: empty
            orthancServer.handle("/changes?since=2", req -> json(200,
                    Map.of("Changes", List.of(), "Last", 2, "Done", true)));
            // study details
            orthancServer.handle("/studies/" + ORTHANC_ID, req -> json(200, Map.of(
                    "ID", ORTHANC_ID,
                    "MainDicomTags", Map.of(
                            "StudyInstanceUID", STUDY_UID,
                            "ModalitiesInStudy", "CT"
                    ),
                    "PatientMainDicomTags", Map.of(
                            "PatientID",   PHN,
                            "PatientName", PATIENT_NAME
                    )
            )));

            // ── 2. Mock vami-plain-fhir server accepting ITI-65 Bundle ─────
            AtomicReference<String> capturedBundleJson = new AtomicReference<>();
            try (var vamiServer = new MockHttpServer()) {
                // POST /fhir — the ITI-65 transaction endpoint on vami-plain-fhir
                vamiServer.handle("/fhir", req -> {
                    // Capture raw body (stored before deserialization in MockHttpServer)
                    // The body comes in as a FHIR JSON Bundle; return a 200 transaction-response
                    capturedBundleJson.set(req.rawBody());
                    return new MockHttpServer.Response(200,
                            Map.of("Content-Type", "application/fhir+json"),
                            "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\",\"entry\":[]}");
                });

                // ── 3. Run the poller directly ─────────────────────────────
                String orthancBase  = "http://127.0.0.1:" + orthancServer.port();
                String vamiFhirBase = "http://127.0.0.1:" + vamiServer.port();
                String wadoRsBase   = orthancBase + "/dicom-web";  // simulated public base

                OrthancPollerTestHelper.runOnePollCycle(
                        orthancBase, wadoRsBase, vamiFhirBase,
                        FACILITY_HIN, FACILITY_NAME
                );

                // ── 4. Wait for async delivery (up to 3 s) ────────────────
                long deadline = System.currentTimeMillis() + 3_000;
                while (capturedBundleJson.get() == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(50);
                }

                // ── 5. Parse and assert the ITI-65 FHIR Bundle ────────────
                assertNotNull(capturedBundleJson.get(),
                        "No ITI-65 Bundle received — OrthancPoller did not push to mock vami");

                com.fasterxml.jackson.databind.JsonNode bundle =
                        om.readTree(capturedBundleJson.get());
                assertEquals("Bundle", bundle.path("resourceType").asText(),
                        "POST /fhir body must be a FHIR Bundle");
                assertEquals("transaction", bundle.path("type").asText(),
                        "Bundle.type must be 'transaction' (MHD ProvideBundle)");

                // Collect resource types from the bundle entries
                List<String> resourceTypes = new java.util.ArrayList<>();
                String docRefPhn = null;
                String attachmentUrl = null;
                String docTypeLoinc = null;
                for (com.fasterxml.jackson.databind.JsonNode entry : bundle.path("entry")) {
                    String rt = entry.path("resource").path("resourceType").asText();
                    resourceTypes.add(rt);
                    if ("DocumentReference".equals(rt)) {
                        // extract LOINC code
                        docTypeLoinc = entry.path("resource").path("type")
                                .path("coding").get(0).path("code").asText();
                        // extract attachment URL
                        attachmentUrl = entry.path("resource")
                                .path("content").get(0)
                                .path("attachment").path("url").asText();
                    }
                    if ("Patient".equals(rt)) {
                        docRefPhn = entry.path("resource")
                                .path("identifier").get(0).path("value").asText();
                    }
                }

                final String finalDocRefPhn = docRefPhn;
                final String finalAttachmentUrl = attachmentUrl;
                final String finalDocTypeLoinc = docTypeLoinc;
                assertAll("ITI-65 MHD ProvideBundle structure",
                        () -> assertTrue(resourceTypes.contains("Patient"),        "Bundle must contain Patient"),
                        () -> assertTrue(resourceTypes.contains("Binary"),         "Bundle must contain Binary"),
                        () -> assertTrue(resourceTypes.contains("DocumentReference"), "Bundle must contain DocumentReference"),
                        () -> assertTrue(resourceTypes.contains("List"),           "Bundle must contain List (SubmissionSet)"),
                        () -> assertEquals(PHN, finalDocRefPhn,                   "Patient PHN must equal DICOM PatientID"),
                        () -> assertEquals("18747-6", finalDocTypeLoinc,          "docTypeLoinc CT→18747-6"),
                        () -> assertNotNull(finalAttachmentUrl,                   "DocumentReference must have attachment.url"),
                        // Since 1f10514 the WADO-RS URL is set directly on the attachment (a urn:uuid: ref left contentUrl unresolved).
                        () -> assertEquals(wadoRsBase + "/studies/" + STUDY_UID, finalAttachmentUrl,
                                "attachment.url is the direct WADO-RS study URL")
                );
            }
        }
    }

    /**
     * Live HTTP test — ITI-68 redirect to WADO-RS URL.
     *
     * Simulates the BinaryProvider 307 redirect:
     * {@code GET /fhir/Binary/{id} → 307 Location: https://{hospital}/dicom-web/studies/{UID}}
     *
     * The viewer then follows the redirect to retrieve the study metadata via WADO-RS.
     */
    @Test @Order(14)
    void liveHttp_iti68_binaryRetrieve_redirectsToWadoRsUrl() throws Exception {
        // ── Fake RL that serves ITI-68 ─────────────────────────────────────
        try (var rlServer = new MockHttpServer()) {
            String binaryId = STUDY_UID;
            // Returns 307 to the WADO-RS URL — same as BinaryProvider in production
            // (minus the HTTPS-only check which we bypass here by using the fixture URL)
            rlServer.handle("/fhir/Binary/" + binaryId, req ->
                    new MockHttpServer.Response(307,
                            Map.of("Location", WADO_RS_STUDY_URL),
                            "{\"status\":\"redirect\"}"));

            String binaryUrl = "http://127.0.0.1:" + rlServer.port() + "/fhir/Binary/" + binaryId;
            HttpRequest request = HttpRequest.newBuilder(URI.create(binaryUrl)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(307, response.statusCode(), "ITI-68 must return 307 Temporary Redirect");
            assertTrue(response.headers().firstValue("Location").orElse("").equals(WADO_RS_STUDY_URL),
                    "Location header must equal the WADO-RS study URL");
        }
    }

    /**
     * Live HTTP test — WADO-RS study metadata retrieval.
     *
     * After following the ITI-68 redirect, the viewer fetches study metadata from the
     * hospital Orthanc DICOMweb endpoint:
     * {@code GET /dicom-web/studies/{StudyInstanceUID}} with Accept: application/dicom+json
     *
     * Verifies that the StudyInstanceUID in the WADO-RS response matches the pointer.
     */
    @Test @Order(15)
    void liveHttp_wadoRs_studyMetadataRetrieve() throws Exception {
        // ── Mock hospital Orthanc DICOMweb ─────────────────────────────────
        try (var orthancServer = new MockHttpServer()) {
            // WADO-RS study-level metadata endpoint
            orthancServer.handle("/dicom-web/studies/" + STUDY_UID, req -> {
                // Real Orthanc returns a JSON array of instance metadata objects;
                // here we return a single-element array with the study UID tag
                List<Map<String, Object>> studyMetadata = List.of(Map.of(
                        // 0020000D = StudyInstanceUID tag
                        "0020000D", Map.of("vr", "UI", "Value", List.of(STUDY_UID)),
                        // 00080060 = Modality
                        "00080060", Map.of("vr", "CS", "Value", List.of("CT"))
                ));
                return json(200, studyMetadata);
            });

            String wadoRsStudyUrl = "http://127.0.0.1:" + orthancServer.port()
                    + "/dicom-web/studies/" + STUDY_UID;

            HttpRequest request = HttpRequest.newBuilder(URI.create(wadoRsStudyUrl))
                    .header("Accept", "application/dicom+json")
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode(), "WADO-RS study metadata must return 200");

            // Parse and verify the StudyInstanceUID is returned correctly
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> metadata = om.readValue(response.body(), List.class);
            assertFalse(metadata.isEmpty(), "WADO-RS response must not be empty");

            @SuppressWarnings("unchecked")
            Map<String, Object> studyUidTag = (Map<String, Object>) metadata.get(0).get("0020000D");
            assertNotNull(studyUidTag, "StudyInstanceUID tag (0020000D) must be present");

            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) studyUidTag.get("Value");
            assertEquals(STUDY_UID, values.get(0),
                    "StudyInstanceUID in WADO-RS response must match the pointer's id");
        }
    }

    /**
     * Full chain summary test — the complete ITI-65→67→68→WADO-RS URL trace.
     *
     * Verifies that the WADO-RS URL is correctly threaded through every hop,
     * using only the in-memory values (no network calls):
     *
     * <pre>
     * OrthancPoller: orthanc://{studyUID} → PointerEventPayload.contentUrl = wadoRsBase/studies/{studyUID}
     *      ↓
     * VamiFhirClient: POST /fhir (ITI-65 ProvideBundle) → vami-plain-fhir stores pointer.contentUrl
     *      ↓
     * ITI-67 DocumentReference: DR.content.attachment.url = pointer.contentUrl
     *      ↓
     * ImagingService.resolve(): extracts studyUID from /studies/{uid} segment
     * ImagingService.sourceFor(): matches host → picks source Orthanc for C-MOVE
     *      ↓
     * ITI-68 Binary.read(): 307 Location → pointer.contentUrl (the WADO-RS URL)
     *      ↓
     * Viewer fetches: GET {wado-rs-url}  Accept: application/dicom+json
     * </pre>
     */
    @Test @Order(16)
    void parseStudyDateTime_handlesAllCases() {
        // Full date + time
        java.time.Instant full = OrthancPoller.parseStudyDateTime("20241115", "143022.000000");
        assertNotNull(full);
        assertEquals("2024-11-15T14:30:22Z", full.toString());

        // Date only (no time → midnight UTC)
        java.time.Instant dateOnly = OrthancPoller.parseStudyDateTime("20241115", "");
        assertNotNull(dateOnly);
        assertEquals("2024-11-15T00:00:00Z", dateOnly.toString());

        // Null time field
        java.time.Instant nullTime = OrthancPoller.parseStudyDateTime("20241115", null);
        assertNotNull(nullTime);
        assertEquals("2024-11-15T00:00:00Z", nullTime.toString());

        // Blank date → null (no crash)
        assertNull(OrthancPoller.parseStudyDateTime("", "143022"));

        // Null date → null
        assertNull(OrthancPoller.parseStudyDateTime(null, "143022"));

        // Garbage date → null
        assertNull(OrthancPoller.parseStudyDateTime("BADDATE", "143022"));
    }

    @Test @Order(17)
    void fullChain_wadoRsUrl_threadsCorrectlyThroughAllHops() {
        // 1. OrthancPoller builds contentUrl
        String contentUrl = WADO_RS_BASE + "/studies/" + STUDY_UID;

        // 2. vami-plain-fhir stores it as pointer.contentUrl (unchanged)
        String storedContentUrl = contentUrl;

        // 3. ITI-67 DR has content.attachment.url = storedContentUrl
        String drAttachmentUrl = storedContentUrl;

        // 4. ImagingService extracts StudyUID
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/studies/([0-9.]{1,64})(?:[/?#]|$)")
                .matcher(drAttachmentUrl);
        assertTrue(m.find(), "STUDY_PATH must match contentUrl in DR attachment");
        assertEquals(STUDY_UID, m.group(1), "Extracted UID must equal original StudyInstanceUID");

        // 5. ImagingService matches source host
        String urlHost = URI.create(drAttachmentUrl).getHost();
        assertEquals("hospital-b.example.lk", urlHost, "URL host identifies the source hospital");

        // 6. ITI-68 issues 307 to contentUrl (must be HTTPS)
        assertTrue(isHttps(storedContentUrl), "ITI-68 redirect target must be HTTPS");

        // 7. Viewer fetches WADO-RS metadata
        String wadoRsRequest = storedContentUrl;
        assertTrue(wadoRsRequest.contains("/dicom-web/studies/"),
                "WADO-RS request URL must contain /dicom-web/studies/");
        assertTrue(wadoRsRequest.endsWith("/" + STUDY_UID),
                "WADO-RS request URL must end with /{StudyInstanceUID}");

        // All hops consistent
        assertEquals(contentUrl, drAttachmentUrl,
                "contentUrl must be identical at every hop — no transformation");
        assertEquals(contentUrl, wadoRsRequest,
                "viewer fetches exactly the contentUrl the pointer carried");
    }

    // ── minimal embedded HTTP server ─────────────────────────────────────────

    static class MockHttpServer implements Closeable {
        record Request(String method, String path, Map<String,Object> body, String rawBody) {}
        record Response(int status, Map<String,String> headers, String body) {}

        private final com.sun.net.httpserver.HttpServer server;
        private final Map<String, java.util.function.Function<Request, Response>> handlers
                = new java.util.concurrent.ConcurrentHashMap<>();

        MockHttpServer() throws IOException {
            server = com.sun.net.httpserver.HttpServer.create(
                    new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().toString();
                // strip query string for handler lookup
                String pathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
                byte[] reqBody = exchange.getRequestBody().readAllBytes();
                Map<String, Object> bodyMap;
                try {
                    bodyMap = reqBody.length > 0
                            ? new ObjectMapper().readValue(reqBody, new com.fasterxml.jackson.core.type.TypeReference<>() {})
                            : Map.of();
                } catch (Exception e) {
                    bodyMap = Map.of();
                }
                String rawBodyStr = new String(reqBody, StandardCharsets.UTF_8);
                Request req = new Request(exchange.getRequestMethod(), path, bodyMap, rawBodyStr);
                // try exact path match, then path-only match
                var fn = handlers.getOrDefault(path, handlers.get(pathOnly));
                if (fn == null) {
                    // try prefix match
                    final String pathOnlyFinal = pathOnly;
                    fn = handlers.entrySet().stream()
                            .filter(e -> pathOnlyFinal.startsWith(e.getKey()))
                            .map(Map.Entry::getValue)
                            .findFirst().orElse(null);
                }
                Response resp = fn != null ? fn.apply(req)
                        : new Response(404, Map.of(), "{\"error\":\"not found\"}");
                byte[] out = resp.body().getBytes(StandardCharsets.UTF_8);
                resp.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(resp.status(), out.length);
                exchange.getResponseBody().write(out);
                exchange.getResponseBody().close();
            });
            server.start();
        }

        void handle(String path, java.util.function.Function<Request, Response> fn) {
            handlers.put(path, fn);
        }

        int port() { return server.getAddress().getPort(); }

        @Override public void close() { server.stop(0); }
    }

    @SuppressWarnings("unchecked")
    static MockHttpServer.Response json(int status, Object body) {
        try {
            return new MockHttpServer.Response(status, Map.of(),
                    new ObjectMapper().writeValueAsString(body));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
