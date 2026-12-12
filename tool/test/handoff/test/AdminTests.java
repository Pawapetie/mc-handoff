package handoff.test;

import handoff.app.AddPlayer;
import handoff.app.Pack;
import handoff.app.PlayController;
import handoff.app.Ui;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.util.Clock;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;

/** Admin commands that write to the world repo outside a session (add-player). */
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
}
