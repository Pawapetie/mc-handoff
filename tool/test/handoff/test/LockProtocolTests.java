package handoff.test;

import handoff.core.Journal;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static handoff.test.Assert.check;
import static handoff.test.Assert.eq;
import static handoff.test.Assert.ne;

/** The CAS lock against a local bare repo standing in for GitHub, with two simulated computers. */
public final class LockProtocolTests {

    private record Setup(Fixture fx, Fixture.Machine a, Fixture.Machine b, WorldRepo ra, WorldRepo rb) {}

    private static Setup setup(String name) throws Exception {
        Fixture fx = new Fixture(name);
        Fixture.Machine a = fx.machine("Alice");
        Fixture.Machine b = fx.machine("Bob");
        fx.initWorld(a);
        return new Setup(fx, a, b, a.cloned(), b.cloned());
    }

    private static LockInfo lockAt(WorldRepo r, String sha) {
        return LockInfo.parse(r.readFile(sha, WorldRepo.LOCK_FILE));
    }

    @Test public void acquireRaceExactlyOneWins() throws Exception {
        Setup s = setup("race");
        String tip = s.ra.originMain();
        eq(tip, s.rb.originMain(), "both see the same tip");
        LockInfo free = lockAt(s.ra, tip);
        LockProtocol la = s.a.lock(s.ra), lb = s.b.lock(s.rb);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<PushOutcome> fa = ex.submit(() -> { go.await(); return la.acquire(tip, free, false, ""); });
        Future<PushOutcome> fb = ex.submit(() -> { go.await(); return lb.acquire(tip, free, false, ""); });
        go.countDown();
        PushOutcome oa = fa.get(), ob = fb.get();
        ex.shutdown();
        check(oa.applied() ^ ob.applied(), "exactly one acquire must win: " + oa.kind() + " / " + ob.kind());
        LockProtocol winner = oa.applied() ? la : lb;
        LockProtocol loser = oa.applied() ? lb : la;
        eq(PushOutcome.Kind.LOST, (oa.applied() ? ob : oa).kind(), "loser sees LOST");
        check(winner.inSession() && !loser.inSession(), "only the winner has a session");
        check(!Files.exists(loser.journalFile()), "loser's journal is gone");
        LockInfo remote = s.fx.remoteLock();
        eq(LockInfo.State.HOSTING, remote.state, "remote state");
        eq(winner.me().machineId(), remote.holderId, "remote holder");
        eq(1L, remote.seq, "seq incremented");
    }

    @Test public void heartbeatAndPublishAfterTakeoverAreLost() throws Exception {
        Setup s = setup("takeover");
        String tip = s.ra.originMain();
        LockProtocol la = s.a.lock(s.ra);
        eq(PushOutcome.Kind.APPLIED, la.acquire(tip, lockAt(s.ra, tip), false, "").kind(), "A acquires");
        eq(PushOutcome.Kind.APPLIED, la.heartbeat(LockInfo.State.HOSTING).kind(), "A heartbeats");

        s.rb.fetch();
        String aTip = s.rb.originMain();
        LockProtocol lb = s.b.lock(s.rb);
        s.rb.resetHardClean(aTip);
        eq(PushOutcome.Kind.APPLIED, lb.acquire(aTip, lockAt(s.rb, aTip), true, "").kind(), "B takes over");
        eq(aTip, s.rb.firstParent(s.fx.remoteMain()), "takeover commit's parent is A's stale tip");
        check(s.fx.remoteLock().tookOverFrom.contains("Alice"), "took_over_from recorded");

        String bTip = s.fx.remoteMain();
        eq(PushOutcome.Kind.LOST, la.heartbeat(LockInfo.State.HOSTING).kind(), "A's heartbeat is rejected");
        Files.createDirectories(s.a.world("server/world"));
        Files.writeString(s.a.world("server/world/a-progress.txt"), "A's work", StandardCharsets.UTF_8);
        eq(PushOutcome.Kind.LOST, la.publish().kind(), "A's publish is rejected");
        eq(bTip, s.fx.remoteMain(), "remote untouched by A");
        check(!s.fx.remoteHas("server/world/a-progress.txt"), "A's work did not reach GitHub");
    }

    @Test public void sessionNeverReusesACommit() throws Exception {
        Setup s = setup("noreuse");
        String tip = s.ra.originMain();
        LockProtocol la = s.a.lock(s.ra);
        List<String> seen = new ArrayList<>();
        seen.add(s.fx.remoteMain());
        la.acquire(tip, lockAt(s.ra, tip), false, "127.0.0.1:1");
        seen.add(s.fx.remoteMain());
        for (int i = 0; i < 3; i++) {
            eq(PushOutcome.Kind.APPLIED, la.heartbeat(LockInfo.State.HOSTING).kind(), "heartbeat " + i);
            seen.add(s.fx.remoteMain());
        }
        la.heartbeat(LockInfo.State.SAVING);
        seen.add(s.fx.remoteMain());
        eq(LockInfo.State.SAVING, s.fx.remoteLock().state, "SAVING announced");
        Files.createDirectories(s.a.world("server/world"));
        Files.writeString(s.a.world("server/world/level.dat"), "data", StandardCharsets.UTF_8);
        PushOutcome p = la.publish();
        eq(PushOutcome.Kind.APPLIED, p.kind(), "publish");
        seen.add(s.fx.remoteMain());

        Set<String> distinct = new HashSet<>(seen);
        eq(seen.size(), distinct.size(), "every push is a new commit: " + seen);
        for (String sha : seen.subList(1, seen.size()))
            eq(tip, s.ra.firstParent(sha), "every session commit has the base as parent");
        LockInfo fin = s.fx.remoteLock();
        eq(LockInfo.State.FREE, fin.state, "published lock is FREE");
        check(fin.seq > lockAt(s.ra, seen.get(seen.size() - 2)).seq, "seq keeps increasing");
        eq("data", s.fx.remoteFile("server/world/level.dat"), "world published");
        eq(p.remote(), s.ra.revParse(WorldRepo.MAIN), "local main follows the published commit");
        check(!la.inSession() && !Files.exists(s.a.cfg.journalFile()), "journal cleared");
        check(!s.ra.hasLocalChanges(), "clean after publish");
    }

    @Test public void pendingPushesResolveFromRemoteState() throws Exception {
        Setup s = setup("resolve");
        String tip = s.ra.originMain();
        LockProtocol la = s.a.lock(s.ra);
        la.acquire(tip, lockAt(s.ra, tip), false, "");
        Journal j = la.journal();

        // 1) A push that landed but whose reply was lost (e.g. power cut right after pushing).
        String landed = s.ra.commitWithFile(s.ra.treeOf(j.lastPushed), WorldRepo.LOCK_FILE,
                s.ra.readFile(j.lastPushed, WorldRepo.LOCK_FILE).replace("seq=1", "seq=2"), j.base, "hb", Instant.now());
        check(s.ra.push(landed, j.lastPushed, Duration.ofSeconds(30)).ok(), "raw push");
        j.inflight.add(landed);
        j.save(s.a.cfg.journalFile());
        LockProtocol restarted = s.a.lock(s.ra);
        restarted.adopt(Journal.load(s.a.cfg.journalFile()).journal());
        PushOutcome o = restarted.resolvePending();
        eq(PushOutcome.Kind.APPLIED, o.kind(), "landed push is recognised");
        eq(landed, restarted.journal().lastPushed, "lease advanced");

        // 2) A push that never left the computer.
        String never = s.ra.commitWithFile(s.ra.treeOf(landed), WorldRepo.LOCK_FILE, "state=HOSTING\nseq=3\n",
                j.base, "hb2", Instant.now());
        restarted.journal().inflight.add(never);
        o = restarted.resolvePending();
        eq(PushOutcome.Kind.NOT_APPLIED, o.kind(), "unlanded push is recognised");
        check(restarted.journal().inflight.isEmpty(), "in-flight cleared");

        // 3) GitHub unreachable: outcome unknown, in-flight kept for later.
        s.ra.git().ok(Duration.ofSeconds(30), "remote", "set-url", "origin", s.fx.root.resolve("missing.git").toString());
        restarted.journal().inflight.add(never);
        o = restarted.resolvePending();
        eq(PushOutcome.Kind.UNKNOWN, o.kind(), "unreachable remote");
        check(restarted.journal().inflight.contains(never), "in-flight kept when unknown");
    }

    @Test public void publishRetryPushesTheIdenticalCommit() throws Exception {
        Setup s = setup("retry");
        String tip = s.ra.originMain();
        LockProtocol la = s.a.lock(s.ra);
        la.acquire(tip, lockAt(s.ra, tip), false, "");
        Files.createDirectories(s.a.world("server/world"));
        Files.writeString(s.a.world("server/world/level.dat"), "v1", StandardCharsets.UTF_8);

        s.ra.git().ok(Duration.ofSeconds(30), "remote", "set-url", "origin", s.fx.root.resolve("missing.git").toString());
        PushOutcome o = la.publish();
        eq(PushOutcome.Kind.UNKNOWN, o.kind(), "offline publish");
        String fin = la.journal().finalSha;
        check(!fin.isEmpty(), "final commit recorded before pushing");
        eq(Journal.Phase.PUBLISHING, la.journal().phase, "phase");

        // Restart (power cut), back online: the same final commit is pushed, not a new one.
        s.ra.git().ok(Duration.ofSeconds(30), "remote", "set-url", "origin", s.fx.url);
        LockProtocol restarted = s.a.lock(s.ra);
        restarted.adopt(Journal.load(s.a.cfg.journalFile()).journal());
        o = restarted.publish();
        eq(PushOutcome.Kind.APPLIED, o.kind(), "publish after reconnect");
        eq(fin, s.fx.remoteMain(), "identical sha landed");
        eq("v1", s.fx.remoteFile("server/world/level.dat"), "world content");
    }

    @Test public void discardReleasesTheBaseWorld() throws Exception {
        Setup s = setup("discard");
        String tip = s.ra.originMain();
        LockProtocol la = s.a.lock(s.ra);
        la.acquire(tip, lockAt(s.ra, tip), false, "");
        Files.createDirectories(s.a.world("server/world"));
        Files.writeString(s.a.world("server/world/junk.dat"), "junk", StandardCharsets.UTF_8);
        eq(PushOutcome.Kind.APPLIED, la.discardAndRelease().kind(), "discard");
        eq(LockInfo.State.FREE, s.fx.remoteLock().state, "free");
        check(!s.fx.remoteHas("server/world/junk.dat"), "discarded changes not published");
        ne(tip, s.fx.remoteMain(), "release is a fresh commit, not the old tip (no ABA)");
        eq(s.ra.git().ok(Duration.ofSeconds(30), "rev-parse", tip + ":server"),
                s.ra.git().ok(Duration.ofSeconds(30), "rev-parse", s.fx.remoteMain() + ":server"), "world tree unchanged");
    }
}
