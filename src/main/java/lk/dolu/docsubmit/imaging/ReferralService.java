package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lk.dolu.docsubmit.config.ServiceClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Referral = push a study from this hospital's Orthanc to the Central Orthanc (an Orthanc HTTP peer),
 * tracking it as a job: queued, pushing, failed or on-central. The source copy stays. A failed job is
 * retried on request; pushing a study Central already has adds no duplicate images. When the push
 * succeeds this service also registers a Central pointer for the study in the Record Locator (its own
 * pointer key, next to the source hospital's pointer, so the Record Locator can prefer Central and
 * fall back to the source).
 */
@Service
@ConditionalOnProperty(name = "imaging.orthanc.enabled", havingValue = "true")
public class ReferralService {
    private static final Logger log = LoggerFactory.getLogger(ReferralService.class);
    static final Pattern STUDY_UID = Pattern.compile("[0-9.]{1,64}");
    static final Pattern PHN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9\\-]{2,39}");
    private static final String PHN_SYSTEM = "http://fhir.health.gov.lk/ips/identifier/phn";

    public static class ReferralException extends RuntimeException {
        public final HttpStatus status;
        public ReferralException(HttpStatus status, String message) { super(message); this.status = status; }
    }

    private final RestClient http;
    private final ReferralJobRepository repo;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String orthanc, peer, vamiBase, vamiToken;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private VamiTokenProvider tokenProvider;
    private final boolean checkConsent;

    /** Registers the Central pointer once a study is on Central. Null = do not register (tests, or switched off). */
    interface PointerRegistrar { boolean register(String orthancStudyId, String studyUid, String phn); }
    private PointerRegistrar registrar;
    static final String PENDING_POINTER = "On Central, but the Record Locator pointer is not registered yet; it is retried when the status is read.";

    @Autowired(required = false)
    void configureCentralPointer(VamiFhirClient vami,
                                 @Value("${imaging.referral.register-central-pointer:true}") boolean on,
                                 @Value("${imaging.referral.central-wado-rs-base:https://bundle5-rl.duckdns.org/pacs-central/dicom-web}") String wadoBase,
                                 @Value("${imaging.referral.central-facility-hin:HIN-CENTRAL}") String hin,
                                 @Value("${imaging.referral.central-facility-name:Central imaging repository}") String hinName,
                                 @Value("${imaging.referral.central-pointer-key-prefix:central}") String keyPrefix) {
        if (!on || vami == null) return;
        String base = trim(wadoBase);
        this.registrar = (orthancId, uid, phn) -> {
            try {
                JsonNode st = mapper.readTree(http.get().uri(orthanc + "/studies/" + orthancId).retrieve().body(String.class));
                JsonNode main = st.path("MainDicomTags"), pat = st.path("PatientMainDicomTags");
                String name = pat.path("PatientName").asText("").strip();
                return vami.push(new PointerEventPayload(uid, phn, name.isBlank() ? null : name.replace("^", " ").strip(),
                        "ImagingStudy", OrthancPoller.modalityToLoinc(main.path("ModalitiesInStudy").asText("")),
                        "application/dicom+json", base + "/studies/" + uid, hin, hinName,
                        OrthancPoller.parseStudyDateTime(main.path("StudyDate").asText("").strip(), main.path("StudyTime").asText("").strip())), keyPrefix);
            } catch (Exception e) {
                log.warn("Central pointer for {} could not be prepared: {}", uid, e.getMessage());
                return false;
            }
        };
    }

    /** Test hook. */
    void setRegistrar(PointerRegistrar r) { this.registrar = r; }

    private void registerPointer(ReferralJob j) {
        if (registrar == null) return;
        boolean ok = registrar.register(j.getOrthancStudyId(), j.getStudyUid(), j.getPhn());
        j.update(ReferralJob.ON_CENTRAL, ok ? null : PENDING_POINTER, now());
    }

    @Autowired
    public ReferralService(ReferralJobRepository repo,
                           @Value("${imaging.orthanc.base-url:http://orthanc:8042}") String orthanc,
                           @Value("${imaging.referral.peer-name:central}") String peer,
                           @Value("${imaging.referral.check-consent:true}") boolean checkConsent,
                           @Value("${imaging.vami.fhir-base-url:http://vami-plain-fhir:8081}") String vamiBase,
                           @Value("${imaging.vami.token:}") String vamiToken) {
        this(RestClient.builder().build(), repo, orthanc, peer, checkConsent, vamiBase, vamiToken);
    }

    ReferralService(RestClient http, ReferralJobRepository repo, String orthanc, String peer,
                    boolean checkConsent, String vamiBase, String vamiToken) {
        this.http = http; this.repo = repo; this.orthanc = trim(orthanc); this.peer = peer;
        this.checkConsent = checkConsent; this.vamiBase = trim(vamiBase); this.vamiToken = vamiToken;
    }

    private static String trim(String s) { return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s; }
    private static OffsetDateTime now() { return OffsetDateTime.now(ServiceClock.ZONE); }

    /** Raise a referral. Idempotent per study: an active or completed one is returned, a failed one is retried. */
    public ReferralJob start(String referralId, String studyUid, String phn, String reason) {
        if (studyUid == null || !STUDY_UID.matcher(studyUid).matches())
            throw new ReferralException(HttpStatus.BAD_REQUEST, "studyInstanceUid must be a DICOM UID (digits and dots)");
        if (phn == null || !PHN.matcher(phn).matches())
            throw new ReferralException(HttpStatus.BAD_REQUEST, "phn must be 3-40 letters, digits or hyphens");
        if (referralId != null && !referralId.isBlank() && !referralId.matches("[A-Za-z0-9._\\-]{1,64}"))
            throw new ReferralException(HttpStatus.BAD_REQUEST, "referralId must be 1-64 letters, digits, dot, underscore or hyphen");

        var existing = repo.findFirstByStudyUidOrderByCreatedAtDesc(studyUid);
        if (existing.isPresent()) {
            ReferralJob j = existing.get();
            if (!j.getPhn().equals(phn)) throw new ReferralException(HttpStatus.CONFLICT, "This study was already referred for a different patient.");
            refresh(j);
            return ReferralJob.FAILED.equals(j.getStatus()) ? push(j) : j;
        }
        String id = referralId == null || referralId.isBlank() ? UUID.randomUUID().toString() : referralId;
        if (repo.existsById(id)) throw new ReferralException(HttpStatus.CONFLICT, "referralId already used for another study.");
        String orthancId = resolveStudy(studyUid, phn);
        requireConsent(phn, studyUid);
        ReferralJob j = repo.save(new ReferralJob(id, studyUid, phn, reason == null ? null : reason.substring(0, Math.min(500, reason.length())), now()));
        return push(j, orthancId);
    }

    public ReferralJob get(String id) {
        ReferralJob j = repo.findById(id).orElseThrow(() -> new ReferralException(HttpStatus.NOT_FOUND, "No such referral."));
        return refresh(j);
    }

    public List<ReferralJob> recent() { return repo.findTop50ByOrderByCreatedAtDesc(); }

    /** Run the push again for a failed referral. */
    public ReferralJob retry(String id) {
        ReferralJob j = repo.findById(id).orElseThrow(() -> new ReferralException(HttpStatus.NOT_FOUND, "No such referral."));
        refresh(j);
        if (!ReferralJob.FAILED.equals(j.getStatus()))
            throw new ReferralException(HttpStatus.CONFLICT, "Only a failed referral can be retried (this one is " + j.getStatus() + ").");
        return push(j);
    }

    private ReferralJob push(ReferralJob j) { return push(j, resolveStudy(j.getStudyUid(), j.getPhn())); }

    private ReferralJob push(ReferralJob j, String orthancId) {
        j.attempt();
        try {
            JsonNode r = mapper.readTree(http.post().uri(orthanc + "/peers/" + peer + "/store")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("Resources", List.of(orthancId), "Asynchronous", true))
                    .retrieve().body(String.class));
            String jobId = r.path("ID").asText(null);
            if (jobId == null) throw new IllegalStateException("Orthanc returned no job id");
            j.pushStarted(orthancId, jobId, now());
        } catch (Exception e) {
            log.warn("Referral {} push could not start: {}", j.getId(), e.getMessage());
            j.update(ReferralJob.FAILED, "Could not start the copy to Central: " + e.getMessage(), now());
        }
        return repo.save(j);
    }

    /** Bring a pushing job up to date with its Orthanc job. */
    ReferralJob refresh(ReferralJob j) {
        if (ReferralJob.ON_CENTRAL.equals(j.getStatus()) && PENDING_POINTER.equals(j.getMessage()) && registrar != null) {
            registerPointer(j);
            return repo.save(j);
        }
        if (!ReferralJob.PUSHING.equals(j.getStatus()) || j.getOrthancJobId() == null) return j;
        try {
            JsonNode o = mapper.readTree(http.get().uri(orthanc + "/jobs/" + j.getOrthancJobId()).retrieve().body(String.class));
            String state = o.path("State").asText("");
            switch (state) {
                case "Success" -> { j.update(ReferralJob.ON_CENTRAL, null, now()); registerPointer(j); }
                case "Failure" -> j.update(ReferralJob.FAILED, "Central copy failed: " + o.path("ErrorDescription").asText("unknown error"), now());
                default -> { return j; }   // Pending / Running / Retry / Paused: still going
            }
            return repo.save(j);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) { j.update(ReferralJob.FAILED, "The copy job was lost (Orthanc restarted?); retry the referral.", now()); return repo.save(j); }
            return j;     // Orthanc briefly unreachable: keep showing "pushing"
        } catch (Exception e) {
            return j;
        }
    }

    private String resolveStudy(String studyUid, String phn) {
        try {
            JsonNode found = mapper.readTree(http.post().uri(orthanc + "/tools/lookup").contentType(MediaType.TEXT_PLAIN).body(studyUid).retrieve().body(String.class));
            String id = null;
            for (JsonNode n : found) if ("Study".equals(n.path("Type").asText())) { id = n.path("ID").asText(); break; }
            if (id == null) throw new ReferralException(HttpStatus.NOT_FOUND, "That study is not in this hospital's Orthanc.");
            JsonNode s = mapper.readTree(http.get().uri(orthanc + "/studies/" + id).retrieve().body(String.class));
            String pid = s.path("PatientMainDicomTags").path("PatientID").asText("");
            if (!pid.equals(phn)) throw new ReferralException(HttpStatus.CONFLICT, "The study belongs to a different patient than the PHN given.");
            return id;
        } catch (ReferralException e) { throw e; }
        catch (Exception e) { throw new ReferralException(HttpStatus.BAD_GATEWAY, "Could not reach this hospital's Orthanc: " + e.getMessage()); }
    }

    /** The existing consent flag: the study's pointer must be visible in the Record Locator with consent-accessible=true. */
    private void requireConsent(String phn, String studyUid) {
        if (!checkConsent) return;
        JsonNode bundle;
        try {
            URI uri = URI.create(vamiBase + "/fhir/DocumentReference?_count=200&patient.identifier="
                    + URLEncoder.encode(PHN_SYSTEM + "|" + phn, StandardCharsets.UTF_8));
            RestClient.RequestHeadersSpec<?> req = http.get().uri(uri).headers(h -> {
                h.set("Accept", "application/fhir+json");
                String dyn = tokenProvider == null ? null : tokenProvider.bearer();
                if (dyn != null) h.setBearerAuth(dyn);
                else if (vamiToken != null && !vamiToken.isBlank()) h.setBearerAuth(vamiToken);
            });
            bundle = mapper.readTree(req.retrieve().body(String.class));
        } catch (Exception e) {
            throw new ReferralException(HttpStatus.BAD_GATEWAY, "Could not check consent in the Record Locator: " + e.getMessage());
        }
        for (JsonNode entry : bundle.path("entry")) {
            JsonNode d = entry.path("resource");
            boolean forStudy = false;
            for (JsonNode c : d.path("content")) if (c.path("attachment").path("url").asText("").contains("/studies/" + studyUid)) forStudy = true;
            if (!forStudy) continue;
            for (JsonNode ext : d.path("extension"))
                if (ext.path("url").asText("").endsWith("consent-accessible"))
                    if (ext.path("valueBoolean").asBoolean(true)) return;
                    else throw new ReferralException(HttpStatus.FORBIDDEN, "The patient's consent does not allow this study to be shared.");
            return;     // pointer visible without the flag: nothing restricts it
        }
        throw new ReferralException(HttpStatus.CONFLICT, "No accessible Record Locator pointer for this study (not registered yet, or restricted by consent).");
    }
}
