package handoff.lock;

import handoff.core.Journal;
import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.util.Clock;
import handoff.util.Times;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The lock protocol (DESIGN.md §4): every write to GitHub is a compare-and-swap push of a FRESH commit,
 * in-flight shas are journaled before pushing, and outcomes are decided only from GitHub's actual state.
 * <p>
 * All methods are synchronized; callers must additionally never run other git commands on the same repo
 * concurrently (the controller serialises everything through this object).
 */
public final class LockProtocol {
    public record Identity(String machineId, String machineName) {}

    private final WorldRepo repo;
    private final Path journalFile;
    private final Identity me;
    private final Clock clock;
    private Duration lockPushTimeout = Duration.ofSeconds(60);
    private Duration publishPushTimeout = Duration.ofMinutes(30);

    private Journal j;          // null = no session on this machine
    private LockInfo current;   // lock content at j.lastPushed while we hold the lock

    public LockProtocol(WorldRepo repo, Path journalFile, Identity me, Clock clock) {
        this.repo = repo;
        this.journalFile = journalFile;
        this.me = me;
        this.clock = clock;
    }

    public synchronized void setTimeouts(Duration lockPush, Duration publishPush) {
        this.lockPushTimeout = lockPush;
        this.publishPushTimeout = publishPush;
    }

    public Identity me() { return me; }

    public WorldRepo repo() { return repo; }

    public Path journalFile() { return journalFile; }

    public synchronized boolean inSession() { return j != null; }

    public synchronized Journal journal() { return j; }

    public synchronized LockInfo currentLock() { return current == null ? null : current.copy(); }

    // ------------------------------------------------------------ session adoption (recovery)

    /** Continue a session described by a valid journal from disk. */
    public synchronized void adopt(Journal journal) {
        this.j = journal;
        this.current = loadLockAt(journal.lastPushed);
    }

    /** The remote says we hold the lock but our journal is gone/invalid: rebuild it from GitHub's state. */
    public synchronized void adoptOrphan(String remoteTip, LockInfo remoteLock) throws IOException {
        Journal nj = new Journal();
        nj.phase = Journal.Phase.HOSTING;
        nj.sessionId = remoteLock.sessionId.isBlank() ? UUID.randomUUID().toString() : remoteLock.sessionId;
        String parent = repo.firstParent(remoteTip);
        nj.base = parent == null ? remoteTip : parent;
        nj.lastPushed = remoteTip;
        nj.seq = remoteLock.seq;
        nj.startedAt = remoteLock.since;
        this.j = nj;
        this.current = remoteLock.copy();
        save();
    }

    // ------------------------------------------------------------ operations

    /**
     * Try to take the lock. {@code tip} is the remote main we just fetched and {@code observed} its lock.
     * For a takeover, the stale holder's tip becomes our parent (and lease).
     */
    public synchronized PushOutcome acquire(String tip, LockInfo observed, boolean takeover, String joinAddress)
            throws GitException, IOException {
        if (j != null) throw new IllegalStateException("already in a session");
        Instant now = clock.now();
        LockInfo l = new LockInfo();
        l.state = LockInfo.State.HOSTING;
        l.holderId = me.machineId();
        l.holderName = me.machineName();
        l.sessionId = UUID.randomUUID().toString();
        l.seq = observed.seq + 1;
        l.since = now;
        l.heartbeat = now;
        l.joinAddress = joinAddress == null ? "" : joinAddress;
        l.tookOverFrom = takeover ? observed.holderName + " (session " + observed.sessionId + ")" : "";

        String msg = (takeover ? "Take over from " + observed.holderName : "Start session") + " — " + me.machineName();
        String commit = repo.commitWithFile(repo.treeOf(tip), WorldRepo.LOCK_FILE, l.serialize(), tip, msg, now);

        Journal nj = new Journal();
        nj.phase = Journal.Phase.ACQUIRING;
        nj.sessionId = l.sessionId;
        nj.base = tip;
        nj.lastPushed = tip;
        nj.seq = l.seq;
        nj.startedAt = now;
        nj.tookOverFrom = l.tookOverFrom;
        this.j = nj;
        this.current = l;

        PushOutcome o = casPush(commit, lockPushTimeout);
        switch (o.kind()) {
            case APPLIED -> { j.phase = Journal.Phase.HOSTING; save(); }
            case NOT_APPLIED, LOST -> clearSession();
            case UNKNOWN -> { /* keep journal: the next run resolves whether we got it */ }
        }
        return o;
    }

    /** Refresh our heartbeat (state HOSTING) or announce SAVING. Lock-only commit; world never staged. */
    public synchronized PushOutcome heartbeat(LockInfo.State state) throws GitException, IOException {
        requireSession();
        PushOutcome pending = resolvePending();
        if (pending != null && (pending.kind() == PushOutcome.Kind.LOST || pending.kind() == PushOutcome.Kind.UNKNOWN))
            return pending;
        // The final (FREE) commit already landed: pushing a heartbeat over it would re-lock a published world.
        if (!j.finalSha.isEmpty() && j.finalSha.equals(j.lastPushed)) return PushOutcome.applied(j.lastPushed);
        Instant now = clock.now();
        LockInfo n = current.copy();
        n.state = state;
        n.seq = Math.max(n.seq, j.seq) + 1;
        n.heartbeat = now;
        String msg = (state == LockInfo.State.SAVING ? "Saving" : "Heartbeat") + " — " + me.machineName();
        String commit = repo.commitWithFile(repo.treeOf(j.lastPushed), WorldRepo.LOCK_FILE, n.serialize(),
                j.base, msg, now);
        j.seq = n.seq;
        PushOutcome o = casPush(commit, lockPushTimeout);
        if (o.applied()) current = loadLockAt(j.lastPushed);
        return o;
    }

    /**
     * Commit the world (git add -A) with the lock set FREE and push it. If a final commit was already built
     * (retry, or recovery after a power cut), the IDENTICAL sha is pushed again.
     * On success local main points at the new commit and the journal is deleted.
     */
    public synchronized PushOutcome publish() throws GitException, IOException {
        requireSession();
        PushOutcome pending = resolvePending();
        if (pending != null && (pending.kind() == PushOutcome.Kind.LOST || pending.kind() == PushOutcome.Kind.UNKNOWN))
            return pending;
        if (!j.finalSha.isEmpty() && j.finalSha.equals(j.lastPushed)) {   // already landed earlier
            String landed = j.finalSha;
            finishPublished();
            return PushOutcome.applied(landed);
        }
        if (j.finalSha.isEmpty()) {
            Instant now = clock.now();
            LockInfo f = current.copy();
            f.state = LockInfo.State.FREE;
            f.seq = Math.max(f.seq, j.seq) + 1;
            f.heartbeat = now;
            f.endedAt = now;
            f.joinAddress = "";
            Files.writeString(repo.dir().resolve(WorldRepo.LOCK_FILE), f.serialize(), StandardCharsets.UTF_8);
            repo.addAll();
            String msg = "Session by " + me.machineName() + ": " + Times.localDayHm(j.startedAt)
                    + " → " + Times.localHm(now);
            String commit = repo.commitIndex(j.base, msg, now);
            j.finalSha = commit;
            j.seq = f.seq;
            j.phase = Journal.Phase.PUBLISHING;
            save();
        }
        String fin = j.finalSha;
        PushOutcome o = casPush(fin, publishPushTimeout);
        if (o.applied() && fin.equals(j.lastPushed)) {
            finishPublished();
            return PushOutcome.applied(fin);
        }
        return o;
    }

    /** Throw away local changes (back to the session base) and release the lock with a fresh FREE commit. */
    public synchronized PushOutcome discardAndRelease() throws GitException, IOException {
        requireSession();
        if (j.finalSha.isEmpty()) repo.resetHardClean(j.base);
        return publish();
    }

    /** Resolve any unconfirmed push against GitHub. Returns null if nothing was pending. */
    public synchronized PushOutcome resolvePending() throws IOException {
        if (j == null || j.inflight.isEmpty()) return null;
        PushOutcome o = resolve("pending from earlier attempt");
        if (o.applied()) current = loadLockAt(j.lastPushed);
        return o;
    }

    public synchronized void recordServer(long pid, int rconPort, String rconPassword) throws IOException {
        requireSession();
        j.serverPid = pid;
        j.rconPort = rconPort;
        j.rconPassword = rconPassword;
        j.phase = Journal.Phase.HOSTING;
        save();
    }

    public synchronized void setPhase(Journal.Phase phase) throws IOException {
        requireSession();
        j.phase = phase;
        save();
    }

    /** Forget the session (after the lock was lost and a backup made, or nothing needs doing). */
    public synchronized void clearSession() throws IOException {
        j = null;
        current = null;
        Journal.delete(journalFile);
    }

    // ------------------------------------------------------------ internals

    private PushOutcome casPush(String sha, Duration timeout) throws IOException {
        j.inflight.add(sha);
        save();
        String lease = j.lastPushed.isEmpty() ? null : j.lastPushed;
        GitResult r = repo.push(sha, lease, timeout);
        if (r.ok()) {
            j.lastPushed = sha;
            j.inflight.clear();
            save();
            return PushOutcome.applied(sha);
        }
        return resolve(r.toString());
    }

    /** DESIGN.md §4.4: decide from ls-remote only. */
    private PushOutcome resolve(String detail) throws IOException {
        String remote;
        try {
            remote = repo.lsRemoteMain();
        } catch (GitException e) {
            return new PushOutcome(PushOutcome.Kind.UNKNOWN, null, detail + "\n" + e.getMessage());
        }
        if (remote != null && j.inflight.contains(remote)) {
            j.lastPushed = remote;
            j.inflight.clear();
            save();
            return PushOutcome.applied(remote);
        }
        if (Objects.equals(remote, j.lastPushed)) {
            j.inflight.clear();
            save();
            return new PushOutcome(PushOutcome.Kind.NOT_APPLIED, remote, detail);
        }
        j.inflight.clear();
        save();
        return new PushOutcome(PushOutcome.Kind.LOST, remote, detail);
    }

    private void finishPublished() throws GitException, IOException {
        repo.updateRef(WorldRepo.MAIN, j.finalSha);
        clearSession();
    }

    private LockInfo loadLockAt(String sha) {
        if (sha == null || sha.isEmpty()) return new LockInfo();
        String text = repo.readFile(sha, WorldRepo.LOCK_FILE);
        return text == null ? new LockInfo() : LockInfo.parse(text);
    }

    private void requireSession() {
        if (j == null) throw new IllegalStateException("no session");
    }

    private void save() throws IOException { j.save(journalFile); }
}
