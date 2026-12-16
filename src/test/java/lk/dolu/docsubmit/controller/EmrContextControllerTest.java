package lk.dolu.docsubmit.controller;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EmrContextControllerTest {
    private final EmrContextController c = new EmrContextController();

    @Test void contextHasTheFieldsTheFormPrefills() {
        Map<String, Object> ctx = c.context();
        assertEquals(List.of("patientPhn", "authorName", "dateTime", "facilityName", "encounterId"), List.copyOf(ctx.keySet()));
        assertTrue(ctx.values().stream().noneMatch(v -> v == null || v.toString().isBlank()));
        assertTrue(ctx.get("dateTime").toString().matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d[+-]\\d\\d:\\d\\d"), ctx.get("dateTime").toString());
    }

    @Test void documentTypesAreLoincCodesWithDisplayNamesAndNoDuplicates() {
        List<Map<String, String>> types = c.documentTypes();
        assertFalse(types.isEmpty());
        assertEquals(types.size(), new HashSet<>(types.stream().map(t -> t.get("code")).toList()).size());
        assertTrue(types.stream().allMatch(t -> t.get("code").matches("\\d+-\\d") && !t.get("display").isBlank()));
        assertTrue(types.stream().anyMatch(t -> t.get("code").equals("18748-4")));
    }
}
