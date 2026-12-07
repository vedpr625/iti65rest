package lk.dolu.docsubmit.imaging;

/**
 * Internal record carrying the fields needed for a {@code POST /pointer-events}
 * call to the National Record Locator.
 *
 * <p>Field names and semantics mirror {@code PointerEventRequest} in
 * record-locator-b6 exactly, so the JSON produced by
 * {@link RecordLocatorClient} maps without a translation layer.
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
        String facilityName
) {}
