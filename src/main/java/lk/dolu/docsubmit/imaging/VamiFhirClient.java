package lk.dolu.docsubmit.imaging;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.BundleEntryRequestComponent;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.ListResource;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * HTTP client that pushes a new imaging-study pointer to the national FHIR
 * document registry (vami-plain-fhir) via IHE MHD ITI-65 ProvideBundle
 * ({@code POST /fhir}).
 *
 * <p>This replaces the old {@code RecordLocatorClient} which posted to
 * {@code POST /pointer-events} on record-locator-b6 (now discarded). The
 * ITI-65 path aligns the Orthanc bridge with the HHIMS-submitted documents
 * path ({@link lk.dolu.docsubmit.repositoryclient.FhirDocumentRepositoryClient})
 * — both now go through the same national FHIR server.
 *
 * <p><b>WADO-RS attachment, not inline bytes</b>: DICOM studies are large and
 * already stored in Orthanc. Rather than fetching all bytes over DICOM and
 * re-uploading them, the Binary entry carries the WADO-RS study URL as a
 * URL-reference attachment (Binary.data is not set). vami-plain-fhir stores
 * this URL as the pointer's {@code contentUrl}, and ITI-68 (Binary retrieve)
 * redirects the viewer to it. The viewer then fetches the study directly from
 * Orthanc/DICOM-web using its own WADO-RS credentials.
 *
 * <p><b>PHN system</b>: vami-plain-fhir's {@code PointerFhirMapper} accepts
 * two systems — the IG-canonical
 * {@code http://fhir.health.gov.lk/ips/identifier/phn} and the legacy
 * {@code https://dhp.gov.lk/fhir/identifier/phn}. This client uses the
 * IG-canonical form.
 *
 * <p>Only active when {@code imaging.orthanc.enabled=true} (same gate as
 * {@link OrthancPoller}).
 */
@Component
@ConditionalOnProperty(name = "imaging.orthanc.enabled", havingValue = "true", matchIfMissing = false)
public class VamiFhirClient {

    private static final Logger log = LoggerFactory.getLogger(VamiFhirClient.class);

    // vami-plain-fhir's PointerFhirMapper accepts this system (IG-canonical)
    // and also the legacy https://dhp.gov.lk/fhir/identifier/phn.
    private static final String PHN_SYSTEM = "http://fhir.health.gov.lk/ips/identifier/phn";

    private static final String MHD_SUBMISSIONSET_SYSTEM =
            "https://profiles.ihe.net/ITI/MHD/CodeSystem/MHDlistTypes";

    // vami-plain-fhir hard-rejects (400) any DocumentReference that lacks
    // this extension (see PointerFhirMapper#requireConsentPresent).
    // Imaging studies pushed from Orthanc are always "accessible" — no per-study
    // consent decision is available at this layer, so true is sent unconditionally.
    private static final String EXT_CONSENT_ACCESSIBLE =
            "https://dhp.gov.lk/fhir/StructureDefinition/consent-accessible";

    // vami-plain-fhir also requires the ihe-sourceId extension on the
    // SubmissionSet (List) — identifies the submitting system for audit.
    private static final String EXT_IHE_SOURCE_ID =
            "https://profiles.ihe.net/ITI/MHD/StructureDefinition/ihe-sourceId";

    /**
     * Optional namespace for this poller's pointer keys, e.g. {@code central}.
     *
     * <p>vami-plain-fhir treats {@code DocumentReference.masterIdentifier.value} as the
     * document's global identity (the system part is ignored) and rejects a second CURRENT
     * pointer with the same value but different content. The default key is
     * {@code imaging-<StudyInstanceUID>}, so a study that exists on two Orthancs with the
     * same UID (a referral copy pushed from a hospital to Central) would be rejected when
     * the second Orthanc's poller registers it.
     *
     * <p>Empty (default) keeps the original keys exactly. A non-empty value gives
     * {@code imaging-<prefix>-<uid>} and {@code img-ss-<prefix>-<uid tail>}, so the copy gets
     * its own pointer next to the source hospital's pointer.
     */
    @Value("${imaging.orthanc.pointer-key-prefix:}")
    private String pointerKeyPrefix = "";

    private final RestClient restClient;
    private final IParser fhirJsonParser;
    private final String fhirBaseUrl;
    private final String homeCommunityId;

    /** {@code "<prefix>-"} when a prefix is configured, otherwise the empty string. */
    private String keyNamespace() {
        String x = pointerKeyPrefix == null ? "" : pointerKeyPrefix.strip();
        return x.isEmpty() ? "" : x + "-";
    }

    public VamiFhirClient(
            @Value("${imaging.vami.fhir-base-url}") String fhirBaseUrl,
            @Value("${imaging.vami.token:}") String vamiToken,
            @Value("${adapter.home-community-id:urn:oid:2.25.100000000000000000000000000000000000001}")
            String homeCommunityId) {
        this.fhirBaseUrl = fhirBaseUrl.endsWith("/")
                ? fhirBaseUrl.substring(0, fhirBaseUrl.length() - 1)
                : fhirBaseUrl;
        this.homeCommunityId = homeCommunityId;
        log.info("VamiFhirClient initialised — ITI-65 bundles will be POSTed to {}/fhir", this.fhirBaseUrl);
        this.fhirJsonParser = FhirContext.forR4().newJsonParser().setPrettyPrint(false);

        RestClient.Builder builder = RestClient.builder();
        if (vamiToken != null && !vamiToken.isBlank()) {
            builder.defaultHeader("Authorization", "Bearer " + vamiToken);
        }
        this.restClient = builder.build();
    }

    /**
     * Builds an ITI-65 MHD ProvideBundle for the given imaging study and POSTs
     * it to vami-plain-fhir. Returns {@code true} when the pointer was accepted
     * (HTTP 200). Returns {@code false} on any error so the caller can log and
     * continue without aborting the poll cycle.
     */
    public boolean push(PointerEventPayload payload) { return push(payload, null); }

    /**
     * Same as {@link #push(PointerEventPayload)} but with its own pointer-key prefix (for example
     * {@code central}), so a copy of a study gets its own pointer next to the source hospital's pointer.
     * A null prefix keeps the configured one.
     */
    public boolean push(PointerEventPayload payload, String keyPrefix) {
        Bundle bundle = buildBundle(payload, keyPrefix == null ? keyNamespace() : (keyPrefix.isBlank() ? "" : keyPrefix.strip() + "-"));
        String json = fhirJsonParser.encodeResourceToString(bundle);

        try {
            restClient.post()
                    .uri(fhirBaseUrl + "/fhir")
                    .contentType(MediaType.parseMediaType("application/fhir+json"))
                    .body(json)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        byte[] bytes = res.getBody().readAllBytes();
                        String responseBody = new String(bytes, StandardCharsets.UTF_8);
                        String excerpt = responseBody.length() > 500
                                ? responseBody.substring(0, 500) + "..."
                                : responseBody;
                        throw new RuntimeException("vami-plain-fhir ITI-65 returned "
                                + res.getStatusCode().value()
                                + " for study " + payload.id() + ": " + excerpt);
                    })
                    .toEntity(String.class);
            log.info("ITI-65 pointer registered: study={} phn=*** facility={}",
                    payload.id(), payload.facilityHin());
            return true;
        } catch (Exception e) {
            log.warn("vami ITI-65 push failed for study {}: {}", payload.id(), e.getMessage());
            return false;
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Bundle builder — ITI-65 MHD ProvideBundle (URL-reference Binary shape)
    // ─────────────────────────────────────────────────────────────────────────

    private Bundle buildBundle(PointerEventPayload p, String ns) {
        String patientUuid = "urn:uuid:" + UUID.randomUUID();
        String docRefUuid  = "urn:uuid:" + UUID.randomUUID();
        String binaryUuid  = "urn:uuid:" + UUID.randomUUID();
        String listUuid    = "urn:uuid:" + UUID.randomUUID();
        Date   now         = Date.from(Instant.now());

        // ── Patient ───────────────────────────────────────────────────────────
        Patient patient = new Patient();
        patient.addIdentifier()
                .setSystem(PHN_SYSTEM)
                .setValue(p.phn());
        if (p.patientName() != null && !p.patientName().isBlank()) {
            patient.addName().setText(p.patientName());
        }

        // ── Binary (URL-reference — no inline bytes) ──────────────────────────
        // The Binary entry does NOT carry base64 data for DICOM studies. Instead
        // the WADO-RS study URL is embedded in the DocumentReference attachment
        // (content[0].attachment.url), and vami-plain-fhir resolves that
        // Bundle-internal cross-reference to store it as the pointer's contentUrl.
        // vami's BinaryProvider / BinaryRedirectInterceptor then issues a 307
        // to that URL on ITI-68 Binary retrieve, letting the viewer fetch the
        // study directly from Orthanc/DICOM-web.
        //
        // Why keep the Binary entry at all: ProvideBundleProvider#storeDocumentsSlice
        // iterates Bundle entries looking for Binary resources to register a
        // content_blob_id. A URL-reference Binary (no data) is registered with
        // the WADO-RS URL as its contentUrl directly (ProvideBundleProvider
        // detects data == null and uses attachment.url as a pass-through).
        // Without this entry the DocumentReference's attachment.url stays as
        // a bare urn:uuid: fullUrl with no resolved contentUrl.
        //
        // For DICOM, contentType is application/dicom+json (the WADO-RS JSON
        // metadata format). The viewer uses this MIME type to decide how to
        // open the study (WADO-RS viewer path vs. document viewer path).
        org.hl7.fhir.r4.model.Binary binary = new org.hl7.fhir.r4.model.Binary();
        binary.setContentType(p.contentType()); // application/dicom+json

        // ── DocumentReference ─────────────────────────────────────────────────
        DocumentReference docRef = new DocumentReference();
        docRef.setStatus(Enumerations.DocumentReferenceStatus.CURRENT);
        docRef.getMasterIdentifier()
                .setSystem(homeCommunityId)
                .setValue("imaging-" + ns + p.id()); // StudyInstanceUID (+ optional namespace) is the global dedup key
        docRef.addExtension(EXT_CONSENT_ACCESSIBLE, new BooleanType(true));
        docRef.getType()
                .addCoding()
                .setSystem("http://loinc.org")
                .setCode(p.docTypeLoinc());
        // DocumentReference.subject MUST reference the Patient entry's fullUrl
        // (urn:uuid:…) — vami-plain-fhir's PointerFhirMapper#extractPhn
        // resolves this cross-reference to find the Patient and then its PHN.
        docRef.setSubject(new Reference(patientUuid));
        docRef.setDate(now);
        // context.period.start = when the study was actually performed (DICOM StudyDate+Time).
        // The BFF's DocRefMapper reads this for the timeline date column when date is absent,
        // and it is the semantically correct "clinical event date" for ITI-67 date searches.
        // Falls back gracefully: if studyDateTime is null, period is left unset and the BFF
        // uses DocumentReference.date (indexing time) instead.
        if (p.studyDateTime() != null) {
            docRef.getContext().getPeriod().setStartElement(
                    new DateTimeType(java.util.Date.from(p.studyDateTime())));
        }
        // Always set facilityType so the BFF can group by facility in the timeline.
        // facilityHin goes in as code (used by DocRefMapper for encounterKey grouping);
        // facilityName goes in as display (shown to the clinician). If name is blank,
        // the HIN doubles as display so the facility column is never empty.
        String facilityDisplay = (p.facilityName() != null && !p.facilityName().isBlank())
                ? p.facilityName() : p.facilityHin();
        // When the name comes from the HL7 order (worklist), the configured HIN would describe a different
        // hospital than the name, so the coding then carries the name only (as documents sent through the form do).
        boolean fromOrder = p.orderingFacility() != null && !p.orderingFacility().isBlank();
        if (fromOrder) {
            facilityDisplay = p.orderingFacility();
        }
        if (p.referringPhysician() != null && !p.referringPhysician().isBlank()) {
            docRef.addAuthor().setDisplay(p.referringPhysician());
        }
        docRef.getCustodian().setDisplay(facilityDisplay);
        var facilityCoding = docRef.getContext().getFacilityType().addCoding().setDisplay(facilityDisplay);
        if (!fromOrder) facilityCoding.setCode(p.facilityHin());

        DocumentReference.DocumentReferenceContentComponent content =
                new DocumentReference.DocumentReferenceContentComponent();
        Attachment attachment = new Attachment();
        attachment.setContentType(p.contentType());
        // The WADO-RS URL — stored as the pointer's contentUrl by vami-plain-fhir
        // when it resolves this Bundle-internal reference during ingest.
        // ITI-68 Binary retrieve will 307-redirect the viewer to this URL.
        // Set the WADO-RS URL directly on the attachment so vami-plain-fhir
        // stores it as the pointer's contentUrl. Using the bundle-internal
        // urn:uuid: ref left contentUrl unresolved (stored as "urn:uuid:…"),
        // causing the DocumentReference FHIR query to return total=0.
        attachment.setUrl(p.contentUrl()); // WADO-RS study URL (direct, not bundle-internal ref)
        attachment.setTitle(p.resourceType() + " / " + p.docTypeLoinc());
        content.setAttachment(attachment);
        docRef.addContent(content);

        // ── List (SubmissionSet) ───────────────────────────────────────────────
        ListResource submissionSet = new ListResource();
        submissionSet.setStatus(ListResource.ListStatus.CURRENT);
        submissionSet.setMode(ListResource.ListMode.WORKING);
        submissionSet.getCode()
                .addCoding()
                .setSystem(MHD_SUBMISSIONSET_SYSTEM)
                .setCode("submissionset");
        submissionSet.setSubject(new Reference(patientUuid));
        submissionSet.setDate(now);
        submissionSet.addEntry().setItem(new Reference(docRefUuid));
        // ihe-sourceId is mandatory on vami-plain-fhir (see ProvideBundleProvider
        // #requireSourceId) — identifies this Adapter as the submitting system.
        submissionSet.addExtension(EXT_IHE_SOURCE_ID,
                new Identifier().setValue(homeCommunityId));
        // uniqueId identifier slice — required by ProvideBundleProvider
        // #extractSubmissionSetId. StudyInstanceUID makes it deterministic.
        // Truncated to 64 chars to fit vami-plain-fhir's submission_set_id
        // varchar(64) column: use last 42 chars of the StudyInstanceUID so the
        // most specific suffix is preserved and the total stays ≤ 64.
        // With no key namespace configured this is exactly the original id (42-char tail).
        String ssHead = "img-ss-" + ns;
        int maxTail = Math.min(42, 64 - ssHead.length());
        String studyIdSuffix = p.id().length() > maxTail
                ? p.id().substring(p.id().length() - maxTail)
                : p.id();
        submissionSet.addIdentifier()
                .setValue(ssHead + studyIdSuffix)
                .getType().addCoding().setCode("uniqueId");

        // ── Assemble transaction Bundle ────────────────────────────────────────
        Bundle bundle = new Bundle();
        bundle.setType(Bundle.BundleType.TRANSACTION);
        addEntry(bundle, patientUuid,  patient,       "Patient");
        addEntry(bundle, binaryUuid,   binary,        "Binary");
        addEntry(bundle, docRefUuid,   docRef,        "DocumentReference");
        addEntry(bundle, listUuid,     submissionSet, "List");
        return bundle;
    }

    private static void addEntry(Bundle bundle, String fullUrl, Resource resource, String urlType) {
        BundleEntryComponent entry = bundle.addEntry();
        entry.setFullUrl(fullUrl);
        entry.setResource(resource);
        BundleEntryRequestComponent req = new BundleEntryRequestComponent();
        req.setMethod(HTTPVerb.POST);
        req.setUrl(urlType);
        entry.setRequest(req);
    }
}
