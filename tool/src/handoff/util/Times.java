package handoff.util;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

/** UTC timestamp formatting/parsing and human-friendly durations. */
public final class Times {
    private Times() {}

    private static final DateTimeFormatter LOCAL_HM =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter LOCAL_DAY_HM =
            DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault());

    public static String iso(Instant t) { return t == null ? "" : t.truncatedTo(ChronoUnit.SECONDS).toString(); }

    public static Instant parse(String s) {
        if (s == null || s.isBlank()) return null;
        try { return Instant.parse(s.strip()); } catch (DateTimeParseException e) { return null; }
    }

    /** "14:05" in the local time zone. */
    public static String localHm(Instant t) { return t == null ? "?" : LOCAL_HM.format(t); }

    public static String localDayHm(Instant t) { return t == null ? "?" : LOCAL_DAY_HM.format(t); }

    /** "3 min", "2 h 5 min", "1 day 4 h". */
    public static String human(Duration d) {
        if (d == null) return "?";
        long s = Math.max(0, d.getSeconds());
        if (s < 60) return s + " s";
        long m = s / 60;
        if (m < 60) return m + " min";
        long h = m / 60;
        if (h < 48) return h + " h" + (m % 60 == 0 ? "" : " " + (m % 60) + " min");
        return (h / 24) + " days";
    }

    /** Git's internal date format: "<epoch seconds> +0000". */
    public static String gitDate(Instant t) { return t.getEpochSecond() + " +0000"; }
}
