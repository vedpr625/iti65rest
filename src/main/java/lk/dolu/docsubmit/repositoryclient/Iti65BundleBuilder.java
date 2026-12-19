package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Base64BinaryType;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.BooleanType;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Builds an IHE ITI-65 "Provide Document Bundle" FHIR transaction Bundle
 * (Patient + Binary + DocumentReference + List/SubmissionSet) from the plain
 * submission HHIMS sent. This is the Adapter's real transformation work:
 * HHIMS never sees or sends FHIR — this only runs on the async handoff path,
 * just before the Bundle is sent to the Central Document Repository.
 * <p>
 * Patient PHN is carried in Patient.identifier (NOT Patient.id), per the
 * Sri Lanka Client Registry LKPatient profile:
 * system = http://fhir.health.gov.lk/ips/identifier/phn
 * <p>
 * Only the plain-Binary content shape is built here (no FHIR Document /
 * Composition option) -- simpler, and sufficient for what the Document
 * Repository is confirmed to accept for ITI-65 in this project. See the
 * original iti65-springboot project's Iti65BundleBuilder if the Composition
 * (FHIR Document Publish Option) shape is ever needed again.
 * <p>
 * <b>Idempotency / duplicate-retry protection</b>: this builder sets
 * {@code DocumentReference.masterIdentifier} -- the MHD/XDS standard
 * "uniqueId", a document's one global business identity -- to a value
 * derived from the submission's own content (patientPhn + encounterId +
 * documentTypeCode + a SHA-256 hash of the file bytes). This is not just
 * decoration: the real Central Document Repository used in this project
 * (vami-plain-fhir, see its PointerFactory#ensure / DEV-16) performs its own
 * idempotent dedup keyed on this exact field -- a resubmission with the
 * same masterIdentifier and byte-identical content is replayed (200, no
 * duplicate row) rather than stored twice, and a masterIdentifier reused
 * with *different* content is rejected with 409 Conflict. So a retried
 * HHIMS submission that reaches this builder twice (e.g. a network retry
 * upstream of this Adapter) produces the same masterIdentifier both times
 * and is naturally deduplicated downstream, with no separate idempotency
 * store needed on this side.
 * <p>
 * Trade-off, accepted deliberately: two genuinely <i>different</i> documents
 * that happen to share the same patientPhn + encounterId + documentTypeCode
 * + identical bytes would collide under this scheme (the second would be
 * treated as a replay of the first, not stored). This was a conscious
 * choice over requiring HHIMS to generate and send its own idempotency key
 * per submission -- revisit if that combination turns out to be plausible
 * in practice (e.g. the same LOINC type recorded twice for one encounter
 * with identical content for a real clinical reason).
 * <p>
 * <b>The Binary also needs a deterministic id, not just the DocumentReference
 * -- found by testing an actual retry end-to-end against a real Repository,
 * not by inspection.</b> PointerFactory's REPLAYED check (above) doesn't
 * compare raw bytes; it compares the stored pointer's {@code contentUrl} --
 * effectively {@code Binary/{blobId}}. The Repository only honors a
 * client-supplied Binary id as that blobId when the Binary entry has a real
 * id (not a bare {@code urn:uuid:} Bundle-internal reference) -- otherwise
 * it mints a fresh random UUID on every single accepted submission (see
 * ProvideBundleProvider#storeDocumentsSlice), which would make contentUrl
 * different on every retry even when the masterIdentifier and the actual
 * bytes are identical, turning every legitimate retry into a false 409
 * conflict instead of a replay. So the Binary's id here is also content-derived
 * (SHA-256 of the raw content bytes alone -- not the same hash as
 * masterIdentifier, which also mixes in patientPhn/encounterId/documentTypeCode),
 * giving the Repository a stable blobId to recognize across retries.
 */
@Component
public class Iti65BundleBuilder {

    private static final String PHN_SYSTEM = "http://fhir.health.gov.lk/ips/identifier/phn";
    private static final String MHD_SUBMISSIONSET_SYSTEM = "https://profiles.ihe.net/ITI/MHD/CodeSystem/MHDlistTypes";

    /**
     * The Central Document Repository (vami-plain-fhir) hard-rejects (400)
     * any ProvideBundle whose DocumentReference lacks this extension --
     * see PointerFhirMapper#extractConsent / #requireConsentPresent, called
     * from ProvideBundleProvider's pre-pass before any Binary is even
     * uploaded. There is no "default" the Repository will apply; it must be
     * sent explicitly. This Adapter has no real consent decision to make on
     * HHIMS's behalf -- HHIMS submits a document meaning "make this
     * accessible" -- so {@code true} is sent unconditionally. Revisit if/when
     * HHIMS starts sending its own accessibility/consent flag per document.
     */
    private static final String EXT_CONSENT_ACCESSIBLE =
            "https://dhp.gov.lk/fhir/StructureDefinition/consent-accessible";

    /**
     * The Repository also hard-rejects (400) any SubmissionSet (List)
     * missing this extension on its own OID -- see
     * ProvideBundleProvider#requireSourceId. It identifies which Document
     * Source *system* made the submission (for audit/troubleshooting), which
     * is this Adapter itself, not HHIMS or any individual user -- so it
     * reuses the same home-community OID as masterIdentifier.system below,
     * the one agreed value this Adapter actually has for "who am I" in MHD
     * terms.
     */
    private static final String EXT_IHE_SOURCE_ID =
            "https://profiles.ihe.net/ITI/MHD/StructureDefinition/ihe-sourceId";

    /**
     * This Adapter's own identity as an MHD/XDS "home community" -- the
     * {@code masterIdentifier.system} OID, and also what identifies this
     * Adapter as the submitting system via ihe-sourceId (see above). A
     * placeholder until this facility/system is actually assigned or
     * registers a real OID (same pattern as {@code repository.fhir.base-url}
     * in FhirDocumentRepositoryClient). Configure via env var
     * ADAPTER_HOME_COMMUNITY_ID once a real one exists.
     */
    private final String homeCommunityId;

    /** Code system the Repository's client-registry check looks the practitioner up in. */
    private static final String PRACTITIONER_SYSTEM = "http://fhir.health.gov.lk/identifier/provider-license-number";

    public Iti65BundleBuilder(
            @Value("${adapter.home-community-id:urn:oid:2.25.100000000000000000000000000000000000001}")
            String homeCommunityId) {
        this.homeCommunityId = homeCommunityId;
    }

    public Bundle build(DocumentSubmissionRequest req) {

        String patientUuid = "urn:uuid:" + UUID.randomUUID();
        String docRefUuid = "urn:uuid:" + UUID.randomUUID();
        String listUuid = "urn:uuid:" + UUID.randomUUID();

        Date now = Date.from(Instant.now());

        // --- Patient --------------------------------------------------
        Patient patient = new Patient();
        patient.addIdentifier()
                .setSystem(PHN_SYSTEM)
                .setValue(req.getPatientPhn());

        // --- Binary (the file content) ---------------------------------
        // Deliberately given a REAL id (not a bare urn:uuid Bundle-internal
        // reference) derived from the content itself. This matters for
        // idempotency, not just naming: ProvideBundleProvider.storeDocumentsSlice
        // only honors a client-supplied id as the SeaweedFS blobId when the
        // Binary "hasRealId" -- otherwise it mints a fresh random UUID on
        // EVERY accepted submission, which means contentUrl can never repeat
        // across two separate submissions, even byte-identical ones. And
        // PointerFactory.ensure()'s own REPLAYED check (see masterIdentifier
        // javadoc above) compares exactly that contentUrl, not raw bytes --
        // so without a deterministic id here, a genuine retry of an
        // already-accepted submission would always be misclassified as a
        // conflicting DIFFERENT document (409), never as the idempotent
        // replay it actually is. Found by testing an actual retry end-to-end
        // against a real Repository instance, not by inspection -- the
        // masterIdentifier value matched correctly both times, but the
        // Repository still rejected the retry as a content mismatch because
        // the Binary's contentUrl (blobId) was different.
        // Bare hex digest, no prefix: the Repository's own schema caps
        // content_blob_id at varchar(64) (V2__add_content_blob_id.sql), and a
        // raw SHA-256 hex digest is exactly 64 characters -- there is no room
        // left for a prefix like "adapter-bin-". Found the hard way: the
        // first version of this fix used a prefixed id and every handoff
        // started failing with a 500 ("value too long for type character
        // varying(64)") instead of the 409-on-retry bug it was meant to fix.
        String binaryBlobId = sha256Hex(nullToEmpty(req.getContentBase64()));
        String binaryFullUrl = "urn:uuid:" + UUID.randomUUID();

        Binary binary = new Binary();
        binary.setId(binaryBlobId);
        binary.setContentType(req.getContentType());
        binary.setDataElement(new Base64BinaryType(req.getContentBase64()));

        // --- DocumentReference ------------------------------------------
        DocumentReference docRef = new DocumentReference();
        docRef.setStatus(Enumerations.DocumentReferenceStatus.CURRENT);

        // masterIdentifier: the dedup key the Repository actually checks
        // (see class javadoc). Same inputs -> same value every time this
        // same logical submission is retried/rebuilt.
        docRef.getMasterIdentifier()
                .setSystem(homeCommunityId)
                .setValue(computeMasterIdentifierValue(req));
        // Mandatory on the Repository's side (see EXT_CONSENT_ACCESSIBLE's
        // javadoc) -- without this the whole Bundle is rejected with a 400,
        // before anything is stored.
        docRef.addExtension(EXT_CONSENT_ACCESSIBLE, new BooleanType(true));
        if (req.getDocumentTypeCode() != null && !req.getDocumentTypeCode().isBlank()) {
            docRef.getType()
                    .addCoding()
                    .setSystem("http://loinc.org")
                    .setCode(req.getDocumentTypeCode())
                    .setDisplay(req.getDocumentTypeDisplay());
        }
        docRef.setSubject(new Reference(patientUuid));
        docRef.setDate(now);
        // context.period.start = when the clinical service occurred (from HHIMS serviceDate field).
        // The BFF's DocRefMapper reads this for the timeline date column, and it is the semantically
        // correct "clinical event date" for ITI-67 date searches.
        // Falls back gracefully: if serviceDate is absent, period is left unset and the BFF uses
        // DocumentReference.date (indexing/submission time) instead.
        Instant serviceInstant = parseServiceDate(req.getUploadDateTime());
        if (serviceInstant != null) {
            docRef.getContext().getPeriod().setStartElement(
                    new DateTimeType(Date.from(serviceInstant)));
        }
        Reference author = docRef.addAuthor().setDisplay(req.getAuthorName());
        // Optional provider licence number: sent as a logical reference (identifier) so the bundle keeps the
        // shape IHE.MHD.Minimal.ProvideBundle allows (no extra Practitioner entry).
        if (req.getAuthorId() != null && !req.getAuthorId().isBlank()) {
            author.getIdentifier().setSystem(PRACTITIONER_SYSTEM).setValue(req.getAuthorId().trim());
        }
        docRef.setCustodian(new Reference().setDisplay(req.getFacilityName()));

        // The viewer-bff groups documents into an encounter card by facility
        // + day (vami does not return context.encounter -- see DocRefMapper's
        // class javadoc on the viewer side), reading that facility from
        // DocumentReference.context.facilityType specifically -- custodian
        // (set above) is a separate field it does not look at for grouping.
        // Without this, every document this Adapter submits falls through to
        // "Other documents / not linked to an encounter" regardless of
        // encounterId. Found by testing an actual submission end-to-end
        // against the real viewer, not by inspection.
        boolean hasName = req.getFacilityName() != null && !req.getFacilityName().isBlank();
        boolean hasCode = req.getFacilityCode() != null && !req.getFacilityCode().isBlank();
        if (hasName || hasCode) {
            // The facility code goes in as the coding's code (what the Record Locator filters on with
            // facility=...), the name as its display.
            var coding = docRef.getContext().getFacilityType().addCoding();
            if (hasCode) coding.setCode(req.getFacilityCode());
            coding.setDisplay(hasName ? req.getFacilityName() : req.getFacilityCode());
        }

        DocumentReference.DocumentReferenceContentComponent content =
                new DocumentReference.DocumentReferenceContentComponent();
        Attachment attachment = new Attachment();
        attachment.setContentType(req.getContentType());
        // Points at the Binary entry's fullUrl (Bundle-internal cross-reference,
        // resolved server-side to Binary/{the real id we set above} -- see
        // ProvideBundleProvider.resolveBinaryReference/storeDocumentsSlice).
        attachment.setUrl(binaryFullUrl);
        if (req.getTitle() != null && !req.getTitle().isBlank()) {
            attachment.setTitle(req.getTitle());
        }
        content.setAttachment(attachment);
        docRef.addContent(content);

        // Encounter ID carried as a context extension-free identifier via
        // DocumentReference.context.encounter would need a full Encounter
        // resource/reference; to keep this Bundle self-contained (and since
        // we don't have a real Encounter resource to reference), it's
        // instead carried as a plain identifier on the DocumentReference.
        if (req.getEncounterId() != null && !req.getEncounterId().isBlank()) {
            docRef.addIdentifier()
                    .setSystem("http://fhir.health.gov.lk/ips/identifier/encounter-id")
                    .setValue(req.getEncounterId());
        }

        // Links to the imaging studies this report is about (optional). HHIMS knows the DICOM accession
        // number and StudyInstanceUID of each procedure but not the Repository's own pointer ids, so the
        // report names them by business identifier. MHD maps XDS referenceIdList to
        // DocumentReference.context.related (IHE ITI TF-3 4.2.3.2.28; id types urn:ihe:iti:xds:2013:accession
        // and urn:ihe:iti:xds:2016:studyInstanceUID). Identifier-only References: nothing here points at a
        // resource inside the Bundle, and the studies need not exist yet. They deliberately do NOT enter the
        // masterIdentifier: the document's identity stays the same whatever links it carries.
        addRelatedIds(docRef, XDS_ACCESSION_ID_TYPE, req.getAccessionNumbers());
        addRelatedIds(docRef, XDS_STUDY_UID_ID_TYPE, req.getStudyInstanceUids());

        // --- List (SubmissionSet) ----------------------------------------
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
        // Mandatory on the Repository's side (see EXT_IHE_SOURCE_ID's
        // javadoc) -- without this the whole Bundle is rejected with a 400,
        // before anything is stored.
        submissionSet.addExtension(EXT_IHE_SOURCE_ID, new Identifier().setValue(homeCommunityId));
        // uniqueId identifier slice -- ProvideBundleProvider.extractSubmissionSetId
        // requires exactly this (Identifier.type coding "uniqueId"), and it's
        // what ITI-66 later groups/searches submissions by.
        submissionSet.addIdentifier()
                .setValue("adapter-submissionset-" + UUID.randomUUID())
                .getType().addCoding().setCode("uniqueId");

        // --- Assemble transaction Bundle ----------------------------------
        Bundle bundle = new Bundle();
        bundle.setType(Bundle.BundleType.TRANSACTION);

        addEntry(bundle, patientUuid, patient, "Patient");
        addEntry(bundle, binaryFullUrl, binary, "Binary");
        addEntry(bundle, docRefUuid, docRef, "DocumentReference");
        addEntry(bundle, listUuid, submissionSet, "List");

        return bundle;
    }

    /**
     * Parses the optional HHIMS {@code serviceDate} field to an {@link Instant}.
     * Accepts:
     * <ul>
     *   <li>ISO-8601 date-time with offset: {@code 2024-11-15T14:30:00Z} or
     *       {@code 2024-11-15T14:30:00+05:30}</li>
     *   <li>ISO-8601 local date-time (no offset): {@code 2024-11-15T14:30:00} — treated as UTC</li>
     *   <li>ISO-8601 date only: {@code 2024-11-15} — treated as midnight UTC</li>
     * </ul>
     * Returns {@code null} when the string is null, blank, or unparseable, so the caller can
     * skip setting {@code context.period.start} and let the BFF fall back to the indexing date.
     */
    static Instant parseServiceDate(String serviceDate) {
        if (serviceDate == null || serviceDate.isBlank()) return null;
        try {
            // Try full ISO-8601 date-time first (with or without offset)
            return java.time.OffsetDateTime.parse(serviceDate).toInstant();
        } catch (DateTimeParseException ignored) { /* fall through */ }
        try {
            // Local date-time with no offset — treat as UTC
            return java.time.LocalDateTime.parse(serviceDate)
                    .toInstant(java.time.ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) { /* fall through */ }
        try {
            // Date only — midnight UTC
            return LocalDate.parse(serviceDate)
                    .atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        } catch (DateTimeParseException ignored) { /* fall through */ }
        return null;
    }

    /**
     * patientPhn + encounterId + documentTypeCode + SHA-256(content),
     * joined and re-hashed into a single opaque, deterministic value. Same
     * submission content -> same value, every time, with no state to keep
     * on this side -- the Repository's own masterIdentifier dedup (see
     * class javadoc) does the actual duplicate detection.
     */
    static final String XDS_ACCESSION_ID_TYPE = "urn:ihe:iti:xds:2013:accession";
    static final String XDS_STUDY_UID_ID_TYPE = "urn:ihe:iti:xds:2016:studyInstanceUID";

    private static void addRelatedIds(DocumentReference docRef, String system, java.util.List<String> values) {
        if (values == null) return;
        for (String v : values) {
            if (v == null || v.isBlank()) continue;
            docRef.getContext().addRelated(new Reference().setIdentifier(new Identifier().setSystem(system).setValue(v)));
        }
    }

    private String computeMasterIdentifierValue(DocumentSubmissionRequest req) {
        String joined = String.join("|",
                nullToEmpty(req.getPatientPhn()),
                nullToEmpty(req.getEncounterId()),
                nullToEmpty(req.getDocumentTypeCode()),
                nullToEmpty(req.getContentBase64()));
        return "adapter-" + sha256Hex(joined);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e); // every JDK has this; defensive only
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private void addEntry(Bundle bundle, String fullUrl, Resource resource, String resourceTypePath) {
        BundleEntryComponent entry = bundle.addEntry();
        entry.setFullUrl(fullUrl);
        entry.setResource(resource);
        BundleEntryRequestComponent request = new BundleEntryRequestComponent();
        request.setMethod(HTTPVerb.POST);
        request.setUrl(resourceTypePath);
        entry.setRequest(request);
    }
}
