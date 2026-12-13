package handoff.test;

import handoff.app.AddPlayer;
import handoff.app.PlayController;
import handoff.app.Ui;
import handoff.core.WorldSize;
import handoff.git.WorldRepo;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.util.Clock;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;
import static handoff.test.Fixture.quickSession;
import static handoff.test.Fixture.txt;

/** Keeping the world's history short (DESIGN.md §4.6) and every computer's copy small (§5.2 step 1). */
public final class HistoryTests {
    private static final Duration PUSH = Duration.ofSeconds(30);
    private static final Duration FINISH = Duration.ofSeconds(120);
    private static final String REGION = "server/world/region/r.9.9.mca";   // FakeServer writes r.0.0

    private static List<WorldRepo.LogEntry> chain(WorldRepo r, String tip) throws Exception {
        return r.firstParentLog(tip);
    }

    private static List<String> shas(List<WorldRepo.LogEntry> chain) {
        return chain.stream().map(WorldRepo.LogEntry::sha).toList();
    }

    /** Pack files the fake GitHub holds (with receive.unpackLimit=1 every push arrives as one). */
    private static Set<String> packs(Fixture fx) throws Exception {
        try (var files = Files.list(fx.bare.resolve("objects").resolve("pack"))) {
            return Set.copyOf(files.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".idx")).toList());
        }
    }

    /** Trees and blobs in packs received since {@code before}: world files uploaded again. */
    private static long worldObjectsReceived(Fixture fx, Set<String> before) throws Exception {
        long n = 0;
        for (String idx : packs(fx)) {
            if (before.contains(idx)) continue;
            Path f = fx.bare.resolve("objects").resolve("pack").resolve(idx);
            String out = fx.bareGit().run(Duration.ofSeconds(30), "verify-pack", "-v", f.toString()).out();
            n += out.lines().filter(l -> l.contains(" tree ") || l.contains(" blob ")).count();
        }
        return n;
    }

    private static String bare(Fixture fx, String... args) {
        return fx.bareGit().run(Duration.ofSeconds(60), args).out().strip();
    }

    private static String blobOf(WorldRepo r, byte[] content) {
        return r.git().run(Duration.ofSeconds(30), Map.of(), content, List.of("hash-object", "--stdin")).out().strip();
    }

    private static ScriptedUi play(Fixture.Machine m, ScriptedUi ui) throws InterruptedException {
        PlayController c = new PlayController(m.cfg, ui, Clock.SYSTEM, m.log);
        Thread t = new Thread(c, "controller-" + m.name);
        t.setDaemon(true);
        t.start();
        ui.await(FINISH);
        return ui;
    }

    private static void good(ScriptedUi ui) {
        eq(Ui.Tone.GOOD, ui.tone, "expected 'safe to leave'; events:\n" + ui.dump());
        contains(ui.headline, "safe to leave", "headline");
    }

    private static long lines(String s) { return s == null ? 0 : s.lines().count(); }

    @Test public void trimKeepsTheNewestSavePointsByteForByte() throws Exception {
        Fixture fx = new Fixture("trim-keeps");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo r = alice.cloned();
        bare(fx, "config", "receive.unpackLimit", "1");   // keep every push as a pack, to see what was uploaded
        bare(fx, "config", "receive.autogc", "false");    // and no repacking on "GitHub" in between
        List<String> mainValues = new ArrayList<>(List.of(fx.remoteMain()));

        for (int i = 1; i <= 8; i++) {
            quickSession(alice, r, Map.of(REGION, txt("state " + i), "server/world/data/s" + i + ".txt", txt("x")));
            mainValues.add(fx.remoteMain());
            if (i == 3) {   // a commit that changes no world: never costs a save point
                eq(AddPlayer.Result.ADDED, AddPlayer.run(alice.cfg, "Carol", alice.log).result(), "add-player");
                mainValues.add(fx.remoteMain());
            }
            if (i == 4) {   // a session released unchanged (e.g. the server couldn't start)
                r.fetch();
                String tip = r.originMain();
                LockProtocol lp = alice.lock(r);
                eq(PushOutcome.Kind.APPLIED, lp.acquire(tip, LockInfo.parse(r.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(), "acquire");
                mainValues.add(fx.remoteMain());
                eq(PushOutcome.Kind.APPLIED, lp.discardAndRelease().kind(), "released unchanged");
                mainValues.add(fx.remoteMain());
            }

            String tip = fx.remoteMain();
            r.fetch();
            List<WorldRepo.LogEntry> before = chain(r, tip);
            List<String> fps = r.worldFingerprints(shas(before));
            int keep = HistoryTrim.keepCount(fps, 5);
            Set<String> packsBefore = packs(fx);
            HistoryTrim.Outcome t = HistoryTrim.run(r, tip, 5, PUSH, alice.log);
            if (i + 1 <= 5) {   // the initial world + i sessions
                eq(HistoryTrim.Result.NOTHING_TO_DO, t.result(), "session " + i + ": " + t);
                eq(tip, fx.remoteMain(), "nothing pushed");
                continue;
            }
            eq(HistoryTrim.Result.TRIMMED, t.result(), "session " + i + ": " + t);
            eq(0L, worldObjectsReceived(fx, packsBefore), "session " + i + ": only the rebuilt commits were uploaded");
            check(r.hasBitmap(), "the trim left this copy with a bitmap");
            mainValues.add(fx.remoteMain());
            eq(t.newTip(), fx.remoteMain(), "GitHub has the short history");
            eq(t.newTip(), r.originMain(), "local origin/main follows");

            List<WorldRepo.LogEntry> after = chain(r, t.newTip());
            eq(keep, after.size(), "session " + i + ": exactly the kept commits");
            eq(5, HistoryTrim.countSavePoints(r, t.newTip()), "five save points");
            check(after.getLast().parents().isEmpty(), "the oldest kept commit is now the root");
            for (int k = 0; k < keep; k++) {
                String orig = before.get(k).sha(), now = after.get(k).sha();
                eq(r.treeOf(orig), r.treeOf(now), "the same world, byte for byte (commit " + k + ")");
                eq(HistoryTrim.withParent(r.rawCommit(orig), null), HistoryTrim.withParent(r.rawCommit(now), null),
                        "author, dates and message unchanged (commit " + k + ")");
            }
            check(!r.hasLocalChanges(), "working tree untouched by moving the refs");
        }
        eq(mainValues.size(), new HashSet<>(mainValues).size(), "main never went back to an earlier commit: " + mainValues);
        eq("state 8", fx.remoteFile(REGION), "the newest world is on GitHub");
        eq(List.of("Alice", "Bob", "Carol"), handoff.app.Pack.parse(fx.remoteFile("pack.properties")).players(),
                "the player list survived");

        // The dropped world states are no longer part of the history, so GitHub can let them go.
        String oldest = blobOf(r, txt("state 1"));
        check(!bare(fx, "rev-list", "--objects", "main").contains(oldest), "state 1 is unreachable on GitHub");
        bare(fx, "reflog", "expire", "--expire=now", "--all");
        bare(fx, "gc", "--prune=now", "--quiet");
        check(!fx.bareGit().run(Duration.ofSeconds(30), "cat-file", "-e", oldest).ok(), "and a gc on GitHub's side frees it");
        check(fx.bareGit().run(Duration.ofSeconds(30), "cat-file", "-e", blobOf(r, txt("state 8"))).ok(), "the newest world stays");
        check(fx.bareGit().run(Duration.ofSeconds(60), "fsck", "--connectivity-only").ok(), "GitHub's history is complete");
    }

    @Test public void trimLosesARaceToSomeonePressingPlayAndLeavesThemAlone() throws Exception {
        Fixture fx = new Fixture("trim-race");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned(), rb = bob.cloned();
        for (int i = 1; i <= 5; i++) quickSession(alice, ra, Map.of(REGION, txt("state " + i)));
        String published = fx.remoteMain();

        LockProtocol lb = bob.lock(rb);
        AtomicReference<PushOutcome> bobGot = new AtomicReference<>();
        HistoryTrim.Outcome t = HistoryTrim.run(ra, published, 5, PUSH, alice.log, () -> {
            try {   // Bob presses Play between Alice's publish and her trim
                rb.fetch();
                String tip = rb.originMain();
                rb.resetHardClean(tip);
                bobGot.set(lb.acquire(tip, LockInfo.parse(rb.readFile(tip, WorldRepo.LOCK_FILE)), false, ""));
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        eq(HistoryTrim.Result.MOVED_ON, t.result(), "the trim stood back: " + t);
        check(bobGot.get().applied(), "Bob got the world");
        eq(LockInfo.State.HOSTING, fx.remoteLock().state, "Bob's lock stands");
        eq(published, ra.revParse(WorldRepo.MAIN), "Alice's local copy wasn't moved");
        eq(PushOutcome.Kind.APPLIED, lb.heartbeat(LockInfo.State.HOSTING).kind(), "Bob's heartbeats still work");

        Files.writeString(bob.world(REGION), "bob's state", StandardCharsets.UTF_8);
        PushOutcome p = lb.publish();
        check(p.applied(), "Bob saves");
        HistoryTrim.Outcome t2 = HistoryTrim.run(rb, p.remote(), 5, PUSH, bob.log);
        eq(HistoryTrim.Result.TRIMMED, t2.result(), "Bob's own trim: " + t2);
        eq(5, HistoryTrim.countSavePoints(rb, fx.remoteMain()), "five save points");
        eq("bob's state", fx.remoteFile(REGION), "Bob's session is the newest");
    }

    @Test public void trimWithGitHubUnreachableChangesNothingAndTheNextOneWorks() throws Exception {
        Fixture fx = new Fixture("trim-offline");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo r = alice.cloned();
        for (int i = 1; i <= 5; i++) quickSession(alice, r, Map.of(REGION, txt("state " + i)));
        String published = fx.remoteMain();

        String nowhere = fx.root.resolve("nowhere.git").toAbsolutePath().toString().replace('\\', '/');
        r.git().ok(Duration.ofSeconds(30), "remote", "set-url", "origin", nowhere);
        HistoryTrim.Outcome t = HistoryTrim.run(r, published, 5, PUSH, alice.log);
        eq(HistoryTrim.Result.UNKNOWN, t.result(), "can't tell, so nothing assumed: " + t);
        eq(published, fx.remoteMain(), "GitHub untouched");
        eq(published, r.revParse(WorldRepo.MAIN), "local copy untouched");

        r.git().ok(Duration.ofSeconds(30), "remote", "set-url", "origin", fx.url);
        HistoryTrim.Outcome t2 = HistoryTrim.run(r, published, 5, PUSH, alice.log);
        eq(HistoryTrim.Result.TRIMMED, t2.result(), "the next try works: " + t2);
        eq(t2.newTip(), r.revParse(WorldRepo.MAIN), "local main moved to the short history");
    }

    @Test public void playTrimsAtTheEndAndAnOldCopyCatchesUpWithoutABackup() throws Exception {
        Fixture fx = new Fixture("trim-play");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        good(play(bob, new ScriptedUi()));   // Bob's copy now has the old (long) history
        WorldRepo rb = bob.repo();
        String bobsOld = rb.revParse(WorldRepo.MAIN);

        WorldRepo ra = alice.cloned();
        for (int i = 1; i <= 5; i++) {
            String f = quickSession(alice, ra, Map.of(REGION, txt("state " + i)));
            HistoryTrim.run(ra, f, 5, PUSH, alice.log);
        }
        check(!shas(chain(ra, fx.remoteMain())).contains(bobsOld), "Bob's copy is on a history GitHub no longer has");

        ScriptedUi ub = play(bob, new ScriptedUi());
        good(ub);
        eq("", rb.git().ok(Duration.ofSeconds(30), "for-each-ref", "--format=%(refname)", "refs/heads/backup/"),
                "no backup made: the old history held nothing unsaved");
        check(ub.events.stream().anyMatch(e -> e.startsWith("status: Finishing up")), "the trim ran after the publish:\n" + ub.dump());
        rb.fetch();
        eq(5, HistoryTrim.countSavePoints(rb, fx.remoteMain()), "Bob's session end trimmed GitHub");
        check(chain(rb, fx.remoteMain()).getLast().parents().isEmpty(), "rooted at the oldest kept save point");
        eq(fx.remoteMain(), rb.revParse(WorldRepo.MAIN), "Bob's local main follows the trim");
        check(!rb.hasLocalChanges(), "Bob's working tree is clean");
        eq("state 5", fx.remoteFile(REGION), "Bob continued Alice's world");
        eq(2L, lines(fx.remoteFile("server/world/data/sessions.txt")), "both of Bob's sessions are in it");

        WorldSize ws = WorldSize.load(bob.cfg.worldSizeFile());
        check(ws != null && ws.bytes() > 0, "the size on GitHub was recorded: " + ws);
        eq(5, ws.savePoints(), "after the trim");
    }

    @Test public void takeoverThenTrimStillKeepsTheAbsentHostsSessionAsABackup() throws Exception {
        Fixture fx = new Fixture("trim-takeover");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        bob.cfg.onlineMax = Duration.ofSeconds(1);
        bob.cfg.offlineAfter = Duration.ofSeconds(2);
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        for (int i = 1; i <= 5; i++) quickSession(alice, ra, Map.of(REGION, txt("state " + i)));
        String aliceBase = fx.remoteMain();

        LockProtocol lp = alice.lock(ra);
        lp.acquire(aliceBase, LockInfo.parse(ra.readFile(aliceBase, WorldRepo.LOCK_FILE)), false, "");
        lp.recordServer(0, 0, "");
        Files.writeString(alice.world("server/world/alice-unsaved.dat"), "alice", StandardCharsets.UTF_8);
        Thread.sleep(3500);   // Alice's computer "lost power"

        ScriptedUi ub = play(bob, new ScriptedUi().answer("seems to be offline", "Take over"));
        good(ub);
        bob.repo().fetch();
        check(!shas(chain(bob.repo(), fx.remoteMain())).contains(aliceBase), "the trim re-created Alice's base");

        ScriptedUi ua = play(alice, new ScriptedUi());
        good(ua);
        check(ua.asked.contains("Your last session was interrupted"), "explained to Alice: " + ua.asked);
        String backups = ra.git().ok(Duration.ofSeconds(30), "for-each-ref", "--format=%(refname)", "refs/heads/backup/");
        check(!backups.isBlank(), "backup branch created");
        eq("alice", ra.readFile(backups.lines().findFirst().orElseThrow(), "server/world/alice-unsaved.dat"),
                "Alice's unsaved work kept in the backup");
        check(!fx.remoteHas("server/world/alice-unsaved.dat"), "backup is local only");
        eq(2L, lines(fx.remoteFile("server/world/data/sessions.txt")), "Alice continued from Bob's world");
        ra.fetch();
        eq(5, HistoryTrim.countSavePoints(ra, fx.remoteMain()), "still five save points");
    }

    @Test public void playTidiesWhatTheTrimsLeftOnThisComputer() throws Exception {
        Fixture fx = new Fixture("trim-tidy");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo r = alice.cloned();
        Random rnd = new Random(42);
        List<byte[]> regions = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            byte[] region = new byte[300_000];   // like a region file: doesn't compress
            rnd.nextBytes(region);
            regions.add(region);
            String f = quickSession(alice, r, Map.of(REGION, region));
            HistoryTrim.Outcome t = HistoryTrim.run(r, f, 5, PUSH, alice.log);
            eq(i < 5 ? HistoryTrim.Result.NOTHING_TO_DO : HistoryTrim.Result.TRIMMED, t.result(), "session " + i + ": " + t);
        }
        // init + 7 states, 5 kept: the trims dropped init, state 1 and state 2. Each trim's repack already cleared
        // what the previous trim left here, so only the last trim's leftovers (state 2) remain for the tidy-up.
        check(!r.hasObject(blobOf(r, regions.get(0))), "state 1 was cleared by the next trim's repack");
        String dropped = blobOf(r, regions.get(1));
        check(r.hasObject(dropped), "state 2, dropped by the last trim, is still on this computer");
        long unreferenced = r.unreferencedBytes(r.objectStats());
        check(unreferenced >= 300_000, "and counted as unreferenced: " + unreferenced);

        alice.cfg.tidyAfterBytes = 300_000;
        ScriptedUi u = play(alice, new ScriptedUi());
        good(u);
        check(u.events.stream().anyMatch(e -> e.startsWith("status: Tidying up")), "tidied first:\n" + u.dump());
        check(!r.hasObject(dropped), "the dropped state is gone from this computer");
        check(r.git().run(Duration.ofSeconds(60), "fsck", "--connectivity-only").ok(), "the local history is complete");
        check(!r.hasLocalChanges(), "working tree clean");
    }
}
