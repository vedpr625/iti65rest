package lk.dolu.docsubmit.repositoryclient;

/** Thrown by a {@link DocumentRepositoryClient} when the Repository rejects or cannot be reached. */
public class DocumentRepositorySubmissionException extends Exception {
    public DocumentRepositorySubmissionException(String message) {
        super(message);
    }

    public DocumentRepositorySubmissionException(String message, Throwable cause) {
        super(message, cause);
    }
}
