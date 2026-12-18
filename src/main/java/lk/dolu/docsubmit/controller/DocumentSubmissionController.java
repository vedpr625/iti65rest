package lk.dolu.docsubmit.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lk.dolu.docsubmit.config.ServiceClock;
import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import lk.dolu.docsubmit.dto.DocumentSubmissionResponse;
import lk.dolu.docsubmit.dto.ErrorResponse;
import lk.dolu.docsubmit.entity.DocumentSubmission;
import lk.dolu.docsubmit.repository.DocumentSubmissionRepository;
import lk.dolu.docsubmit.service.HandoffService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * HHIMS-facing document submission API. This service IS the Adapter: it sits
 * between HHIMS and the hospital's Central Document Repository.
 * <p>
 * POST /document/submit is synchronous from HHIMS's point of view — it
 * validates, persists an audit row, and returns a plain JSON success/error
 * response immediately (not a FHIR Bundle, not a transaction-response).
 * <p>
 * What happens next — building the ITI-65 transaction Bundle and submitting
 * it to the Central Document Repository — happens asynchronously, on a
 * background thread, after the HHIMS response has already been sent (see
 * {@link lk.dolu.docsubmit.service.HandoffService}). HHIMS is never blocked
 * or slowed by a slow or unreachable Repository.
 * <p>
 * GET /document is the admin/audit view: every call to /document/submit
 * (successful or rejected) is persisted, along with the outcome of its
 * handoff to the Repository (handoffStatus: pending/sent/failed), so this
 * list is how you see "all the calls" this service has received and what
 * happened to each one, without needing an external log aggregator for that
 * basic case. The file content itself (contentBase64) is NOT persisted —
 * only its type and size — to keep this table small; this means a crash
 * during the handoff cannot be automatically retried with the same file (see
 * HandoffService's recovery sweep).
 */
@RestController
@RequestMapping("/document")
@Tag(name = "Document submission", description = "HHIMS submits a document synchronously; this Adapter forwards it to the Central Document Repository asynchronously")
public class DocumentSubmissionController {

    private final DocumentSubmissionRepository repository;
    private final HandoffService handoffService;

    /** true: answer HHIMS only after the Repository has taken the document (an error otherwise). false: acknowledge first, hand off in the background. */
    @org.springframework.beans.factory.annotation.Value("${handoff.synchronous:true}")
    private boolean synchronousHandoff;

    /** Facility code (HIN) of the hospital this service runs for; used when a request does not carry facilityCode. */
    @org.springframework.beans.factory.annotation.Value("${adapter.facility-code:}")
    private String defaultFacilityCode;

    public DocumentSubmissionController(DocumentSubmissionRepository repository, HandoffService handoffService) {
        this.repository = repository;
        this.handoffService = handoffService;
    }

    @Operation(
            summary = "Submit a clinical document",
            description = "HHIMS submits a document with its simple fields (PHN Number, Provider ID, Facility ID, " +
                    "Encounter ID, document type, and the file itself). Returns a plain JSON acknowledgement " +
                    "immediately — not a FHIR Bundle. This Adapter then builds the ITI-65 transaction Bundle and " +
                    "submits it to the Central Document Repository asynchronously, on a background thread, so " +
                    "HHIMS is never blocked waiting on the Repository. " +
                    "Every call (accepted or rejected) is recorded, along with the handoff outcome, and visible via GET /document.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Document accepted for submission",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = DocumentSubmissionResponse.class))),
                    @ApiResponse(responseCode = "503", description = "The Document Repository could not be reached; nothing was stored. Submit again.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ErrorResponse.class))),
                    @ApiResponse(responseCode = "422", description = "The Document Repository rejected the submission; nothing was stored.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ErrorResponse.class))),
                    @ApiResponse(responseCode = "400", description = "Missing or invalid field",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ErrorResponse.class)))
            }
    )
    @PostMapping(value = "/submit",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> submit(@Valid @RequestBody DocumentSubmissionRequest request) {

        if (!isValidBase64(request.getContentBase64())) {
            String msg = "contentBase64 is not valid base64";
            persist(null, request, "error", msg);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(msg));
        }

        // Hand off point: a real deployment would also persist/queue this
        // submission somewhere the Adapter polls from. The audit row below
        // (via persist()) records that the call happened; it is not itself
        // the Adapter hand-off queue. Building the ITI-65 transaction Bundle
        // and submitting it to the Document Repository happen on the
        // Adapter's side, not in this service.
        String documentId = UUID.randomUUID().toString();
        persist(documentId, request, "success", "Document accepted for submission");

        if (request.getFacilityCode() == null || request.getFacilityCode().isBlank()) {
            if (defaultFacilityCode != null && !defaultFacilityCode.isBlank()) {
                request.setFacilityCode(defaultFacilityCode);
            }
        }

        if (synchronousHandoff) {
            // The answer to HHIMS is only "success" when the Repository has really taken the document.
            HandoffService.Outcome outcome = handoffService.handOffNow(documentId, request);
            if (!outcome.sent()) {
                String msg = outcome.nonRetryable()
                        ? "The Document Repository rejected the submission and nothing was stored: " + outcome.message()
                        : "The Document Repository could not be reached or is not responding; nothing was stored. "
                                + "Submit the document again.";
                HttpStatus code = outcome.nonRetryable() ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.SERVICE_UNAVAILABLE;
                return ResponseEntity.status(code).body(new ErrorResponse(msg));
            }
            return ResponseEntity.ok(new DocumentSubmissionResponse(
                    "success", documentId, "Document accepted and stored by the Document Repository"));
        }

        // Asynchronous mode: runs on its own thread pool, never blocks or delays this response to HHIMS,
        // and a slow/failing Repository can never turn an accepted submission into a timeout for the caller.
        handoffService.handOffAsync(documentId, request);

        DocumentSubmissionResponse response = new DocumentSubmissionResponse(
                "success", documentId, "Document accepted for submission");

        return ResponseEntity.ok(response);
    }

    @Operation(
            summary = "List recorded submissions (admin/audit view)",
            description = "Every call to POST /document/submit — accepted or rejected — is recorded here, " +
                    "most recent first. Optionally filter by status (success/error) or patientPhn. " +
                    "The file content itself is not stored, only its type and size."
    )
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<DocumentSubmission>> listSubmissions(
            @Parameter(description = "Filter by status: success or error") @RequestParam(required = false) String status,
            @Parameter(description = "Filter by PHN Number") @RequestParam(required = false) String patientPhn) {

        List<DocumentSubmission> result;
        if (status != null && !status.isBlank()) {
            result = repository.findByStatusOrderByReceivedAtDesc(status);
        } else if (patientPhn != null && !patientPhn.isBlank()) {
            result = repository.findByPatientPhnOrderByReceivedAtDesc(patientPhn);
        } else {
            result = repository.findAllByOrderByReceivedAtDesc();
        }
        return ResponseEntity.ok(result);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(fe -> "NotBlank".equals(fe.getCode()) ? fe.getField() + " is required" : fe.getDefaultMessage())
                .orElse("Invalid request");

        // The bound target still carries every field that DID parse/validate
        // correctly -- only the @NotBlank-violated ones are blank/null. Audit
        // this rejection too, so a malformed HHIMS request isn't invisible on
        // the admin page (previously, only business-rule rejections handled
        // inside submit()'s own body were ever persisted).
        Object target = ex.getBindingResult().getTarget();
        if (target instanceof DocumentSubmissionRequest request) {
            persist(null, request, "error", message);
        }

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(message));
    }

    private boolean isValidBase64(String s) {
        if (s == null || s.isBlank()) return false;
        try {
            Base64.getDecoder().decode(s);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void persist(String documentId, DocumentSubmissionRequest req, String status, String message) {
        long contentLength = 0;
        try {
            if (req.getContentBase64() != null) {
                contentLength = Base64.getDecoder().decode(req.getContentBase64()).length;
            }
        } catch (IllegalArgumentException ignored) {
            // invalid base64 case — length stays 0, the row still records the rejection
        }

        DocumentSubmission record = new DocumentSubmission(
                documentId != null ? documentId : UUID.randomUUID().toString(),
                req.getPatientPhn(),
                req.getAuthorName(),
                req.getFacilityName(),
                req.getEncounterId(),
                req.getDocumentTypeCode(),
                req.getDocumentTypeDisplay(),
                req.getTitle(),
                req.getContentType(),
                contentLength,
                status,
                message,
                OffsetDateTime.now(ServiceClock.ZONE)
        );
        // Only an accepted submission gets a Repository handoff attempt.
        if ("success".equals(status)) {
            record.setHandoffStatus("pending");
        }
        repository.save(record);
    }
}
