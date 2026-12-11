package handoff.lock;

import java.time.Duration;
import java.time.Instant;

/** How alive the current host looks, from its last heartbeat (DESIGN.md §4.5). */
public enum Staleness {
    ONLINE, NOT_RESPONDING, OFFLINE;

    public record Thresholds(Duration onlineMax, Duration offlineAfter) {
        public static Thresholds defaults() { return new Thresholds(Duration.ofMinutes(3), Duration.ofMinutes(15)); }
    }

    /** Age of the heartbeat by the local clock; negative ages (clock skew) count as zero. */
    public static Duration age(Instant heartbeat, Instant now) {
        if (heartbeat == null) return Duration.ofDays(365);
        Duration d = Duration.between(heartbeat, now);
        return d.isNegative() ? Duration.ZERO : d;
    }

    public static Staleness of(Duration age, Thresholds t) {
        if (age.compareTo(t.onlineMax()) < 0) return ONLINE;
        if (age.compareTo(t.offlineAfter()) < 0) return NOT_RESPONDING;
        return OFFLINE;
    }
}
