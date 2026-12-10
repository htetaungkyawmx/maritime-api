package com.mdt.maritime.common;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Times as people read them in explanations and exports: "2026-08-22 00:00 to 04:30 UTC". */
public final class Times {

    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC);

    private Times() {
    }

    /** "2026-08-22 00:00 UTC" */
    public static String utc(Instant t) {
        return DAY_TIME.format(t) + " UTC";
    }

    /** "2026-08-22 00:00 to 04:30 UTC", with the second date only when it is another day */
    public static String span(Instant from, Instant to) {
        boolean sameDay = from.atOffset(ZoneOffset.UTC).toLocalDate().equals(to.atOffset(ZoneOffset.UTC).toLocalDate());
        return DAY_TIME.format(from) + " to " + (sameDay ? TIME : DAY_TIME).format(to) + " UTC";
    }
}
