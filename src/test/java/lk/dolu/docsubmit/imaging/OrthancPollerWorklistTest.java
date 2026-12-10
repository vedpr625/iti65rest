package lk.dolu.docsubmit.imaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The worklist (HL7 order) supplies the referring doctor and ordering facility; failures must never block a pointer. */
class OrthancPollerWorklistTest {

    private final OrthancPoller poller = new OrthancPoller(new ObjectMapper(), null, null);

    @Test
    void readsDoctorAndFacilityFromDicomJson() {
        String json = "[{\"00080050\":{\"vr\":\"SH\",\"Value\":[\"CT26112500001\"]},"
                + "\"00080090\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"Andrew Silva\"}]},"
                + "\"00100021\":{\"vr\":\"LO\",\"Value\":[\"Base Hospital Homagama 1\"]},"
                + "\"00321032\":{\"vr\":\"PN\"}}]";
        OrthancPoller.Order o = poller.parseOrder(json);
        assertEquals("Andrew Silva", o.physician());
        assertEquals("Base Hospital Homagama 1", o.facility());
    }

    @Test
    void caretNameIsWrittenWithSpace() {
        OrthancPoller.Order o = poller.parseOrder(
                "[{\"00080090\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"Silva^Andrew\"}]}}]");
        assertEquals("Silva Andrew", o.physician());
        assertNull(o.facility());
    }

    @Test
    void emptyNoMatchOrBrokenAnswerMeansNoOrderData() {
        assertEquals(OrthancPoller.Order.NONE, poller.parseOrder(null));
        assertEquals(OrthancPoller.Order.NONE, poller.parseOrder(""));
        assertEquals(OrthancPoller.Order.NONE, poller.parseOrder("[]"));
        assertEquals(OrthancPoller.Order.NONE, poller.parseOrder("not json"));
    }

    @Test
    void noLookupWhenNotConfigured() {
        assertEquals(OrthancPoller.Order.NONE, poller.lookupOrder("CT26112500001"));
    }
}
