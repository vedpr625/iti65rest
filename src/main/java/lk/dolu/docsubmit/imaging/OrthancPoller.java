package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Polls this hospital's Orthanc instance via its Changes API
 * ({@code GET /changes?since=X&limit=100}) and pushes a pointer to the
 * national FHIR document registry (vami-plain-fhir) via IHE MHD ITI-65
 * ProvideBundle for every {@code StableStudy} event.
 *
 * <p>Enabled per-hospital via {@code imaging.orthanc.enabled=true} in the
 * adapter's environment (disabled by default so the adapter starts up without
 * Orthanc configured). Requires:
 * <ul>
 *   <li>{@code imaging.orthanc.base-url} — Orthanc REST base, e.g.
 *       {@code http://orthanc:8042}</li>
 *   <li>{@code imaging.orthanc.wado-rs-base} — public WADO-RS base used as
 *       the pointer's retrieval URL, e.g.
 *       {@code https://hospital.example.lk/dicom-web}. Must match the
 *       {@code IMAGING_SOURCES[].host} in viewer-bff so the BFF can route
 *       the "Copy to local" request correctly.</li>
 *   <li>{@code imaging.orthanc.facility-hin} — HIN of this hospital.</li>
 *   <li>{@code imaging.orthanc.facility-name} — display name (optional).</li>
 *   <li>{@code imaging.vami.fhir-base-url} — vami-plain-fhir base URL, e.g.
 *       {@code http://vami-plain-fhir:8081}</li>
 * </ul>
 *
 * <p>The poll cursor is persisted to the {@code orthanc_cursor} table so a
 * restart resumes from where it left off rather than replaying the full
 * Orthanc change log from change 0.
 *
 * <p>PHN validation: DICOM PatientID must be 3-40 letters, digits or hyphens
 * (see {@link #isValidPhn}). Studies with a missing or malformed PatientID are
 * skipped with a warning.
 *
 * <p>Re-scanning: the persisted cursor only moves forward, so a study skipped earlier
 * is not revisited after the cause is fixed. Set {@code imaging.orthanc.restart-cursor-at}
 * (env {@code IMAGING_ORTHANC_RESTART_CURSOR_AT}, e.g. {@code 0}) for one start to
 * re-read Orthanc's change log from that sequence number. Pointers already registered
 * are replayed harmlessly (same URL and type), so this is safe; remove the setting afterwards.
 */
@Component
@ConditionalOnProperty(name = "imaging.orthanc.enabled", havingValue = "true", matchIfMissing = false)
public class OrthancPoller {

    private static final Logger log = LoggerFactory.getLogger(OrthancPoller.class);
    private static final int PAGE_SIZE = 100;
    private static final String STABLE_STUDY = "StableStudy";
    /**
     * PHN shapes in use are not only 10 digits (e.g. "BHH0001149", "0165-QCG9HD-7").
     * vami-plain-fhir accepts [A-Za-z0-9][A-Za-z0-9-]{0,63}; the viewer service accepts 3-40 characters of
     * [A-Za-z0-9-]. Accept the overlap, so a pointer that is registered can always be opened in the viewer.
     */
    private static final Pattern PHN_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9\\-]{2,39}");

    static boolean isValidPhn(String phn) {
        return phn != null && PHN_PATTERN.matcher(phn).matches();
    }

    // LOINC codes for common modalities — maps DICOM ModalitiesInStudy to IHE LOINC document types.
    private static final Set<String> CT = Set.of("CT");
    private static final Set<String> MR = Set.of("MR");
    private static final Set<String> US = Set.of("US");
    private static final Set<String> MG = Set.of("MG");

    @Value("${imaging.orthanc.base-url}")
    private String orthancBaseUrl;

    @Value("${imaging.orthanc.wado-rs-base}")
    private String wadoRsBase;

    @Value("${imaging.orthanc.facility-hin}")
    private String facilityHin;

    @Value("${imaging.orthanc.facility-name:}")
    private String facilityName;

    /** dcm4chee REST base, e.g. http://host.docker.internal:8080/dcm4chee-arc. Blank = no worklist lookup. */
    @Value("${imaging.worklist.base-url:}")
    private String worklistBaseUrl;

    @Value("${imaging.worklist.aet:WORKLIST}")
    private String worklistAet;

    /** true = the facility column shows the ordering hospital from the HL7 order, instead of the configured name. */
    @Value("${imaging.worklist.use-ordering-facility:false}")
    private boolean useOrderingFacility;

    /** Blank (default) = resume from the persisted cursor; a number = restart the scan from that Orthanc change sequence. */
    @Value("${imaging.orthanc.restart-cursor-at:}")
    private String restartCursorAt = "";

    private final RestClient restClient;
    /** Worklist lookups must never stall the poller: give up after a few seconds. */
    private final RestClient worklistClient;
    private final ObjectMapper objectMapper;
    private final OrthancCursorRepository cursorRepository;
    private final VamiFhirClient vamiFhirClient;

    /** In-memory hot copy; persisted to DB after each page. */
    private final AtomicLong since = new AtomicLong(0);

    public OrthancPoller(ObjectMapper objectMapper,
                         OrthancCursorRepository cursorRepository,
                         VamiFhirClient vamiFhirClient) {
        this.objectMapper    = objectMapper;
        this.cursorRepository = cursorRepository;
        this.vamiFhirClient  = vamiFhirClient;
        this.restClient = RestClient.builder().build();
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(3000);
        this.worklistClient = RestClient.builder().requestFactory(factory).build();
    }

    @PostConstruct
    public void loadCursor() {
        if (orthancBaseUrl != null && !orthancBaseUrl.startsWith("https://")) {
            log.warn("imaging.orthanc.base-url '{}' is not HTTPS — patient data may be in plain text in transit",
                    orthancBaseUrl);
        }
        long persisted = cursorRepository.load();
        long start = persisted;
        if (restartCursorAt != null && !restartCursorAt.isBlank()) {
            try {
                start = Math.max(0, Long.parseLong(restartCursorAt.strip()));
                log.warn("imaging.orthanc.restart-cursor-at={} — re-scanning Orthanc changes from {} (persisted cursor was {}); "
                        + "remove this setting after one run", restartCursorAt.strip(), start, persisted);
            } catch (NumberFormatException e) {
                log.warn("imaging.orthanc.restart-cursor-at '{}' is not a number, ignoring", restartCursorAt);
            }
        }
        since.set(start);
        log.info("orthanc poller starting at cursor {}", start);
    }

    @Scheduled(fixedDelayString = "${imaging.orthanc.poll-interval-ms:30000}")
    public void poll() {
        boolean done = false;
        while (!done) {
            JsonNode page;
            try {
                String url  = orthancBaseUrl + "/changes?since=" + since.get() + "&limit=" + PAGE_SIZE;
                String body = restClient.get().uri(url).retrieve().body(String.class);
                if (body == null) { log.debug("orthanc returned empty body, skipping"); return; }
                page = objectMapper.readTree(body);
            } catch (Exception e) {
                log.debug("orthanc unreachable: {}", e.getMessage());
                return;
            }

            for (JsonNode change : page.path("Changes")) {
                if (STABLE_STUDY.equals(change.path("ChangeType").asText())) {
                    try {
                        processStudy(change.path("ID").asText());
                    } catch (Exception e) {
                        log.warn("failed to process study {}: {}", change.path("ID").asText(), e.getMessage());
                    }
                }
            }

            long newCursor = page.path("Last").asLong(since.get());
            since.set(newCursor);
            cursorRepository.save(newCursor);
            done = page.path("Done").asBoolean(true);
        }
    }

    /** What the HL7 order (dcm4chee modality worklist) says about a study. Both fields may be null. */
    record Order(String physician, String facility) {
        static final Order NONE = new Order(null, null);
    }

    /** Looks the order up by accession number. Any failure means "no order data": the pointer is still created. */
    Order lookupOrder(String accession) {
        if (worklistBaseUrl == null || worklistBaseUrl.isBlank() || accession == null || accession.isBlank()) {
            return Order.NONE;
        }
        try {
            String body = worklistClient.get()
                    .uri(worklistBaseUrl + "/aets/" + worklistAet + "/rs/mwlitems?AccessionNumber={a}", accession)
                    .retrieve()
                    .body(String.class);
            return parseOrder(body);
        } catch (Exception e) {
            log.warn("worklist lookup failed for accession {}: {}", accession, e.getMessage());
            return Order.NONE;
        }
    }

    /** DICOM JSON of one or more worklist items: 00080090 referring physician, 00100021 issuer of patient ID. */
    Order parseOrder(String json) {
        if (json == null || json.isBlank()) return Order.NONE;
        try {
            JsonNode first = objectMapper.readTree(json).path(0);
            String doctor = first.path("00080090").path("Value").path(0).path("Alphabetic").asText("")
                    .replace("^", " ").strip();
            String facility = first.path("00100021").path("Value").path(0).asText("").strip();
            return new Order(doctor.isBlank() ? null : doctor, facility.isBlank() ? null : facility);
        } catch (Exception e) {
            return Order.NONE;
        }
    }

    void processStudy(String orthancStudyId) {
        JsonNode study;
        try {
            String body = restClient.get()
                    .uri(orthancBaseUrl + "/studies/" + orthancStudyId)
                    .retrieve()
                    .body(String.class);
            study = objectMapper.readTree(body);
        } catch (Exception e) {
            log.warn("could not read study {}: {}", orthancStudyId, e.getMessage());
            return;
        }

        JsonNode mainTags    = study.path("MainDicomTags");
        JsonNode patientTags = study.path("PatientMainDicomTags");

        String studyInstanceUid = mainTags.path("StudyInstanceUID").asText("").strip();
        String phn              = patientTags.path("PatientID").asText("").strip();
        String patientName      = patientTags.path("PatientName").asText("").strip();
        String modalities       = mainTags.path("ModalitiesInStudy").asText("");
        String studyDate        = mainTags.path("StudyDate").asText("").strip();
        String studyTime        = mainTags.path("StudyTime").asText("").strip();
        String accession        = mainTags.path("AccessionNumber").asText("").strip();

        if (studyInstanceUid.isBlank() || phn.isBlank()) {
            log.warn("study {} missing StudyInstanceUID or PatientID, skipping", orthancStudyId);
            return;
        }
        if (!isValidPhn(phn)) {
            log.warn("study {} has invalid PatientID '{}' (expected 3-40 letters, digits or hyphens), skipping",
                    orthancStudyId, phn);
            return;
        }

        Order order = lookupOrder(accession);
        PointerEventPayload payload = new PointerEventPayload(
                studyInstanceUid,
                phn,
                patientName.isBlank() ? null : patientName.replace("^", " ").strip(),
                "ImagingStudy",
                modalityToLoinc(modalities),
                "application/dicom+json",
                wadoRsBase.endsWith("/") ? wadoRsBase.substring(0, wadoRsBase.length() - 1) + "/studies/" + studyInstanceUid
                        : wadoRsBase + "/studies/" + studyInstanceUid,
                facilityHin,
                facilityName.isBlank() ? null : facilityName,
                parseStudyDateTime(studyDate, studyTime),
                order.physician(),
                useOrderingFacility ? order.facility() : null
        );

        // VamiFhirClient.push() logs success and failure — no duplicate log here.
        vamiFhirClient.push(payload);
    }

    /**
     * Parses DICOM StudyDate (YYYYMMDD) + StudyTime (HHMMSS or HHMMSS.ffffff),
     * both in UTC (Orthanc normalises to UTC internally).
     * Returns null if StudyDate is absent or unparseable — the BFF then falls
     * back to DocumentReference.date (indexing time).
     */
    static Instant parseStudyDateTime(String studyDate, String studyTime) {
        if (studyDate == null || studyDate.length() != 8) return null;
        try {
            LocalDate date = LocalDate.parse(studyDate, DateTimeFormatter.BASIC_ISO_DATE);
            LocalTime time = LocalTime.MIDNIGHT;
            if (studyTime != null && studyTime.length() >= 6) {
                // HHMMSS or HHMMSS.ffffff — take only the first 6 chars for the time part
                String hms = studyTime.substring(0, 6);
                try { time = LocalTime.parse(hms, DateTimeFormatter.ofPattern("HHmmss")); }
                catch (DateTimeParseException ignored) { /* keep MIDNIGHT */ }
            }
            return LocalDateTime.of(date, time).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            log.debug("could not parse StudyDate='{}' StudyTime='{}': {}", studyDate, studyTime, e.getMessage());
            return null;
        }
    }

    /**
     * Maps DICOM ModalitiesInStudy to a LOINC document-type code.
     * Uses set membership (not substring) to avoid "OCT", "CBCT", "SCT"
     * matching "CT".
     */
    static String modalityToLoinc(String modalities) {
        Set<String> codes = Set.of(modalities.split("[\\s,\\\\]+"));
        if (codes.stream().anyMatch(CT::contains)) return "18747-6";
        if (codes.stream().anyMatch(MR::contains)) return "18755-9";
        if (codes.stream().anyMatch(US::contains)) return "18760-9";
        if (codes.stream().anyMatch(MG::contains)) return "26347-5";
        return "18748-4"; // generic imaging study
    }
}
