package lk.dolu.docsubmit.dto;

/** Plain error response — not a FHIR OperationOutcome. */
public class ErrorResponse {
    private final String status;
    private final String message;

    public ErrorResponse(String message) {
        this.status = "error";
        this.message = message;
    }

    public String getStatus() { return status; }
    public String getMessage() { return message; }
}
