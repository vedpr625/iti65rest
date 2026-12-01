package lk.dolu.docsubmit.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lk.dolu.docsubmit.config.ServiceClock;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stand-in for "what the logged-in HHIMS/EMR session already knows" — the
 * five fields the submission form shows as auto-filled, read-only context
 * (PHN Number, Provider ID, Date/time, Facility ID, Encounter ID), plus the
 * LOINC document-type picklist.
 * <p>
 * In a real HHIMS integration these values come from the EMR's own session/
 * encounter context, not from a server call like this — this endpoint exists
 * purely so the standalone submission-form frontend has something realistic
 * to render without a real HHIMS session behind it. Swap it for the real
 * session source when embedding the form inside HHIMS.
 */
@RestController
@RequestMapping("/emr-context")
@CrossOrigin
@Tag(name = "EMR context (demo)", description = "Mocked EMR session context for the standalone submission form")
public class EmrContextController {

    @Operation(summary = "The EMR-context fields the submission form pre-fills (read-only to the user)")
    @GetMapping
    public Map<String, Object> context() {
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("patientPhn", "123456");
        ctx.put("authorName", "SLMC-12345");
        ctx.put("dateTime", OffsetDateTime.now(ServiceClock.ZONE)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")));
        ctx.put("facilityName", "Colombo South Teaching Hospital");
        ctx.put("encounterId", "ENC-2026-00482");
        return ctx;
    }

    @Operation(summary = "LOINC document-type options for the document-type select")
    @GetMapping("/document-types")
    public List<Map<String, String>> documentTypes() {
        return List.of(
                Map.of("code", "18842-5", "display", "Discharge summary"),
                Map.of("code", "34117-2", "display", "History and physical note"),
                Map.of("code", "11506-3", "display", "Progress note"),
                Map.of("code", "57833-6", "display", "Referral note"),
                Map.of("code", "11502-2", "display", "Laboratory report"),
                Map.of("code", "18748-4", "display", "Diagnostic imaging report"),
                Map.of("code", "34133-9", "display", "Summary of episode note"),
                Map.of("code", "28570-0", "display", "Procedure note")
        );
    }
}
