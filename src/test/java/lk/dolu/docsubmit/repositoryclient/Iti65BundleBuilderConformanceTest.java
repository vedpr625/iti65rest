package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.ListResource;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the built Bundle against the real Central Document Repository's
 * (vami-plain-fhir) actual, code-level ITI-65 intake requirements — not a
 * generic MHD reading of the spec, but what that specific server's
 * ProvideBundleProvider and PointerFhirMapper will actually reject with a
 * 400, verified by reading those classes directly:
 * <ul>
 *   <li>{@code Bundle.type} must be {@code transaction}</li>
 *   <li>every {@code Bundle.entry.fullUrl} must be a syntactically valid
 *       {@code urn:uuid:<RFC4122 UUID>} (ProvideBundleProvider#validateFullUrls)</li>
 *   <li>DocumentReference must carry the {@code consent-accessible}
 *       extension, or the whole Bundle is rejected before anything is
 *       stored (PointerFhirMapper#extractConsent)</li>
 *   <li>the SubmissionSet (List) must carry a {@code uniqueId} identifier
 *       slice (ProvideBundleProvider#extractSubmissionSetId) and an
 *       {@code ihe-sourceId} extension with a non-blank value
 *       (ProvideBundleProvider#requireSourceId)</li>
 *   <li>the DocumentReference's {@code content.attachment.url} must match
 *       the Binary entry's {@code fullUrl} exactly, so
 *       {@code storeDocumentsSlice}/{@code resolveBinaryReference} can
 *       resolve it</li>
 * </ul>
 * This project does not depend on vami-plain-fhir's code directly (it's a
 * separate deployable service), so this test re-checks the same conditions
 * those classes enforce rather than calling them — see this project's README
 * for how this was independently cross-checked against the real
 * PointerFhirMapper class during development.
 */
class Iti65BundleBuilderConformanceTest {

    private static final Pattern URN_UUID_VALUE = Pattern.compile(
            "(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final String CONSENT_ACCESSIBLE_EXT =
            "https://dhp.gov.lk/fhir/StructureDefinition/consent-accessible";
    private static final String SOURCE_ID_EXT =
            "https://profiles.ihe.net/ITI/MHD/StructureDefinition/ihe-sourceId";

    private final Iti65BundleBuilder builder =
            new Iti65BundleBuilder("urn:oid:2.25.100000000000000000000000000000000000001");

    @Test
    void withoutAuthorId_authorIsDisplayOnlyAsBefore() {
        assertFalse(documentReference(builder.build(sampleRequest())).getAuthorFirstRep().hasIdentifier());
    }

    @Test
    void authorId_isSentAsAuthorIdentifier_andDoesNotChangeTheMasterIdentifier() {
        DocumentSubmissionRequest plain = sampleRequest();
        DocumentSubmissionRequest coded = sampleRequest();
        coded.setAuthorId("SLMC-12345");
        Bundle b = builder.build(coded);
        var a = documentReference(b).getAuthorFirstRep();
        assertEquals("http://fhir.health.gov.lk/identifier/provider-license-number", a.getIdentifier().getSystem());
        assertEquals("SLMC-12345", a.getIdentifier().getValue());
        assertEquals(4, b.getEntry().size());
        assertEquals(documentReference(builder.build(plain)).getMasterIdentifier().getValue(),
                documentReference(b).getMasterIdentifier().getValue());
    }

    private DocumentSubmissionRequest sampleRequest() {
        DocumentSubmissionRequest req = new DocumentSubmissionRequest();
        req.setPatientPhn("1234567890");
        req.setAuthorName("SLMC-12345");
        req.setFacilityName("Colombo South Teaching Hospital");
        req.setEncounterId("ENC-2026-00482");
        req.setDocumentTypeCode("18842-5");
        req.setDocumentTypeDisplay("Discharge summary");
        req.setTitle("discharge_summary.pdf");
        req.setContentType("application/pdf");
        req.setContentBase64(Base64.getEncoder().encodeToString("hello world".getBytes()));
        return req;
    }

    @Test
    void withoutStudyLinks_documentReferenceHasNoRelated() {
        DocumentReference dr = documentReference(builder.build(sampleRequest()));
        assertTrue(dr.getContext().getRelated().isEmpty());
    }

    @Test
    void studyLinksBecomeContextRelatedIdentifiers() {
        DocumentSubmissionRequest req = sampleRequest();
        req.setAccessionNumbers(java.util.List.of("CR2612090001", "CR2612090002"));
        req.setStudyInstanceUids(java.util.List.of("1.2.826.0.1.3680043.2.1125.1.1234"));
        DocumentReference dr = documentReference(builder.build(req));
        var related = dr.getContext().getRelated();
        assertEquals(3, related.size());
        assertEquals("urn:ihe:iti:xds:2013:accession", related.get(0).getIdentifier().getSystem());
        assertEquals("CR2612090001", related.get(0).getIdentifier().getValue());
        assertEquals("CR2612090002", related.get(1).getIdentifier().getValue());
        assertEquals("urn:ihe:iti:xds:2016:studyInstanceUID", related.get(2).getIdentifier().getSystem());
        assertEquals("1.2.826.0.1.3680043.2.1125.1.1234", related.get(2).getIdentifier().getValue());
        for (var r : related) assertTrue(!r.hasReference(), "links are identifier-only, nothing in the Bundle is referenced");
    }

    @Test
    void studyLinksDoNotChangeTheDocumentIdentity() {
        DocumentSubmissionRequest plain = sampleRequest();
        DocumentSubmissionRequest linked = sampleRequest();
        linked.setStudyInstanceUids(java.util.List.of("1.2.3.4"));
        assertEquals(documentReference(builder.build(plain)).getMasterIdentifier().getValue(),
                documentReference(builder.build(linked)).getMasterIdentifier().getValue());
    }

    @Test
    void bundleIsATransaction() {
        assertEquals(Bundle.BundleType.TRANSACTION, builder.build(sampleRequest()).getType());
    }

    @Test
    void everyEntryFullUrlIsAValidUrnUuid() {
        Bundle bundle = builder.build(sampleRequest());
        for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            String fullUrl = entry.getFullUrl();
            assertTrue(fullUrl != null && fullUrl.startsWith("urn:uuid:"),
                    "entry fullUrl must be urn:uuid:..., was: " + fullUrl);
            String uuidPart = fullUrl.substring("urn:uuid:".length());
            assertTrue(URN_UUID_VALUE.matcher(uuidPart).matches(),
                    "fullUrl '" + fullUrl + "' is not a syntactically valid RFC 4122 UUID");
        }
    }

    @Test
    void documentReferenceHasConsentAccessibleExtension() {
        DocumentReference dr = documentReference(builder.build(sampleRequest()));
        var ext = dr.getExtensionByUrl(CONSENT_ACCESSIBLE_EXT);
        assertTrue(ext != null && ext.hasValue(),
                "missing consent-accessible extension -- the real Repository rejects the whole "
                        + "Bundle with a 400 for this (PointerFhirMapper#extractConsent)");
    }

    @Test
    void documentReferenceHasExactlyOneContentEntry() {
        DocumentReference dr = documentReference(builder.build(sampleRequest()));
        assertEquals(1, dr.getContent().size());
    }

    @Test
    void submissionSetHasUniqueIdIdentifierSlice() {
        ListResource list = submissionSet(builder.build(sampleRequest()));
        boolean hasUniqueId = list.getIdentifier().stream()
                .anyMatch(id -> id.getType().getCoding().stream()
                        .anyMatch(c -> "uniqueId".equals(c.getCode())));
        assertTrue(hasUniqueId,
                "SubmissionSet List is missing its uniqueId identifier slice -- the real Repository "
                        + "rejects the Bundle for this (ProvideBundleProvider#extractSubmissionSetId)");
    }

    @Test
    void submissionSetHasIheSourceIdExtensionWithValue() {
        ListResource list = submissionSet(builder.build(sampleRequest()));
        var ext = list.getExtensionByUrl(SOURCE_ID_EXT);
        boolean present = ext != null && ext.getValue() instanceof Identifier id
                && id.getValue() != null && !id.getValue().isBlank();
        assertTrue(present,
                "SubmissionSet List is missing the ihe-sourceId extension, or its value is blank -- "
                        + "the real Repository rejects the Bundle for this (ProvideBundleProvider#requireSourceId)");
    }

    @Test
    void documentReferenceAttachmentUrlMatchesBinaryFullUrl() {
        Bundle bundle = builder.build(sampleRequest());
        DocumentReference dr = documentReference(bundle);
        String attachmentUrl = dr.getContentFirstRep().getAttachment().getUrl();
        String binaryFullUrl = bundle.getEntry().stream()
                .filter(e -> e.getResource() instanceof org.hl7.fhir.r4.model.Binary)
                .map(Bundle.BundleEntryComponent::getFullUrl)
                .findFirst().orElseThrow();
        assertEquals(binaryFullUrl, attachmentUrl);
    }

    @Test
    void sameSubmissionProducesSameMasterIdentifier_differentEncounterProducesDifferent() {
        DocumentReference first = documentReference(builder.build(sampleRequest()));

        DocumentSubmissionRequest second = sampleRequest();
        String firstValue = first.getMasterIdentifier().getValue();
        String secondValueSameInput = documentReference(builder.build(second)).getMasterIdentifier().getValue();
        assertEquals(firstValue, secondValueSameInput, "identical submission content must replay, not duplicate");

        DocumentSubmissionRequest differentEncounter = sampleRequest();
        differentEncounter.setEncounterId("ENC-DIFFERENT");
        String differentValue = documentReference(builder.build(differentEncounter)).getMasterIdentifier().getValue();
        assertTrue(!firstValue.equals(differentValue), "a different encounter must not collide with the first");
    }

    @Test
    void sameContentProducesSameBinaryId_sameAsARealRetryWouldSend() {
        // Regression test for a real bug found testing an actual retry
        // end-to-end against a live Repository instance (not by inspection):
        // PointerFactory's REPLAYED check compares the stored pointer's
        // contentUrl (effectively Binary/{blobId}), not raw bytes. The
        // Repository only reuses a client-given id as that blobId when the
        // Binary entry has a real id; otherwise it mints a fresh random UUID
        // on every accepted submission, so contentUrl was different on every
        // retry -- a byte-identical resubmission was rejected with 409
        // ("different content") instead of being recognised as a replay,
        // even though masterIdentifier matched correctly. See
        // Iti65BundleBuilder's class javadoc for the fix.
        DocumentSubmissionRequest first = sampleRequest();
        DocumentSubmissionRequest retry = sampleRequest(); // identical content, fresh request object

        String firstBinaryId = binaryEntry(builder.build(first)).getIdElement().getIdPart();
        String retryBinaryId = binaryEntry(builder.build(retry)).getIdElement().getIdPart();

        assertEquals(firstBinaryId, retryBinaryId,
                "a byte-identical retry must produce the same Binary id, or the Repository's own "
                        + "contentUrl-based REPLAYED check can never succeed");
        assertTrue(!firstBinaryId.startsWith("urn:uuid:"),
                "Binary must have a real id (not a bare urn:uuid Bundle-internal reference), or the "
                        + "Repository won't honor it as the blobId and will mint a random one instead");
        // Regression guard for a real bug hit during live E2E testing: the
        // Repository's content_blob_id column is varchar(64)
        // (V2__add_content_blob_id.sql in vami-plain-fhir) -- a prefixed id
        // (e.g. "adapter-bin-" + 64 hex chars = 76 chars) silently passed
        // every local check here, built fine, and only failed with a 500
        // ("value too long for type character varying(64)") against the
        // real Repository's database.
        assertTrue(firstBinaryId.length() <= 64,
                "Binary id must fit the Repository's content_blob_id varchar(64) column, was "
                        + firstBinaryId.length() + " chars: " + firstBinaryId);
    }

    @Test
    void differentContentProducesDifferentBinaryId() {
        DocumentSubmissionRequest first = sampleRequest();
        DocumentSubmissionRequest differentContent = sampleRequest();
        differentContent.setContentBase64(Base64.getEncoder().encodeToString("different bytes".getBytes()));

        String firstBinaryId = binaryEntry(builder.build(first)).getIdElement().getIdPart();
        String differentBinaryId = binaryEntry(builder.build(differentContent)).getIdElement().getIdPart();

        assertTrue(!firstBinaryId.equals(differentBinaryId));
    }

    @Test
    void serviceDateIsParsedAndSetAsPeriodStart_whenSupplied() {
        DocumentSubmissionRequest req = sampleRequest();
        req.setUploadDateTime("2024-11-15T14:30:00Z");
        DocumentReference dr = documentReference(builder.build(req));
        assertTrue(dr.getContext().getPeriod().hasStart(),
                "context.period.start must be set when uploadDateTime is supplied");
        // FHIR DateTimeType preserves the offset; just verify the date portion is correct
        assertTrue(dr.getContext().getPeriod().getStartElement().getValueAsString()
                .startsWith("2024-11-15"), "period.start should be on the requested date");
    }

    @Test
    void serviceDateDateOnly_isParsedAsMidnightUtc() {
        DocumentSubmissionRequest req = sampleRequest();
        req.setUploadDateTime("2024-11-15");
        DocumentReference dr = documentReference(builder.build(req));
        assertTrue(dr.getContext().getPeriod().hasStart());
        // Date-only is treated as midnight UTC
        assertTrue(dr.getContext().getPeriod().getStartElement().getValueAsString()
                .startsWith("2024-11-15"), "period.start should be on the requested date");
    }

    @Test
    void serviceDateAbsent_periodStartIsNotSet() {
        DocumentSubmissionRequest req = sampleRequest();
        // serviceDate is not set
        DocumentReference dr = documentReference(builder.build(req));
        assertFalse(dr.getContext().getPeriod().hasStart(),
                "context.period.start must not be set when serviceDate is absent");
    }

    @Test
    void parseServiceDate_handlesAllCases() {
        // Full ISO-8601 with offset
        Instant utc = Iti65BundleBuilder.parseServiceDate("2024-11-15T14:30:00Z");
        assertNotNull(utc);
        assertEquals("2024-11-15T14:30:00Z", utc.toString());

        // With timezone offset
        Instant withOffset = Iti65BundleBuilder.parseServiceDate("2024-11-15T20:00:00+05:30");
        assertNotNull(withOffset);
        assertEquals("2024-11-15T14:30:00Z", withOffset.toString());

        // Local date-time (no offset) → treated as UTC
        Instant local = Iti65BundleBuilder.parseServiceDate("2024-11-15T14:30:00");
        assertNotNull(local);
        assertEquals("2024-11-15T14:30:00Z", local.toString());

        // Date only → midnight UTC
        Instant dateOnly = Iti65BundleBuilder.parseServiceDate("2024-11-15");
        assertNotNull(dateOnly);
        assertEquals("2024-11-15T00:00:00Z", dateOnly.toString());

        // Null / blank / bad → null (graceful fallback)
        assertNull(Iti65BundleBuilder.parseServiceDate(null));
        assertNull(Iti65BundleBuilder.parseServiceDate(""));
        assertNull(Iti65BundleBuilder.parseServiceDate("   "));
        assertNull(Iti65BundleBuilder.parseServiceDate("not-a-date"));
    }

    private static Binary binaryEntry(Bundle bundle) {
        return bundle.getEntry().stream()
                .filter(e -> e.getResource() instanceof Binary)
                .map(e -> (Binary) e.getResource())
                .findFirst().orElseThrow();
    }

    private static DocumentReference documentReference(Bundle bundle) {
        return bundle.getEntry().stream()
                .filter(e -> e.getResource() instanceof DocumentReference)
                .map(e -> (DocumentReference) e.getResource())
                .findFirst().orElseThrow();
    }

    private static ListResource submissionSet(Bundle bundle) {
        return bundle.getEntry().stream()
                .filter(e -> e.getResource() instanceof ListResource)
                .map(e -> (ListResource) e.getResource())
                .findFirst().orElseThrow();
    }
}
