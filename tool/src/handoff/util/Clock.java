package handoff.util;

import java.time.Instant;

/** Time source; replaceable in tests. */
public interface Clock {
    /** Wall-clock time (UTC). */
    Instant now();

    /** Monotonic nanoseconds (for intervals and sleep detection). */
    long monoNanos();

    Clock SYSTEM = new Clock() {
        @Override public Instant now() { return Instant.now(); }
        @Override public long monoNanos() { return System.nanoTime(); }
    };
}
