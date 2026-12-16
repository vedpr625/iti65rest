package lk.dolu.docsubmit.entity;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.*;

class DocumentSubmissionTest {
    @Test void constructorSetsTheSubmissionAndLeavesHandoffUnset() {
        OffsetDateTime now = OffsetDateTime.now();
        DocumentSubmission s = new DocumentSubmission("id-1", "123", "Dr A", "Hosp", "E1", "18842-5", "Discharge summary",
                "t.pdf", "application/pdf", 42L, "success", "ok", now);
        assertEquals("id-1", s.getDocumentId()); assertEquals("123", s.getPatientPhn()); assertEquals("Dr A", s.getAuthorName());
        assertEquals("Hosp", s.getFacilityName()); assertEquals("E1", s.getEncounterId()); assertEquals("18842-5", s.getDocumentTypeCode());
        assertEquals("Discharge summary", s.getDocumentTypeDisplay()); assertEquals("t.pdf", s.getTitle());
        assertEquals("application/pdf", s.getContentType()); assertEquals(42L, s.getContentLength());
        assertEquals("success", s.getStatus()); assertEquals("ok", s.getMessage()); assertEquals(now, s.getReceivedAt());
        assertNull(s.getHandoffStatus()); assertNull(s.getHandoffMessage()); assertEquals(0, s.getHandoffAttempts()); assertNull(s.getLastHandoffAt());
    }

    @Test void handoffStateCanBeRecorded() {
        DocumentSubmission s = new DocumentSubmission();
        OffsetDateTime t = OffsetDateTime.now();
        s.setHandoffStatus("failed"); s.setHandoffMessage("Repository returned 401"); s.setHandoffAttempts(3); s.setLastHandoffAt(t);
        assertEquals("failed", s.getHandoffStatus()); assertEquals("Repository returned 401", s.getHandoffMessage());
        assertEquals(3, s.getHandoffAttempts()); assertEquals(t, s.getLastHandoffAt());
    }

    @Test void everyFieldHasAWorkingSetter() {
        DocumentSubmission s = new DocumentSubmission();
        OffsetDateTime t = OffsetDateTime.now();
        s.setDocumentId("d"); s.setPatientPhn("p"); s.setAuthorName("a"); s.setFacilityName("f"); s.setEncounterId("e");
        s.setDocumentTypeCode("c"); s.setDocumentTypeDisplay("dd"); s.setTitle("t"); s.setContentType("ct"); s.setContentLength(7);
        s.setStatus("error"); s.setMessage("m"); s.setReceivedAt(t);
        assertEquals("d", s.getDocumentId()); assertEquals("p", s.getPatientPhn()); assertEquals("a", s.getAuthorName());
        assertEquals("f", s.getFacilityName()); assertEquals("e", s.getEncounterId()); assertEquals("c", s.getDocumentTypeCode());
        assertEquals("dd", s.getDocumentTypeDisplay()); assertEquals("t", s.getTitle()); assertEquals("ct", s.getContentType());
        assertEquals(7, s.getContentLength()); assertEquals("error", s.getStatus()); assertEquals("m", s.getMessage()); assertEquals(t, s.getReceivedAt());
    }
}
