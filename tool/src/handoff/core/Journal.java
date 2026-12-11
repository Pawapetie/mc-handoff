package handoff.core;

import handoff.util.AtomicFile;
import handoff.util.Props;
import handoff.util.Times;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Local record of an in-progress session, fsynced at every change (DESIGN.md §6).
 * Its existence means "a session is (or was) in progress on this machine".
 */
public final class Journal {
    public enum Phase { ACQUIRING, HOSTING, STOPPING, PUBLISHING }

    public enum Status { NONE, VALID, INVALID }

    public record Loaded(Status status, Journal journal, String problem) {}

    public Phase phase = Phase.ACQUIRING;
    public String sessionId = "";
    /** Parent of every session commit (the FREE tip, or the stale tip when taking over). */
    public String base = "";
    /** What we believe GitHub's main currently is (the lease for the next push). */
    public String lastPushed = "";
    /** Shas pushed but not yet confirmed. */
    public final Set<String> inflight = new LinkedHashSet<>();
    /** The final (FREE) commit once built, so retries re-push the identical sha. */
    public String finalSha = "";
    public long seq = 0;
    public int rconPort = 0;
    public String rconPassword = "";
    public long serverPid = 0;
    public Instant startedAt;
    public String tookOverFrom = "";

    private static final String SENTINEL = "end";

    public static Loaded load(Path file) {
        if (!Files.exists(file)) return new Loaded(Status.NONE, null, null);
        String text;
        try {
            byte[] bytes = Files.readAllBytes(file);
            text = new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return new Loaded(Status.INVALID, null, "unreadable: " + e.getMessage());
        }
        if (text.indexOf('\0') >= 0) return new Loaded(Status.INVALID, null, "contains NUL bytes (power cut?)");
        Props p = Props.parse(text);
        if (!"1".equals(p.get("journal_version")) || !"1".equals(p.get(SENTINEL)))
            return new Loaded(Status.INVALID, null, "truncated or not a journal");
        Journal j = new Journal();
        try {
            j.phase = Phase.valueOf(p.get("phase", "").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return new Loaded(Status.INVALID, null, "bad phase");
        }
        j.sessionId = p.get("session_id", "");
        j.base = p.get("base", "");
        j.lastPushed = p.get("last_pushed", "");
        String inflight = p.get("inflight", "");
        if (!inflight.isBlank()) j.inflight.addAll(Arrays.asList(inflight.split(",")));
        j.finalSha = p.get("final", "");
        j.seq = p.getLong("seq", 0);
        j.rconPort = p.getInt("rcon_port", 0);
        j.rconPassword = p.get("rcon_password", "");
        j.serverPid = p.getLong("server_pid", 0);
        j.startedAt = Times.parse(p.get("started_at"));
        j.tookOverFrom = p.get("took_over_from", "");
        if (j.sessionId.isBlank() || j.base.isBlank())
            return new Loaded(Status.INVALID, j, "missing session id or base");
        return new Loaded(Status.VALID, j, null);
    }

    public String serialize() {
        Props p = new Props();
        p.put("journal_version", 1);
        p.put("phase", phase.name());
        p.put("session_id", sessionId);
        p.put("base", base);
        p.put("last_pushed", lastPushed);
        p.put("inflight", String.join(",", inflight));
        p.put("final", finalSha);
        p.put("seq", seq);
        p.put("rcon_port", rconPort);
        p.put("rcon_password", rconPassword);
        p.put("server_pid", serverPid);
        p.put("started_at", Times.iso(startedAt));
        p.put("took_over_from", tookOverFrom);
        p.put(SENTINEL, 1);
        return p.serialize();
    }

    public void save(Path file) throws IOException { AtomicFile.write(file, serialize()); }

    public static void delete(Path file) throws IOException { Files.deleteIfExists(file); }
}
