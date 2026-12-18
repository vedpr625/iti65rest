package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DocumentReference;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/** The facility code reaches DocumentReference.context.facilityType.coding.code, which the Record Locator's facility= filter matches. */
class FacilityCodeMappingTest {

    private static DocumentSubmissionRequest req(String name, String code) {
        DocumentSubmissionRequest r = new DocumentSubmissionRequest();
        r.setPatientPhn("1234567890"); r.setAuthorName("A"); r.setFacilityName(name); r.setFacilityCode(code);
        r.setEncounterId("E1"); r.setDocumentTypeCode("18842-5"); r.setDocumentTypeDisplay("Discharge summary");
        r.setTitle("t.pdf"); r.setContentType("application/pdf");
        r.setContentBase64(Base64.getEncoder().encodeToString("x".getBytes()));
        return r;
    }

    private static DocumentReference docRef(DocumentSubmissionRequest r) {
        Bundle b = new Iti65BundleBuilder("urn:oid:2.25.1").build(r);
        return (DocumentReference) b.getEntry().stream().map(Bundle.BundleEntryComponent::getResource)
                .filter(x -> x instanceof DocumentReference).findFirst().orElseThrow();
    }

    @Test void codeAndNameBothMapped() {
        var c = docRef(req("Demo General Hospital", "HIN-0001")).getContext().getFacilityType().getCodingFirstRep();
        assertEquals("HIN-0001", c.getCode());
        assertEquals("Demo General Hospital", c.getDisplay());
    }

    @Test void withoutCode_behavesAsBefore() {
        var c = docRef(req("Demo General Hospital", null)).getContext().getFacilityType().getCodingFirstRep();
        assertFalse(c.hasCode());
        assertEquals("Demo General Hospital", c.getDisplay());
    }

    @Test void blankCodeIsIgnored() {
        assertFalse(docRef(req("Demo", "  ")).getContext().getFacilityType().getCodingFirstRep().hasCode());
    }
}
