package lk.dolu.docsubmit.imaging;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Test helper: instantiates OrthancPoller + its dependencies without a full Spring context
 * and exposes utilities needed by {@link ItiTransactionFlowTest}.
 *
 * Uses Spring's EmbeddedDatabaseBuilder for H2, ReflectionTestUtils for @Value fields,
 * and plain new() for the Spring-free pieces.
 */
public class OrthancPollerTestHelper {

    private static final Pattern PHN_PATTERN = Pattern.compile("\\d{10}");

    // LOINC table — mirrors OrthancPoller exactly
    private static final Set<String> CT = Set.of("CT");
    private static final Set<String> MR = Set.of("MR");
    private static final Set<String> US = Set.of("US");
    private static final Set<String> MG = Set.of("MG");

    /**
     * Public mirror of OrthancPoller#modalityToLoinc (package-private in production).
     * Extracted here so ItiTransactionFlowTest can verify the mapping table without
     * accessing the private method directly.
     */
    public static String modalityToLoinc(String modalities) {
        if (modalities == null || modalities.isBlank()) return "18748-4";
        Set<String> codes = Set.of(modalities.split("[\\s,\\\\]+"));
        if (codes.stream().anyMatch(CT::contains)) return "18747-6";
        if (codes.stream().anyMatch(MR::contains)) return "18755-9";
        if (codes.stream().anyMatch(US::contains)) return "18760-9";
        if (codes.stream().anyMatch(MG::contains)) return "26347-5";
        return "18748-4";
    }

    /**
     * Runs one full poll cycle against the given mock Orthanc and vami-plain-fhir, without
     * a Spring context. Uses an in-memory H2 database for the cursor table so
     * this call is entirely self-contained.
     *
     * <p>This exercises the same code path as the production OrthancPoller:
     * <ol>
     *   <li>Load cursor from H2 (starts at 0)</li>
     *   <li>GET /changes?since=0&limit=100 on orthancBase</li>
     *   <li>Filter StableStudy events</li>
     *   <li>GET /studies/{id} for each</li>
     *   <li>Build PointerEventPayload</li>
     *   <li>POST /fhir on vamiFhirBase via VamiFhirClient (ITI-65 MHD ProvideBundle)</li>
     *   <li>Persist new cursor to H2</li>
     * </ol>
     *
     * @param orthancBase   mock Orthanc base URL (e.g. http://127.0.0.1:{port})
     * @param wadoRsBase    public WADO-RS base used as content URL in the ITI-65 attachment
     * @param vamiFhirBase  mock vami-plain-fhir base URL (e.g. http://127.0.0.1:{port})
     * @param facilityHin   facility HIN
     * @param facilityName  facility display name
     */
    public static void runOnePollCycle(
            String orthancBase,
            String wadoRsBase,
            String vamiFhirBase,
            String facilityHin,
            String facilityName) {

        // ── H2 cursor store ───────────────────────────────────────────────
        DataSource ds = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .build();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE orthanc_cursor (id VARCHAR(32) NOT NULL PRIMARY KEY, " +
                "seq BIGINT NOT NULL, updated_at TIMESTAMP)");

        OrthancCursorRepository cursor = new OrthancCursorRepository(jdbc);

        // ── VamiFhirClient ────────────────────────────────────────────────
        // homeCommunityId can be any placeholder for tests
        VamiFhirClient vamiClient = new VamiFhirClient(
                vamiFhirBase, "",
                "urn:oid:2.25.test-only");

        // ── OrthancPoller via ReflectionTestUtils ─────────────────────────
        OrthancPoller poller = new OrthancPoller(
                new com.fasterxml.jackson.databind.ObjectMapper(), cursor, vamiClient);
        ReflectionTestUtils.setField(poller, "orthancBaseUrl", orthancBase);
        ReflectionTestUtils.setField(poller, "wadoRsBase",     wadoRsBase);
        ReflectionTestUtils.setField(poller, "facilityHin",    facilityHin);
        ReflectionTestUtils.setField(poller, "facilityName",   facilityName);

        // loadCursor() reads the @Value fields — call it after injection
        poller.loadCursor();

        // Run one poll cycle synchronously (bypasses @Scheduled)
        poller.poll();
    }
}
