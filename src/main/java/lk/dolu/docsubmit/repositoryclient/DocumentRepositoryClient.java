package lk.dolu.docsubmit.repositoryclient;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;

/**
 * The seam between this Adapter and the hospital's Central Document
 * Repository. Implementations do the real ITI-65/FHIR transformation and
 * submission; swapping the real implementation in later is a one-class
 * change — nothing that calls this interface needs to change.
 */
public interface DocumentRepositoryClient {

    /**
     * Submit one accepted document to the Central Document Repository.
     *
     * @param documentId the id this Adapter assigned when it accepted the submission from HHIMS
     * @param request    the original submission (contentBase64 included — this is the only
     *                   place the file content is still in memory; it is never persisted)
     * @throws DocumentRepositorySubmissionException if the Repository rejects or cannot be reached
     */
    void submit(String documentId, DocumentSubmissionRequest request) throws DocumentRepositorySubmissionException;
}
