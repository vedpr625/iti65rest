package lk.dolu.docsubmit.config;

import java.time.ZoneId;

/**
 * Single source of truth for "what time zone does this service run in,"
 * used everywhere a timestamp is generated. Previously each call site
 * (HandoffService, DocumentSubmissionController, EmrContextController)
 * hardcoded its own {@code ZoneOffset.ofHoursMinutes(5, 30)} literal --
 * correct for Sri Lanka today (no DST, a fixed +05:30 offset), but
 * duplicated three times with no shared name, and a numeric offset reads
 * as an arbitrary magic number rather than "this is Sri Lanka time."
 * {@code Asia/Colombo} is self-documenting and resolves to the same fixed
 * +05:30 offset.
 */
public final class ServiceClock {

    public static final ZoneId ZONE = ZoneId.of("Asia/Colombo");

    private ServiceClock() {
    }
}
