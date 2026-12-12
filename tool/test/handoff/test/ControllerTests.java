package handoff.test;

import handoff.app.AddPlayer;
import handoff.app.PlayController;
import handoff.app.Ui;
import handoff.git.DamagedWorldException;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.mods.ServerMods;
import handoff.settings.ServerSettings;
import handoff.util.Clock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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

        TestJars.fabric(bob.cfg.serverModsDir(), "bobs-mod.jar", "bobsmod", "1.0", "");   // waits for Bob's own session
        ScriptedUi ub = play(bob, new ScriptedUi());
        eq(Ui.Tone.NEUTRAL, ub.tone, "Bob is sent to Alice's server; events:\n" + ub.dump());
        contains(ub.headline, "Alice is hosting", "headline");
        contains(ub.detail, alice.cfg.joinAddressOverride, "join address shown");
        contains(ub.detail, "1 change in your Server mods folder will be used the next time you host", "Bob's mod waits");
        check(!ub.asked.contains("Server mod changes"), "a joiner is never asked about mods");
        eq(LockInfo.State.HOSTING, fx.remoteLock().state, "Bob did not touch the lock");

        ca.requestStop();   // "Stop & save now"
        ua.await(FINISH);
        good(ua);
        eq(LockInfo.State.FREE, fx.remoteLock().state, "released");
        check(!fx.remoteHas("pack/mods/bobs-mod.jar"), "Bob's waiting mod never reached the world");
    }

    // ------------------------------------------------------------------ the Server mods folder (DESIGN.md §3.1)

    private static Set<String> jarsIn(Path dir) throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(ServerMods::isJar).collect(Collectors.toSet());
        }
    }

    private static ServerMods mods(Fixture.Machine m) {
        return new ServerMods(m.cfg.serverModsDir(), m.cfg.serverModsSnapshot());
    }

    @Test public void serverModsFolderChangesReachTheWorldAndEveryHost() throws Exception {
        Fixture fx = new Fixture("e2e-mods");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        String needsLib = "\"depends\":{\"lib\":\"*\",\"minecraft\":\"26.3\"}";
        Path af = alice.cfg.serverModsDir(), bf = bob.cfg.serverModsDir();
        TestJars.fabric(af, "lib-1.0.jar", "lib", "1.0", "");
        TestJars.fabric(af, "gadgets-1.0.jar", "gadgets", "1.0", needsLib);
        TestJars.fabric(af, "oldstuff-1.0.jar", "oldstuff", "1.0", "");

        ScriptedUi u1 = play(alice, new ScriptedUi());   // the dialog's default is "Apply and play"
        good(u1);
        String m1 = u1.message("Server mod changes");
        contains(m1, "Add: Gadgets 1.0", "additions listed");
        contains(m1, "Add: Lib 1.0", "additions listed");
        for (String j : Set.of("lib-1.0.jar", "gadgets-1.0.jar", "oldstuff-1.0.jar"))
            check(fx.remoteHas("pack/mods/" + j), j + " is in the shared world");
        contains(fx.remoteFile("server/world/data/mods.txt"), "gadgets-1.0.jar", "the server ran with the new mods");
        eq(0, mods(alice).pending().size(), "nothing left waiting on Alice's computer");

        ScriptedUi u2 = play(bob, new ScriptedUi());   // Bob's first Play: his folder is filled, nothing to ask
        good(u2);
        check(!u2.asked.contains("Server mod changes"), "Bob wasn't asked: " + u2.asked);
        eq(Set.of("lib-1.0.jar", "gadgets-1.0.jar", "oldstuff-1.0.jar"), jarsIn(bf), "Bob's folder shows the server's mods");
        contains(fx.remoteFile("server/world/data/mods.txt"), "oldstuff-1.0.jar", "Bob's server ran them too");

        TestJars.fabric(bf, "gadgets-2.0.jar", "gadgets", "2.0", needsLib);   // update by dropping the new file
        Files.delete(bf.resolve("oldstuff-1.0.jar"));                         // remove by deleting
        ScriptedUi u3 = play(bob, new ScriptedUi());
        good(u3);
        String m3 = u3.message("Server mod changes");
        contains(m3, "Update: Gadgets 1.0 → 2.0", "update listed");
        contains(m3, "Remove: Oldstuff 1.0", "removal listed");
        contains(m3, "deletes its blocks", "removal warning");
        check(fx.remoteHas("pack/mods/gadgets-2.0.jar"), "new version shared");
        check(!fx.remoteHas("pack/mods/gadgets-1.0.jar"), "old version gone");
        check(!fx.remoteHas("pack/mods/oldstuff-1.0.jar"), "removed mod gone");
        eq(Set.of("lib-1.0.jar", "gadgets-2.0.jar"), jarsIn(bf), "Bob's folder lost the old version by itself");

        ScriptedUi u4 = play(alice, new ScriptedUi());   // Alice catches up without being asked
        good(u4);
        check(!u4.asked.contains("Server mod changes"), "Alice wasn't asked: " + u4.asked);
        eq(Set.of("lib-1.0.jar", "gadgets-2.0.jar"), jarsIn(af), "Alice's folder follows");
        eq("gadgets-2.0.jar\nlib-1.0.jar\n", fx.remoteFile("server/world/data/mods.txt"), "her server ran exactly those");
        check(u4.serverModsChanged > 0, "the window was told to refresh its counter");
    }

    private static ServerSettings settingsOf(Fixture.Machine m) {
        return new ServerSettings(m.cfg.serverSettingsDir(), m.cfg.serverSettingsSnapshot());
    }

    /** Edit the machine's Server settings folder's server.properties like a player would. */
    private static void editSettings(Fixture.Machine m, String from, String to) throws IOException {
        Path f = m.cfg.serverSettingsDir().resolve("server.properties");
        String text = Files.readString(f, StandardCharsets.UTF_8);
        check(text.contains(from), "server.properties has " + from + ":\n" + text);
        Files.writeString(f, text.replace(from, to), StandardCharsets.UTF_8);
    }

    private static String lastLine(String text) {
        List<String> l = text == null ? List.of() : text.lines().toList();
        return l.isEmpty() ? "" : l.getLast();
    }

    /** Successful FakeServer starts recorded in the machine's world copy. */
    private static long starts(Fixture.Machine m) {
        try {
            Path f = m.world("server/world/data/starts.txt");
            return Files.exists(f) ? Files.readAllLines(f, StandardCharsets.UTF_8).size() : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    private static boolean hosting(PlayController c) {
        return c.stage() == PlayController.Stage.HOSTING && !c.restartPending();
    }

    @Test public void serverSettingsFolderChangesReachTheWorldAndEveryHost() throws Exception {
        Fixture fx = new Fixture("e2e-settings");
        Fixture.Machine alice = fx.machine("Alice"), bob = fx.machine("Bob");
        fx.initWorld(alice);
        good(play(alice, new ScriptedUi()));   // fills Alice's folders
        Path aSettings = alice.cfg.serverSettingsDir(), bSettings = bob.cfg.serverSettingsDir();
        contains(Files.readString(aSettings.resolve("server.properties")), "view-distance=10", "the folder shows the shared settings");
        contains(fx.remoteFile("server/world/data/starts.txt"), "level-name=world online-mode=true", "managed settings pinned");

        editSettings(alice, "view-distance=10", "view-distance=12");
        Files.createDirectories(aSettings.resolve("config"));
        Files.writeString(aSettings.resolve("config/demo.toml"), "speed = 3\n", StandardCharsets.UTF_8);
        ScriptedUi u2 = play(alice, new ScriptedUi());   // the dialog's default is "Apply and play"
        good(u2);
        String m2 = u2.message("Server settings changes");
        contains(m2, "view-distance: 10 → 12", "the change is listed");
        contains(m2, "Add: config/demo.toml", "the new mod config is listed");
        contains(fx.remoteFile("server/server.base.properties"), "view-distance=12", "the shared settings changed");
        eq("speed = 3\n", fx.remoteFile("server/config/demo.toml"), "the mod config is shared");
        contains(lastLine(fx.remoteFile("server/world/data/starts.txt")), "view-distance=12", "the server ran with it");
        eq(0, settingsOf(alice).pending().size(), "nothing left waiting on Alice's computer");

        ScriptedUi u3 = play(bob, new ScriptedUi());
        good(u3);
        check(!u3.asked.contains("Server settings changes"), "Bob wasn't asked: " + u3.asked);
        contains(Files.readString(bSettings.resolve("server.properties")), "view-distance=12", "Bob's folder follows");
        eq("speed = 3\n", Files.readString(bSettings.resolve("config/demo.toml")), "including mod configs");

        editSettings(bob, "online-mode=true", "online-mode=false");
        String before = fx.remoteMain();
        ScriptedUi u4 = play(bob, new ScriptedUi().answer("can't be used", "Cancel"));
        eq(Ui.Tone.NEUTRAL, u4.tone, "cancelled; events:\n" + u4.dump());
        contains(u4.message("can't be used"), "online-mode can't be turned off", "explained (D-018)");
        eq(before, fx.remoteMain(), "nothing pushed: not even a lock");
    }

    @Test public void consoleSendsCommandsAndEveryListedPlayerIsAnOperator() throws Exception {
        Fixture fx = new Fixture("e2e-console");
        Fixture.Machine alice = fx.machine("Alice");
        alice.cfg.firstJoinGrace = Duration.ofMinutes(5);
        fx.initWorld(alice);
        ScriptedUi ui = new ScriptedUi();
        PlayController c = start(alice, ui);
        eq("The server isn't running right now.", c.command("list"), "no console before the server runs");
        waitFor(() -> hosting(c), Duration.ofSeconds(60), "hosting");

        contains(c.command("/whitelist add Carol"), "Added Carol to the whitelist", "a command and the server's answer");
        eq("Set the time to 1000", c.command("time set day"), "the leading / is optional");
        eq("(done)", c.command("say hello"), "a command without an answer");
        eq("Made Dave a server operator", c.command("op Dave"), "colour codes are removed");
        contains(c.command("STOP"), "Stop & save now", "stop saves and uploads, like the button");
        ui.await(FINISH);
        good(ui);
        eq("The server isn't running right now.", c.command("list"), "no console after the session");
        String ops = fx.remoteFile("server/ops.json");
        contains(ops, "\"Alice\"", "listed players are operators");
        contains(ops, "\"Bob\"", "listed players are operators");
        contains(fx.remoteFile("server/whitelist.json"), "Carol", "the console's change was saved with the world");
    }

    @Test public void restartAppliesWaitingChangesAndUndoesOnesThatStopTheServer() throws Exception {
        Fixture fx = new Fixture("e2e-restart");
        Fixture.Machine alice = fx.machine("Alice");
        alice.cfg.firstJoinGrace = Duration.ofMinutes(5);
        fx.initWorld(alice);
        ScriptedUi ui = new ScriptedUi();
        PlayController c = start(alice, ui);
        waitFor(() -> hosting(c) && starts(alice) == 1, Duration.ofSeconds(60), "hosting");

        editSettings(alice, "view-distance=10", "view-distance=14");   // the folder was filled before hosting
        c.requestRestart();
        waitFor(() -> hosting(c) && starts(alice) == 2, Duration.ofSeconds(60), "restarted with the new settings");
        contains(ui.message("Server settings changes"), "view-distance: 10 → 14", "asked first");
        contains(lastLine(Files.readString(alice.world("server/world/data/starts.txt"))), "view-distance=14", "in use");
        eq(List.of(), settingsOf(alice).pendingAgainst(alice.cfg.serverDir(), true), "no longer waiting");

        TestJars.fabric(alice.cfg.serverModsDir(), "crashes-server.jar", "boom", "1.0", "");
        editSettings(alice, "view-distance=14", "view-distance=16");
        c.requestRestart();
        waitFor(() -> hosting(c) && starts(alice) == 3, Duration.ofSeconds(90), "running again after the bad changes");
        String last = lastLine(Files.readString(alice.world("server/world/data/starts.txt")));
        contains(last, "view-distance=14", "the changes that stopped the server were undone");
        check(!last.contains("crashes-server"), "the bad mod was taken out again: " + last);
        check(ui.asked.contains("Server mod changes"), "asked about the mod: " + ui.asked);

        c.requestStop();
        ui.await(FINISH);
        good(ui);
        contains(fx.remoteFile("server/server.base.properties"), "view-distance=14", "the working change was saved");
        check(!fx.remoteHas("pack/mods/crashes-server.jar"), "the bad mod never reached the world");
        eq(3L, lines(fx.remoteFile("server/world/data/starts.txt")), "one session, three starts");
        eq(1, mods(alice).pending().size(), "the bad mod still waits in the folder");
        eq(1, settingsOf(alice).pending().size(), "so does the undone setting");
    }

    @Test public void aNewModThatStopsTheServerIsNeverSaved() throws Exception {
        Fixture fx = new Fixture("e2e-mods-crash");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        TestJars.fabric(alice.cfg.serverModsDir(), "crashes-server.jar", "boom", "1.0", "");

        ScriptedUi ui = play(alice, new ScriptedUi());
        eq(Ui.Tone.BAD, ui.tone, "error shown; events:\n" + ui.dump());
        contains(ui.headline, "didn't start", "headline");
        contains(ui.detail, "Add: Boom 1.0", "names the new mod as the likely cause");
        eq(LockInfo.State.FREE, fx.remoteLock().state, "released");
        check(!fx.remoteHas("pack/mods/crashes-server.jar"), "the mod never reached the world");
        check(!fx.remoteHas("server/world/level.dat"), "world unchanged");
        check(Files.exists(alice.cfg.serverModsDir().resolve("crashes-server.jar")), "still in Alice's folder");
        eq(1, mods(alice).pending().size(), "still waiting, to be fixed or removed");
    }

    @Test public void filesThatCantRunOnTheServerAreNeverApplied() throws Exception {
        Fixture fx = new Fixture("e2e-mods-refused");
        Fixture.Machine alice = fx.machine("Alice");
        fx.initWorld(alice);
        Path af = alice.cfg.serverModsDir();
        TestJars.withEntry(af, "forgemod.jar", "META-INF/mods.toml", "modLoader=\"javafml\"");
        TestJars.fabric(af, "minimap.jar", "minimap", "3.0", "\"environment\":\"client\"");
        TestJars.fabric(af, "fine.jar", "fine", "1.0", "");
        String before = fx.remoteMain();

        ScriptedUi cancel = play(alice, new ScriptedUi().answer("can't be added", "Cancel"));
        eq(Ui.Tone.NEUTRAL, cancel.tone, "cancelled; events:\n" + cancel.dump());
        contains(cancel.message("can't be added"), "Forge", "Forge jar explained");
        contains(cancel.message("can't be added"), "client-only", "client mod explained");
        eq(before, fx.remoteMain(), "nothing pushed: not even a lock");

        ScriptedUi ui = play(alice, new ScriptedUi().answer("can't be added", "Play without them"));
        good(ui);
        for (String j : Set.of("forgemod.jar", "minimap.jar", "fine.jar"))
            check(!fx.remoteHas("pack/mods/" + j), j + " not applied: the changes go together");
        eq(3, mods(alice).pending().size(), "all three still waiting in the folder");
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
