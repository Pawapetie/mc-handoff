package handoff.lock;

import handoff.util.Props;
import handoff.util.Times;

import java.time.Instant;
import java.util.Locale;

/** Parsed contents of lock.properties (see DESIGN.md §4.2). Mutable value object; use {@link #copy()}. */
public final class LockInfo {
    public enum State { FREE, HOSTING, SAVING }

    public int protocol = 1;
    public State state = State.FREE;
    public String holderId = "";
    public String holderName = "";
    public String sessionId = "";
    public long seq = 0;
    public Instant since;
    public Instant heartbeat;
    public String joinAddress = "";
    public String tookOverFrom = "";
    public Instant endedAt;

    public static LockInfo parse(String text) {
        Props p = Props.parse(text);
        LockInfo l = new LockInfo();
        l.protocol = p.getInt("protocol", 1);
        try {
            l.state = State.valueOf(p.get("state", "FREE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            l.state = State.FREE;
        }
        l.holderId = p.get("holder_id", "");
        l.holderName = p.get("holder_name", "");
        l.sessionId = p.get("session_id", "");
        l.seq = p.getLong("seq", 0);
        l.since = Times.parse(p.get("since"));
        l.heartbeat = Times.parse(p.get("heartbeat"));
        l.joinAddress = p.get("join_address", "");
        l.tookOverFrom = p.get("took_over_from", "");
        l.endedAt = Times.parse(p.get("ended_at"));
        return l;
    }

    /** Deterministic text form (always '\n', fixed key order). */
    public String serialize() {
        Props p = new Props();
        p.put("protocol", protocol);
        p.put("state", state.name());
        p.put("holder_id", holderId);
        p.put("holder_name", holderName);
        p.put("session_id", sessionId);
        p.put("seq", seq);
        p.put("since", Times.iso(since));
        p.put("heartbeat", Times.iso(heartbeat));
        p.put("join_address", joinAddress);
        p.put("took_over_from", tookOverFrom);
        p.put("ended_at", Times.iso(endedAt));
        return p.serialize();
    }

    public LockInfo copy() { return parse(serialize()); }

    public boolean heldBy(String machineId) {
        return state != State.FREE && machineId != null && machineId.equals(holderId);
    }

    @Override public String toString() {
        return state + (state == State.FREE ? "" : " by " + holderName + " (" + holderId + ") session " + sessionId)
                + " seq " + seq;
    }
}
