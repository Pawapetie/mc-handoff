package handoff.core;

import handoff.lock.LockInfo;
import handoff.lock.Staleness;

import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;

/** The Decide table (DESIGN.md §5.2 step 4). Pure: no I/O except the injected port probe. */
public final class Decider {
    private Decider() {}

    public enum Kind {
        /** Lock is free: become the host. */
        HOST,
        /** Remote says we are hosting: go to recovery, never join ourselves. */
        RECOVER_SELF,
        /** Someone else is hosting and reachable: join them. */
        JOIN,
        /** Someone else is hosting (fresh heartbeat) but their port is not reachable yet. */
        PROBE_FAILED,
        /** Someone else is saving: wait. */
        WAIT_SAVING,
        /** Host looks dead or unresponsive: offer takeover. */
        TAKEOVER,
        /** The world was written by a newer tool. */
        UPDATE_TOOL
    }

    public record Decision(Kind kind, LockInfo lock, Duration age, Staleness staleness) {}

    public static Decision decide(LockInfo lock, String myId, Instant now, Staleness.Thresholds t,
                                  int toolProtocol, String toolVersion, String requiredToolVersion,
                                  BooleanSupplier probeJoinAddress) {
        Duration age = Staleness.age(lock.heartbeat, now);
        Staleness st = Staleness.of(age, t);
        if (lock.protocol > toolProtocol || Version.compare(toolVersion, requiredToolVersion) < 0)
            return new Decision(Kind.UPDATE_TOOL, lock, age, st);
        if (lock.state == LockInfo.State.FREE) return new Decision(Kind.HOST, lock, age, st);
        if (lock.holderId.equals(myId)) return new Decision(Kind.RECOVER_SELF, lock, age, st);
        if (lock.state == LockInfo.State.SAVING) {
            return st == Staleness.OFFLINE
                    ? new Decision(Kind.TAKEOVER, lock, age, st)
                    : new Decision(Kind.WAIT_SAVING, lock, age, st);
        }
        // HOSTING by someone else
        if (st != Staleness.ONLINE) return new Decision(Kind.TAKEOVER, lock, age, st);
        boolean reachable = !lock.joinAddress.isBlank() && probeJoinAddress.getAsBoolean();
        return new Decision(reachable ? Kind.JOIN : Kind.PROBE_FAILED, lock, age, st);
    }
}
