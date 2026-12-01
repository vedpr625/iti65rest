package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Base64BinaryType;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.BundleEntryRequestComponent;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ListResource;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Date;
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
 */
@Component
public class Iti65BundleBuilder {

    private static final String PHN_SYSTEM = "http://fhir.health.gov.lk/ips/identifier/phn";
    private static final String MHD_SUBMISSIONSET_SYSTEM = "https://profiles.ihe.net/ITI/MHD/CodeSystem/MHDlistTypes";

    public Bundle build(DocumentSubmissionRequest req) {

        String patientUuid = "urn:uuid:" + UUID.randomUUID();
        String binaryUuid = "urn:uuid:" + UUID.randomUUID();
        String docRefUuid = "urn:uuid:" + UUID.randomUUID();
        String listUuid = "urn:uuid:" + UUID.randomUUID();

        Date now = Date.from(Instant.now());

        // --- Patient --------------------------------------------------
        Patient patient = new Patient();
        patient.addIdentifier()
                .setSystem(PHN_SYSTEM)
                .setValue(req.getPatientPhn());

        // --- Binary (the file content) ---------------------------------
        Binary binary = new Binary();
        binary.setContentType(req.getContentType());
        binary.setDataElement(new Base64BinaryType(req.getContentBase64()));

        // --- DocumentReference ------------------------------------------
        DocumentReference docRef = new DocumentReference();
        docRef.setStatus(Enumerations.DocumentReferenceStatus.CURRENT);
        if (req.getDocumentTypeCode() != null && !req.getDocumentTypeCode().isBlank()) {
            docRef.getType()
                    .addCoding()
                    .setSystem("http://loinc.org")
                    .setCode(req.getDocumentTypeCode())
                    .setDisplay(req.getDocumentTypeDisplay());
        }
        docRef.setSubject(new Reference(patientUuid));
        docRef.setDate(now);
        docRef.addAuthor().setDisplay(req.getAuthorName());
        docRef.setCustodian(new Reference().setDisplay(req.getFacilityName()));

        DocumentReference.DocumentReferenceContentComponent content =
                new DocumentReference.DocumentReferenceContentComponent();
        Attachment attachment = new Attachment();
        attachment.setContentType(req.getContentType());
        attachment.setUrl(binaryUuid);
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

        // --- Assemble transaction Bundle ----------------------------------
        Bundle bundle = new Bundle();
        bundle.setType(Bundle.BundleType.TRANSACTION);

        addEntry(bundle, patientUuid, patient, "Patient");
        addEntry(bundle, binaryUuid, binary, "Binary");
        addEntry(bundle, docRefUuid, docRef, "DocumentReference");
        addEntry(bundle, listUuid, submissionSet, "List");

        return bundle;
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
