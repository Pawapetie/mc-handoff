package handoff.test;

import handoff.app.AddPlayer;
import handoff.app.Pack;
import handoff.app.PlayController;
import handoff.app.Restore;
import handoff.app.Snapshot;
import handoff.app.Ui;
import handoff.git.WorldRepo;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.util.Clock;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;

/** Admin commands that work on the world repo outside a session: add-player, snapshot, restore. */
public final class AdminTests {

    private static List<String> remotePlayers(Fixture fx) {
        return Pack.parse(fx.remoteFile("pack.properties")).players();
    }

    private static String bare(Fixture fx, String... args) {
        return fx.bareGit().run(Duration.ofSeconds(30), args).out().strip();
    }

    @Test public void withPlayersKeepsEveryOtherLine() {
        eq("a=1\n# players=x\nplayers=Alice,Bob\nb=2\n",
                AddPlayer.withPlayers("a=1\n# players=x\nplayers=Alice\nb=2\n", List.of("Alice", "Bob")), "replaced in place");
        eq("a=1\nplayers=X\n", AddPlayer.withPlayers("a=1", List.of("X")), "appended when missing (no final newline)");
        eq("players=X\n", AddPlayer.withPlayers("", List.of("X")), "empty file");
        eq("players=A,C\nk=v\n", AddPlayer.withPlayers("players=A\nplayers=B\nk=v\n", List.of("A", "C")), "duplicates collapsed");
        eq("players=X", AddPlayer.withPlayers("players=", List.of("X")), "no newline added where there was none");
        eq("Players=Q\nplayers=X\n", AddPlayer.withPlayers("Players=Q\n", List.of("X")), "key is case-sensitive, like Props");
    }

    @Test public void addPlayerChangesOnlyThePlayerListAndTheNextHostWhitelists() throws Exception {
        Fixture fx = new Fixture("addplayer");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        String before = fx.remoteMain();
        String lockBefore = fx.remoteLock().serialize();

        AddPlayer.Outcome o = AddPlayer.run(alice.cfg, "Carol_99", alice.log);
        eq(AddPlayer.Result.ADDED, o.result(), o.message());
        String after = fx.remoteMain();
        eq(before, bare(fx, "rev-parse", after + "^1"), "a fresh commit on top of the old tip");
        eq("pack.properties", bare(fx, "diff", "--name-only", before, after), "nothing but pack.properties changed");
        eq(List.of("Alice", "Bob", "Carol_99"), remotePlayers(fx), "name appended");
        eq(lockBefore, fx.remoteLock().serialize(), "lock untouched (still FREE, same seq)");
        check(!alice.repo().hasLocalChanges(), "local working tree untouched");

        ScriptedUi ui = new ScriptedUi();
        PlayController c = new PlayController(bob.cfg, ui, Clock.SYSTEM, bob.log);
        Thread t = new Thread(c, "controller-bob");
        t.setDaemon(true);
        t.start();
        ui.await(Duration.ofSeconds(120));
        eq(Ui.Tone.GOOD, ui.tone, "Bob's session ends safely; events:\n" + ui.dump());
        contains(fx.remoteFile("server/whitelist.json"), "Carol_99", "the next host whitelisted the new player");
        eq(List.of("Alice", "Bob", "Carol_99"), remotePlayers(fx), "the list survived Bob's session");
    }

    @Test public void addPlayerIsANoOpWhenAlreadyListed() throws Exception {
        Fixture fx = new Fixture("addplayer-dup");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        String before = fx.remoteMain();
        AddPlayer.Outcome o = AddPlayer.run(alice.cfg, "bob", alice.log);
        eq(AddPlayer.Result.ALREADY_LISTED, o.result(), o.message());
        eq(0, AddPlayer.exitCode(o.result()), "success exit code");
        eq(before, fx.remoteMain(), "nothing pushed");
    }

    @Test public void addPlayerRefusesWhileTheWorldIsInUse() throws Exception {
        Fixture fx = new Fixture("addplayer-busy");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo rb = bob.cloned();
        LockProtocol lb = bob.lock(rb);
        String tip = rb.originMain();
        eq(PushOutcome.Kind.APPLIED, lb.acquire(tip, LockInfo.parse(rb.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(),
                "Bob hosts");
        String hosting = fx.remoteMain();

        AddPlayer.Outcome o = AddPlayer.run(alice.cfg, "Carol", alice.log);
        eq(AddPlayer.Result.BUSY, o.result(), o.message());
        contains(o.message(), "Bob", "says who is playing");
        eq(1, AddPlayer.exitCode(o.result()), "failure exit code");
        o = AddPlayer.run(bob.cfg, "Carol", bob.log);
        eq(AddPlayer.Result.MY_SESSION, o.result(), o.message());
        eq(hosting, fx.remoteMain(), "Bob's session was never disturbed");

        eq(PushOutcome.Kind.APPLIED, lb.discardAndRelease().kind(), "Bob releases");
        eq(AddPlayer.Result.ADDED, AddPlayer.run(alice.cfg, "Carol", alice.log).result(), "works once the world is free");
        eq(LockInfo.State.FREE, fx.remoteLock().state, "still free");
    }

    @Test public void addPlayerLosesARaceToSomeoneStartingToPlay() throws Exception {
        Fixture fx = new Fixture("addplayer-race");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo rb = bob.cloned();
        LockProtocol lb = bob.lock(rb);
        AtomicBoolean once = new AtomicBoolean();
        AddPlayer.Outcome o = AddPlayer.run(alice.cfg, "Carol", alice.log, () -> {
            if (!once.compareAndSet(false, true)) return;
            try {   // Bob presses Play between Alice's read and her push
                rb.fetch();
                String tip = rb.originMain();
                PushOutcome p = lb.acquire(tip, LockInfo.parse(rb.readFile(tip, WorldRepo.LOCK_FILE)), false, "");
                if (!p.applied()) throw new AssertionError("Bob should get the lock: " + p);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        eq(AddPlayer.Result.BUSY, o.result(), o.message());
        LockInfo l = fx.remoteLock();
        eq(LockInfo.State.HOSTING, l.state, "Bob's lock stands");
        eq("Bob", l.holderName, "Bob holds it");
        check(!remotePlayers(fx).contains("Carol"), "Alice's stale commit never landed");
    }

    @Test public void addPlayerRejectsBadNamesAndNeedsALocalCopy() throws Exception {
        Fixture fx = new Fixture("addplayer-input");
        Fixture.Machine alice = fx.machine("Alice"), carol = fx.machine("Carol");
        fx.initWorld(alice);
        for (String bad : List.of("ab", "has space", "seventeen_chars_x", "émile", "")) {
            try {
                AddPlayer.run(alice.cfg, bad, alice.log);
                throw new AssertionError("accepted invalid name '" + bad + "'");
            } catch (IllegalArgumentException expected) {
                contains(expected.getMessage(), "username", "plain message for '" + bad + "'");
            }
        }
        eq(AddPlayer.Result.NO_LOCAL_COPY, AddPlayer.run(carol.cfg, "Dave", carol.log).result(), "no clone yet");
        eq(List.of("Alice", "Bob"), remotePlayers(fx), "nothing changed");
    }

    // ------------------------------------------------------------------ snapshot and restore (D-031, D-032)

    private static final String REGION = "server/world/region/r.9.9.mca";   // FakeServer writes r.0.0

    @Test public void snapshotKeepsTheLatestSavedWorldAsOneCommit() throws Exception {
        Fixture fx = new Fixture("snapshot");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob"), carol = fx.machine("Carol");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned(), rb = bob.cloned();
        Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 1")));
        String saved = fx.remoteMain();
        LockProtocol lb = bob.lock(rb);
        rb.fetch();
        String tip = rb.originMain();
        eq(PushOutcome.Kind.APPLIED, lb.acquire(tip, LockInfo.parse(rb.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(),
                "Bob is playing (his session isn't saved yet)");

        Snapshot.Outcome o = Snapshot.run(alice.cfg, alice.log);
        eq(Snapshot.Result.SAVED, o.result(), o.message());
        check(o.file().startsWith(alice.cfg.snapshotsDir()), "in the snapshots folder: " + o.file());
        contains(o.file().getFileName().toString(), saved.substring(0, 7), "named after the save point");
        contains(o.message(), "of 10 GB", "says how full the folder is");
        String snap = ra.bundleHeads(o.file()).get(Snapshot.REF);
        check(snap != null, "the bundle holds the snapshot");
        eq(null, ra.firstParent(snap), "one world state, none of the history before it");
        eq(ra.treeOf(saved), ra.treeOf(snap), "the latest saved world, not Bob's running session");
        eq(HistoryTrim.withParent(ra.rawCommit(saved), null), ra.rawCommit(snap), "same author, dates and message");
        eq(null, ra.revParse(Snapshot.REF), "the temporary ref is gone");
        try (var files = Files.list(alice.cfg.snapshotsDir())) {
            eq(1L, files.count(), "no temporary file left behind");
        }

        eq(Snapshot.Result.ALREADY_SAVED, Snapshot.run(alice.cfg, alice.log).result(), "the same save point twice");
        eq(Snapshot.Result.NO_LOCAL_COPY, Snapshot.run(carol.cfg, carol.log).result(), "no clone yet");
        alice.cfg.worldRepoUrl = "git@github.com:someone/another-world.git";
        eq(Snapshot.Result.WRONG_WORLD, Snapshot.run(alice.cfg, alice.log).result(), "a copy of a different world");
    }

    @Test public void restorePutsAnEarlierWorldBackAndKeepsThePlayerList() throws Exception {
        Fixture fx = new Fixture("restore");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 1"), "server/world/data/one.txt", Fixture.txt("1")));
        Snapshot.Outcome snap = Snapshot.run(alice.cfg, alice.log);
        String file = snap.file().getFileName().toString();
        Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 2")));
        String third = Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 3"), "server/world/data/three.txt", Fixture.txt("3")));
        eq(AddPlayer.Result.ADDED, AddPlayer.run(alice.cfg, "Carol", alice.log).result(), "Carol added later");
        String before = fx.remoteMain();
        int seqBefore = (int) fx.remoteLock().seq;

        Restore.Outcome list = Restore.run(alice.cfg, null, false, alice.log);
        eq(Restore.Result.LISTED, list.result(), list.message());
        contains(list.message(), third.substring(0, 7), "lists the save points");
        contains(list.message(), file, "lists the snapshot files");

        Restore.Outcome dry = Restore.run(alice.cfg, file, false, alice.log);
        eq(Restore.Result.DRY_RUN, dry.result(), dry.message());
        contains(dry.message(), "--yes", "says how to do it");
        contains(dry.message(), "Alice, Bob, Carol", "says the player list stays");
        eq(before, fx.remoteMain(), "a dry run pushes nothing");

        Restore.Outcome o = Restore.run(alice.cfg, file, true, alice.log);
        eq(Restore.Result.RESTORED, o.result(), o.message());
        contains(o.message(), before.substring(0, 7), "says how to undo it");
        eq("state 1", fx.remoteFile(REGION), "the old world is back");
        check(!fx.remoteHas("server/world/data/three.txt"), "files made later are gone with it");
        eq(List.of("Alice", "Bob", "Carol"), remotePlayers(fx), "the player list is today's");
        eq(before, bare(fx, "rev-parse", "main^1"), "a fresh commit on top: the replaced version stays a save point");
        LockInfo l = fx.remoteLock();
        eq(LockInfo.State.FREE, l.state, "still free");
        eq(seqBefore, (int) l.seq, "the lock is today's");
        String snapCommit = ra.bundleHeads(snap.file()).get(Snapshot.REF);
        for (String changed : bare(fx, "diff", "--name-only", ra.treeOf(snapCommit), "main^{tree}").split("\n"))
            check(changed.isBlank() || changed.equals("lock.properties") || changed.equals("pack.properties"),
                    "only the lock and the player list differ from the snapshot: " + changed);

        String restored = fx.remoteMain();
        eq(Restore.Result.ALREADY_RESTORED, Restore.run(alice.cfg, file, true, alice.log).result(), "running it again");
        eq(restored, fx.remoteMain(), "nothing pushed the second time");

        Restore.Outcome back = Restore.run(alice.cfg, third.substring(0, 7), true, alice.log);
        eq(Restore.Result.RESTORED, back.result(), back.message());
        eq("state 3", fx.remoteFile(REGION), "a save point from the history works too");
        eq("3", fx.remoteFile("server/world/data/three.txt"), "with all of its files");

        ScriptedUi ui = new ScriptedUi();   // the next host plays the restored world
        PlayController c = new PlayController(bob.cfg, ui, Clock.SYSTEM, bob.log);
        Thread t = new Thread(c, "controller-bob");
        t.setDaemon(true);
        t.start();
        ui.await(Duration.ofSeconds(120));
        eq(Ui.Tone.GOOD, ui.tone, "Bob's session ends safely; events:\n" + ui.dump());
        eq("state 3", fx.remoteFile(REGION), "Bob played on the restored world");
        contains(fx.remoteFile("server/whitelist.json"), "Carol", "today's players are let in");
    }

    @Test public void restoreRefusesWhileSomeonePlaysAndLosesRacesSafely() throws Exception {
        Fixture fx = new Fixture("restore-busy");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned(), rb = bob.cloned();
        String first = Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 1")));
        Fixture.quickSession(alice, ra, Map.of(REGION, Fixture.txt("state 2")));
        LockProtocol lb = bob.lock(rb);
        rb.fetch();
        String tip = rb.originMain();
        eq(PushOutcome.Kind.APPLIED, lb.acquire(tip, LockInfo.parse(rb.readFile(tip, WorldRepo.LOCK_FILE)), false, "").kind(), "Bob plays");
        String hosting = fx.remoteMain();

        Restore.Outcome o = Restore.run(alice.cfg, first.substring(0, 7), true, alice.log);
        eq(Restore.Result.BUSY, o.result(), o.message());
        contains(o.message(), "Bob is playing", "says who");
        eq(Restore.Result.MY_SESSION, Restore.run(bob.cfg, first.substring(0, 7), true, bob.log).result(), "on the host's own computer");
        eq(hosting, fx.remoteMain(), "Bob's session was never disturbed");
        check(lb.publish().applied(), "Bob saves");

        AtomicBoolean once = new AtomicBoolean();
        LockProtocol lb2 = bob.lock(rb);
        o = Restore.run(alice.cfg, first.substring(0, 7), true, alice.log, () -> {
            if (!once.compareAndSet(false, true)) return;
            try {   // Bob presses Play between Alice's read and her push
                rb.fetch();
                String t2 = rb.originMain();
                if (!lb2.acquire(t2, LockInfo.parse(rb.readFile(t2, WorldRepo.LOCK_FILE)), false, "").applied())
                    throw new AssertionError("Bob should get the lock");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        eq(Restore.Result.BUSY, o.result(), o.message());
        eq("Bob", fx.remoteLock().holderName, "Bob's lock stands");
        eq(LockInfo.State.HOSTING, fx.remoteLock().state, "still playing");
    }

    @Test public void restoreRefusesUnknownAndDamagedTargets() throws Exception {
        Fixture fx = new Fixture("restore-bad");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        WorldRepo ra = alice.cloned();
        String before = fx.remoteMain();
        eq(Restore.Result.NOT_FOUND, Restore.run(alice.cfg, "deadbeef", true, alice.log).result(), "not a save point");
        eq(Restore.Result.NOT_FOUND, Restore.run(alice.cfg, "no-such-file.bundle", true, alice.log).result(), "no such file");

        String notAWorld = ra.commitWithFile(null, "notes.txt", "hello", null, "not a world", java.time.Instant.now());
        java.nio.file.Path bundle = fx.root.resolve("not-a-world.bundle");
        ra.updateRef(Snapshot.REF, notAWorld);
        ra.bundleCreate(bundle, Snapshot.REF);
        ra.deleteRef(Snapshot.REF);
        Restore.Outcome o = Restore.run(alice.cfg, bundle.toString(), true, alice.log);
        eq(Restore.Result.DAMAGED_TARGET, o.result(), o.message());
        contains(o.message(), "lock.properties", "names what's missing");
        eq(before, fx.remoteMain(), "nothing pushed");
    }
}
