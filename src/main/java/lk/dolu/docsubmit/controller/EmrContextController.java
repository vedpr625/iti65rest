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
                Map.of("code", "34105-7", "display", "Hospital discharge summary"),
                Map.of("code", "34117-2", "display", "History and physical note"),
                Map.of("code", "11506-3", "display", "Progress note"),
                Map.of("code", "34108-1", "display", "Outpatient note"),
                Map.of("code", "34111-5", "display", "Emergency department note"),
                Map.of("code", "11488-4", "display", "Consultation note"),
                Map.of("code", "34746-8", "display", "Nurse note"),
                Map.of("code", "57133-1", "display", "Referral note"),
                Map.of("code", "18761-7", "display", "Transfer summary note"),
                Map.of("code", "11502-2", "display", "Laboratory report"),
                Map.of("code", "11526-1", "display", "Pathology study"),
                Map.of("code", "18748-4", "display", "Diagnostic imaging study"),
                Map.of("code", "18782-3", "display", "Radiology study observation (narrative)"),
                Map.of("code", "57833-6", "display", "Prescription for medication"),
                Map.of("code", "56445-0", "display", "Medication summary"),
                Map.of("code", "11369-6", "display", "History of immunization"),
                Map.of("code", "48765-2", "display", "Allergies and adverse reactions"),
                Map.of("code", "11450-4", "display", "Problem list"),
                Map.of("code", "60591-5", "display", "Patient summary"),
                Map.of("code", "11504-8", "display", "Surgical operation note"),
                Map.of("code", "28570-0", "display", "Procedure note"),
                Map.of("code", "59284-0", "display", "Consent document"),
                Map.of("code", "34133-9", "display", "Summary of episode note"),
                Map.of("code", "34109-9", "display", "Note (other)")
        );
    }
}
