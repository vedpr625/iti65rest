package lk.dolu.docsubmit.repositoryclient;

/** Thrown by a {@link DocumentRepositoryClient} when the Repository rejects or cannot be reached. */
public class DocumentRepositorySubmissionException extends Exception {

    /**
     * The Repository's HTTP status code, when this exception came from an
     * HTTP error response (e.g. 400, 409) rather than a connection failure,
     * timeout, or a bug in this Adapter's own Bundle-building code. Null in
     * those other cases. Lets {@link lk.dolu.docsubmit.service.HandoffService}
     * tell a deterministic rejection (retrying identical input won't change
     * a 400/409) from a transient failure worth retrying (connection
     * refused, timeout, a 5xx from the Repository itself).
     */
    private final Integer httpStatus;

    public DocumentRepositorySubmissionException(String message) {
        super(message);
        this.httpStatus = null;
    }

    public DocumentRepositorySubmissionException(String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = null;
    }

    public DocumentRepositorySubmissionException(String message, int httpStatus, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    /**
     * True when retrying this exact request is pointless: the Repository
     * told us definitively that the request itself is bad (4xx), not that
     * it's temporarily unable to handle it. A 409 (masterIdentifier
     * collision with different content, per vami-plain-fhir's PointerFactory
     * dedup) and a 400 (malformed/non-conformant Bundle) will fail
     * identically on every attempt -- retrying only delays marking the
     * submission "failed" and adds noise to the log for no benefit. A 5xx,
     * a timeout, or "could not reach the Repository at all" (httpStatus ==
     * null) are the actual transient-failure cases the retry/backoff exists
     * for.
     */
    public boolean isNonRetryable() {
        return httpStatus != null && httpStatus >= 400 && httpStatus < 500;
    }
}
