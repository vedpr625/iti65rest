package lk.dolu.docsubmit.imaging;

/**
 * Internal record carrying the fields needed to build an IHE MHD ITI-65
 * ProvideBundle for a DICOM imaging study detected by {@link OrthancPoller}.
 *
 * <p>Used by {@link VamiFhirClient} to construct the FHIR Bundle (Patient,
 * Binary with WADO-RS URL reference, DocumentReference, and SubmissionSet List)
 * that is POSTed to vami-plain-fhir.
 */
public record PointerEventPayload(
        /** DICOM StudyInstanceUID — the stable document id on the RL. */
        String id,
        /** Patient Health Number (10 digits) from DICOM PatientID. */
        String phn,
        /** Patient display name (DICOM PatientName, ^ replaced with space). Null if absent. */
        String patientName,
        /** Always "ImagingStudy" for Orthanc-sourced pointers. */
        String resourceType,
        /** LOINC code derived from DICOM ModalitiesInStudy. */
        String docTypeLoinc,
        /** MIME type for DICOM studies: "application/dicom+json". */
        String contentType,
        /** WADO-RS URL: {orthanc.wado-rs-base}/studies/{StudyInstanceUID}. */
        String contentUrl,
        /** Health Institution Number of this hospital (from config). */
        String facilityHin,
        /** Human-readable facility name (from config). Null if not set. */
        String facilityName,
        /**
         * When the study was performed, parsed from DICOM StudyDate (YYYYMMDD) +
         * StudyTime (HHMMSS.ffffff), both in UTC as Orthanc stores them.
         * Null if Orthanc did not supply StudyDate (some legacy scanners omit it).
         * Stored as DocumentReference.context.period.start.
         */
        java.time.Instant studyDateTime,
        /** Referring doctor from the dcm4chee worklist (HL7 order). Null if not found. */
        String referringPhysician,
        /** Ordering facility from the worklist (issuer of the patient ID). Null if not found. */
        String orderingFacility
) {
    /** Without worklist data (referral flow, tests). */
    public PointerEventPayload(String id, String phn, String patientName, String resourceType, String docTypeLoinc,
                               String contentType, String contentUrl, String facilityHin, String facilityName,
                               java.time.Instant studyDateTime) {
        this(id, phn, patientName, resourceType, docTypeLoinc, contentType, contentUrl, facilityHin, facilityName,
                studyDateTime, null, null);
    }
}
