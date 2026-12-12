package handoff.test;

import handoff.app.AddPlayer;
import handoff.app.PlayController;
import handoff.app.Ui;
import handoff.git.DamagedWorldException;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.util.Clock;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;
import static handoff.test.Assert.ne;

/**
 * End to end: the real Play controller on simulated computers, a local bare repo as GitHub, FakeServer as
 * Minecraft, and a scripted UI answering the dialogs.
 */
public final class ControllerTests {
    private static final Duration FINISH = Duration.ofSeconds(120);

    private static PlayController start(Fixture.Machine m, ScriptedUi ui) {
        PlayController c = new PlayController(m.cfg, ui, Clock.SYSTEM, m.log);
        Thread t = new Thread(c, "controller-" + m.name);
        t.setDaemon(true);
        t.start();
        return c;
    }

    private static ScriptedUi play(Fixture.Machine m, ScriptedUi ui) throws InterruptedException {
        start(m, ui);
        ui.await(FINISH);
        return ui;
    }

    private static void waitFor(BooleanSupplier cond, Duration timeout, String what) throws InterruptedException {
        long end = System.nanoTime() + timeout.toNanos();
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out waiting for " + what);
            Thread.sleep(100);
        }
    }

    private static long lines(String s) { return s == null ? 0 : s.lines().count(); }

    private static void good(ScriptedUi ui) {
        eq(Ui.Tone.GOOD, ui.tone, "expected 'safe to leave'; events:\n" + ui.dump());
        contains(ui.headline, "safe to leave", "headline");
    }

    @Test public void playHostsSavesAndHandsTheWorldOver() throws Exception {
        Fixture fx = new Fixture("e2e-handover");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);

        ScriptedUi u1 = play(alice, new ScriptedUi());
        good(u1);
        check(u1.hostingShown, "hosting screen shown");
        LockInfo l = fx.remoteLock();
        eq(LockInfo.State.FREE, l.state, "world released");
        eq("Alice", l.holderName, "last host recorded");
        eq(1L, lines(fx.remoteFile("server/world/data/sessions.txt")), "Alice's session saved");
        contains(fx.remoteFile("server/whitelist.json"), "Bob", "pack players whitelisted on first host");
        check(!fx.remoteHas("server/world/session.lock"), "session.lock never published");
        check(!fx.remoteHas("server/server.properties"), "generated server.properties (RCON password) never published");
        check(!Files.exists(alice.cfg.journalFile()), "no journal left behind");

        ScriptedUi u2 = play(bob, new ScriptedUi());   // first Play on Bob's computer: clones, hosts
        good(u2);
        eq("Bob", fx.remoteLock().holderName, "Bob hosted");
        eq(2L, lines(fx.remoteFile("server/world/data/sessions.txt")), "Bob continued Alice's world");

        ScriptedUi u3 = play(alice, new ScriptedUi());  // Alice's old copy catches up
        good(u3);
        eq(3L, lines(fx.remoteFile("server/world/data/sessions.txt")), "Alice continued Bob's world");
    }

    @Test public void secondPlayerJoinsTheRunningHost() throws Exception {
        Fixture fx = new Fixture("e2e-join");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        alice.cfg.firstJoinGrace = Duration.ofSeconds(90);
        alice.cfg.joinAddressOverride = "127.0.0.1:" + alice.cfg.serverPort;
        fx.initWorld(alice);

        ScriptedUi ua = new ScriptedUi();
        PlayController ca = start(alice, ua);
        waitFor(() -> ca.stage() == PlayController.Stage.HOSTING, Duration.ofSeconds(60), "Alice hosting");

        ScriptedUi ub = play(bob, new ScriptedUi());
        eq(Ui.Tone.NEUTRAL, ub.tone, "Bob is sent to Alice's server; events:\n" + ub.dump());
        contains(ub.headline, "Alice is hosting", "headline");
        contains(ub.detail, alice.cfg.joinAddressOverride, "join address shown");
        eq(LockInfo.State.HOSTING, fx.remoteLock().state, "Bob did not touch the lock");

        ca.requestStop();   // "Stop & save now"
        ua.await(FINISH);
        good(ua);
        eq(LockInfo.State.FREE, fx.remoteLock().state, "released");
    }

    @Test public void powerCutThenContinuePublishesTheLostSession() throws Exception {
        Fixture fx = new Fixture("e2e-powercut");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        // Simulate: Play pressed, server ran and changed the world, then the key card was pulled.
        WorldRepo r = alice.cloned();
        LockProtocol lp = alice.lock(r);
        String tip = r.originMain();
        eq(PushOutcome.Kind.APPLIED, lp.acquire(tip, LockInfo.parse(r.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(), "acquire");
        lp.recordServer(0, 0, "");
        Files.createDirectories(alice.world("server/world"));
        Files.writeString(alice.world("server/world/before-cut.dat"), "progress", StandardCharsets.UTF_8);

        ScriptedUi ui = play(alice, new ScriptedUi().answer("ended unexpectedly", "Continue playing"));
        good(ui);
        check(ui.asked.contains("Your last session ended unexpectedly"), "recovery dialog shown: " + ui.asked);
        eq("progress", fx.remoteFile("server/world/before-cut.dat"), "progress from before the power cut published");
        eq(LockInfo.State.FREE, fx.remoteLock().state, "released");
    }

    @Test public void powerCutThenDiscardRestoresTheLastSave() throws Exception {
        Fixture fx = new Fixture("e2e-discard");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo r = alice.cloned();
        LockProtocol lp = alice.lock(r);
        String tip = r.originMain();
        lp.acquire(tip, LockInfo.parse(r.readFile(tip, WorldRepo.LOCK_FILE)), false, "");
        lp.recordServer(0, 0, "");
        Files.createDirectories(alice.world("server/world"));
        Files.writeString(alice.world("server/world/half-written.dat"), "?", StandardCharsets.UTF_8);

        // Discard, then the controller carries on and hosts a normal session.
        ScriptedUi ui = play(alice, new ScriptedUi().answer("ended unexpectedly", "Discard"));
        good(ui);
        check(!fx.remoteHas("server/world/half-written.dat"), "discarded progress not published");
        eq(1L, lines(fx.remoteFile("server/world/data/sessions.txt")), "then a fresh session ran");
    }

    @Test public void takeoverWhenHostIsOfflineAndTheOldHostRecovers() throws Exception {
        Fixture fx = new Fixture("e2e-takeover");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        bob.cfg.onlineMax = Duration.ofSeconds(1);
        bob.cfg.offlineAfter = Duration.ofSeconds(2);
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        LockProtocol lp = alice.lock(ra);
        String tip = ra.originMain();
        lp.acquire(tip, LockInfo.parse(ra.readFile(tip, WorldRepo.LOCK_FILE)), false, "");
        lp.recordServer(0, 0, "");
        Files.createDirectories(alice.world("server/world"));
        Files.writeString(alice.world("server/world/alice-unsaved.dat"), "alice", StandardCharsets.UTF_8);
        Thread.sleep(3500);   // Alice's computer "lost power": no heartbeats

        ScriptedUi ub = play(bob, new ScriptedUi().answer("seems to be offline", "Take over"));
        good(ub);
        check(ub.asked.contains("Alice seems to be offline"), "takeover dialog: " + ub.asked);
        eq("Bob", fx.remoteLock().holderName, "Bob hosted");
        check(!fx.remoteHas("server/world/alice-unsaved.dat"), "Alice's unsaved session is not in Bob's world");

        // Power comes back; Alice presses Play.
        ScriptedUi ua = play(alice, new ScriptedUi());
        good(ua);
        check(ua.asked.contains("Your last session was interrupted"), "explained to Alice: " + ua.asked);
        String backups = ra.git().ok(Duration.ofSeconds(30), "for-each-ref", "--format=%(refname)", "refs/heads/backup/");
        check(!backups.isBlank(), "backup branch created");
        eq("alice", ra.readFile(backups.lines().findFirst().orElseThrow(), "server/world/alice-unsaved.dat"),
                "Alice's unsaved work kept in the backup");
        check(!fx.remoteHas("server/world/alice-unsaved.dat"), "backup is local only");
        eq(2L, lines(fx.remoteFile("server/world/data/sessions.txt")), "Alice continued from Bob's world");
    }

    @Test public void hostNoticesItLostTheLockAndKeepsABackup() throws Exception {
        Fixture fx = new Fixture("e2e-lost");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        alice.cfg.firstJoinGrace = Duration.ofSeconds(90);
        fx.initWorld(alice);
        ScriptedUi ua = new ScriptedUi();
        PlayController ca = start(alice, ua);
        waitFor(() -> ca.stage() == PlayController.Stage.HOSTING, Duration.ofSeconds(60), "Alice hosting");

        // Bob forces a takeover directly on "GitHub" (as if Alice's internet had been down for a long time).
        // Alice heartbeats every second, so (like the real tool) re-read and retry until the CAS wins.
        WorldRepo rb = bob.cloned();
        LockProtocol lb = bob.lock(rb);
        PushOutcome took = null;
        for (int i = 0; i < 20 && (took == null || !took.applied()); i++) {
            rb.fetch();
            String aliceTip = rb.originMain();
            rb.resetHardClean(aliceTip);
            took = lb.acquire(aliceTip, LockInfo.parse(rb.readFile(aliceTip, WorldRepo.LOCK_FILE)), true, "");
        }
        eq(PushOutcome.Kind.APPLIED, took.kind(), "Bob takes over");
        String bobTip = fx.remoteMain();

        ua.await(FINISH);
        eq(Ui.Tone.WARN, ua.tone, "Alice is told; events:\n" + ua.dump());
        contains(ua.headline, "took over", "headline");
        eq(bobTip, fx.remoteMain(), "Alice did not overwrite Bob's lock");
        WorldRepo ra = alice.repo();
        String backups = ra.git().ok(Duration.ofSeconds(30), "for-each-ref", "--format=%(refname)", "refs/heads/backup/");
        check(!backups.isBlank(), "Alice's session kept as a backup");
        check(ra.readFile(backups.lines().findFirst().orElseThrow(), "server/world/level.dat") != null,
                "backup contains the world Alice's server saved");
        check(!Files.exists(alice.cfg.journalFile()), "Alice's journal cleared");
    }

    @Test public void unreadablePlayerListNeverAutoStops() throws Exception {
        Fixture fx = new Fixture("e2e-oddlist");
        Fixture.Machine alice = fx.machine("Alice", "oddlist");
        alice.cfg.firstJoinGrace = Duration.ofSeconds(2);
        fx.initWorld(alice);
        ScriptedUi ui = new ScriptedUi();
        PlayController c = start(alice, ui);
        waitFor(() -> c.stage() == PlayController.Stage.HOSTING, Duration.ofSeconds(60), "hosting");
        Thread.sleep(5000);   // well past the grace period
        eq(PlayController.Stage.HOSTING, c.stage(), "still hosting: people might be playing");
        check(ui.dump().contains("Can't read who is online"), "player told why; events:\n" + ui.dump());
        c.requestStop();
        ui.await(FINISH);
        good(ui);
    }

    @Test public void serverThatCannotStartReleasesTheWorldUnchanged() throws Exception {
        Fixture fx = new Fixture("e2e-crash");
        Fixture.Machine alice = fx.machine("Alice", "crash");
        fx.initWorld(alice);
        String before = fx.remoteMain();
        ScriptedUi ui = play(alice, new ScriptedUi());
        eq(Ui.Tone.BAD, ui.tone, "error shown; events:\n" + ui.dump());
        contains(ui.headline, "didn't start", "headline");
        eq(LockInfo.State.FREE, fx.remoteLock().state, "lock released");
        ne(before, fx.remoteMain(), "released with a fresh commit");
        check(!fx.remoteHas("server/world/level.dat"), "world unchanged");
        check(!Files.exists(alice.cfg.journalFile()), "no journal left");
    }

    /** Push a commit on top of {@code parent} that keeps only pack.properties, like the 2026-12-12 incident. */
    private static String breakRemote(WorldRepo r, String parent) throws Exception {
        String bad = r.commitWithFile(null, WorldRepo.PACK_FILE, r.readFile(parent, WorldRepo.PACK_FILE), parent,
                "broken by hand", Instant.now());
        check(r.push(bad, parent, Duration.ofSeconds(60)).ok(), "damaged commit pushed");
        return bad;
    }

    private static void damagedShown(ScriptedUi ui) {
        eq(Ui.Tone.BAD, ui.tone, "refused; events:\n" + ui.dump());
        contains(ui.headline, "damaged", "headline");
        contains(ui.detail, "lock.properties", "names what's missing");
    }

    @Test public void damagedWorldOnGitHubIsNeverUsed() throws Exception {
        Fixture fx = new Fixture("e2e-damaged");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        String bad = breakRemote(ra, ra.originMain());

        damagedShown(play(alice, new ScriptedUi()));
        eq(bad, fx.remoteMain(), "no lock taken on top of the damaged world");
        check(Files.exists(alice.world(WorldRepo.LOCK_FILE)), "Alice's copy kept its lock file");
        check(Files.exists(alice.world("server/server.base.properties")), "Alice's copy kept the world files");
        check(!Files.exists(alice.cfg.journalFile()), "no session started");

        damagedShown(play(bob, new ScriptedUi()));   // a computer whose first Play clones the damaged world
        eq(bad, fx.remoteMain(), "Bob changed nothing either");

        try {
            AddPlayer.run(alice.cfg, "Carol", alice.log);
            throw new AssertionError("add-player used a damaged world");
        } catch (DamagedWorldException expected) {
            eq(bad, expected.commit(), "add-player names the commit");
        }
        eq(bad, fx.remoteMain(), "add-player pushed nothing");
    }

    @Test public void damagedWorldStopsRecoveryBeforeItTouchesAnything() throws Exception {
        Fixture fx = new Fixture("e2e-damaged-recovery");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        LockProtocol la = alice.lock(ra);
        String tip = ra.originMain();
        eq(PushOutcome.Kind.APPLIED, la.acquire(tip, LockInfo.parse(ra.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(),
                "Alice's session starts");
        // Alice's computer loses power mid-session; meanwhile the world on GitHub gets broken on top of her lock.
        String bad = breakRemote(ra, fx.remoteMain());

        damagedShown(play(alice, new ScriptedUi()));
        eq(bad, fx.remoteMain(), "nothing pushed");
        check(Files.exists(alice.cfg.journalFile()), "Alice's session journal kept for when the world is repaired");
        check(Files.exists(alice.world("server/server.base.properties")), "Alice's copy untouched");
        eq(0L, (long) ra.git().ok(Duration.ofSeconds(30), "branch", "--list", "backup/*").lines().count(),
                "no backup branch made: nothing was reset");
    }

    @Test public void playRefusesACopyOfADifferentWorldUntilItIsRenamed() throws Exception {
        Fixture test = new Fixture("e2e-switch-test"), real = new Fixture("e2e-switch-real");
        Fixture.Machine alice = test.machine("Alice");
        test.initWorld(alice);                       // Alice's copy comes from the test world
        real.initWorld(real.machine("Owner"));       // the real world is set up from another computer
        String testTip = test.remoteMain(), realTip = real.remoteMain();

        alice.cfg.worldRepoUrl = real.url;           // world_repo_url switched, folder not moved yet
        ScriptedUi u = play(alice, new ScriptedUi());
        eq(Ui.Tone.BAD, u.tone, "refused; events:\n" + u.dump());
        contains(u.headline, "different world", "headline");
        contains(u.detail, "rename", "says how to switch");
        eq(testTip, test.remoteMain(), "test world untouched");
        eq(realTip, real.remoteMain(), "real world untouched");
        eq(AddPlayer.Result.WRONG_WORLD, AddPlayer.run(alice.cfg, "Carol", alice.log).result(), "add-player refuses too");

        Files.move(alice.cfg.worldDir, alice.cfg.worldDir.resolveSibling("world-old"));   // the documented fix
        good(play(alice, new ScriptedUi()));
        eq("Alice", real.remoteLock().holderName, "Alice hosted the real world");
        eq(testTip, test.remoteMain(), "the test world was never written");
    }
}
