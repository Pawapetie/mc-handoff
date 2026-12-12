package handoff.app;

import handoff.client.Net;
import handoff.client.Prism;
import handoff.core.Config;
import handoff.core.Decider;
import handoff.core.Journal;
import handoff.core.Recovery;
import handoff.core.Version;
import handoff.git.DamagedWorldException;
import handoff.git.Git;
import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;
import handoff.lock.Staleness;
import handoff.mods.ModMirror;
import handoff.mods.ModPlan;
import handoff.mods.ServerMods;
import handoff.server.ServerFiles;
import handoff.server.ServerLog;
import handoff.server.ServerProcess;
import handoff.server.SleepBlocker;
import handoff.util.Clock;
import handoff.util.Log;
import handoff.util.Os;
import handoff.util.Times;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The Play button (DESIGN.md §5): preflight → recovery → read → decide → host/join → stop → publish.
 * Runs on its own worker thread; talks to the player only through {@link Ui}.
 */
public final class PlayController implements Runnable {

    public enum Stage { STARTING, DECIDING, WAITING, ACQUIRING, PREPARING, HOSTING, STOPPING, PUBLISHING, DONE }

    /** Thrown to end the flow with a final message. */
    private static final class Finish extends RuntimeException {
        final Ui.Tone tone;
        final String headline;
        final String detail;

        Finish(Ui.Tone tone, String headline, String detail) {
            super(headline, null, false, false);
            this.tone = tone;
            this.headline = headline;
            this.detail = detail;
        }
    }

    private enum RecoveryResult { PROCEED, RESUME_ALIVE, RESUME_DEAD }

    private final Config cfg;
    private final Ui ui;
    private final Clock clock;
    private final Log log;

    private WorldRepo repo;
    private LockProtocol lock;
    private Pack pack = Pack.parse("");
    private final ServerMods mods;
    /** Server mod changes the player confirmed for this session (applied once the lock is ours), or null. */
    private ModPlan modsToApply;

    private volatile Stage stage = Stage.STARTING;
    private final AtomicBoolean stopRequested = new AtomicBoolean();
    private final AtomicBoolean cancelRequested = new AtomicBoolean();
    private final AtomicBoolean leaveAnyway = new AtomicBoolean();
    private final AtomicBoolean openMinecraft = new AtomicBoolean();
    private final AtomicBoolean keepRunning = new AtomicBoolean();
    private volatile boolean lockLost;
    private volatile String lockLostTo = "";

    private volatile ServerProcess server;
    private SleepBlocker sleepBlocker;
    private ScheduledExecutorService heartbeats;
    private volatile long lastHeartbeatOkMono;
    private volatile Instant lastHeartbeatOkWall;
    private volatile Instant lastBeatWall;
    private volatile boolean offlineBannerShown;   // only clear the banner we set ourselves
    private int rconPort;
    private String rconPassword = "";

    public PlayController(Config cfg, Ui ui, Clock clock, Log log) {
        this.cfg = cfg;
        this.ui = ui;
        this.clock = clock;
        this.log = log;
        this.mods = new ServerMods(cfg.serverModsDir(), cfg.serverModsSnapshot());
    }

    // ------------------------------------------------------------------ signals from the UI

    public Stage stage() { return stage; }

    public void requestStop() { stopRequested.set(true); }

    public void keepRunning() { keepRunning.set(true); }

    public void openMinecraft() { openMinecraft.set(true); }

    public void leaveAnyway() { leaveAnyway.set(true); }

    public void cancel() { cancelRequested.set(true); stopRequested.set(true); }

    /** True while the world on this computer has unsaved/unuploaded changes or the lock is held. */
    public boolean busy() {
        return switch (stage) {
            case ACQUIRING, PREPARING, HOSTING, STOPPING, PUBLISHING -> true;
            default -> false;
        };
    }

    /** Best-effort emergency stop (JVM shutdown hook): ask the server to save and stop. */
    public void emergencyStop() {
        ServerProcess s = server;
        if (s != null && s.alive()) {
            log.warn("shutdown hook: stopping server");
            s.stop(Duration.ofSeconds(5), Duration.ofSeconds(20));
        }
    }

    // ------------------------------------------------------------------ main flow

    @Override public void run() {
        try {
            flow();
        } catch (Finish f) {
            stage = Stage.DONE;
            ui.hosting(null);
            ui.uploadPending(false);
            ui.finished(f.tone, f.headline, f.detail);
        } catch (DamagedWorldException e) {
            log.error("refusing a damaged world", e);
            stage = Stage.DONE;
            ui.hosting(null);
            ui.uploadPending(false);
            ui.finished(Ui.Tone.BAD, e.friendly(), e.explanation());
        } catch (GitException e) {
            log.error("git failure", e);
            stage = Stage.DONE;
            ui.finished(Ui.Tone.BAD, e.friendly(), detailFor(e));
        } catch (Throwable t) {
            log.error("unexpected failure", t);
            stage = Stage.DONE;
            ui.finished(Ui.Tone.BAD, "Something went wrong",
                    t + "\n\nYour world is safe on GitHub as of the last save. See Details / the log in "
                            + cfg.logsDir() + ".");
        } finally {
            stage = Stage.DONE;
            stopHeartbeats();
            if (sleepBlocker != null) sleepBlocker.close();
            if (server != null) server.close();
        }
    }

    private void flow() throws Exception {
        ui.status("Getting ready…", "Checking this computer.");
        preflightLocal();
        openRepo();

        RecoveryResult rr = recover();
        if (rr == RecoveryResult.RESUME_ALIVE || rr == RecoveryResult.RESUME_DEAD) {
            resume(rr == RecoveryResult.RESUME_ALIVE);
            return;
        }
        decideLoop();
    }

    /** Continue a session found by recovery: refresh the lock right away (it may be hours old), then host. */
    private void resume(boolean reattach) throws Exception {
        ui.status("Reserving the world again…", "");
        PushOutcome o = lock.heartbeat(LockInfo.State.HOSTING);
        log.info("resume heartbeat: " + o.kind());
        switch (o.kind()) {
            case APPLIED -> { }
            case LOST -> {
                if (reattach) {   // our old server is still running a session that is no longer ours: stop it
                    Journal j = lock.journal();
                    rconPort = j.rconPort;
                    rconPassword = j.rconPassword;
                    try (ServerProcess old = ServerProcess.attach(j.serverPid, spec(List.of()), log, line -> { })) {
                        old.stop(cfg.killAfterSaved, Duration.ofMinutes(10));
                    } catch (IOException e) {
                        log.warn("could not stop the old server: " + e.getMessage());
                    }
                }
                lockLostTo = remoteHolder(o.remote());
                handleLostAfterStop();
            }
            case NOT_APPLIED, UNKNOWN -> throw new Finish(Ui.Tone.BAD, "Can't reach GitHub",
                    "Your unsaved session is safe on this computer. Check your internet connection and press Play again.");
        }
        startHeartbeats();
        runSession(reattach);
    }

    // ------------------------------------------------------------------ preflight

    private void preflightLocal() throws Exception {
        List<String> fatal = new ArrayList<>();
        if (Runtime.version().feature() < 25)
            fatal.add("This needs Java 25 or newer, but it is running on Java " + Runtime.version().feature() + ".");
        fatal.addAll(cfg.dataDirProblems());
        if (Os.isMac() && cfg.gitExe.equals("/usr/bin/git")) {
            Process p = new ProcessBuilder("/usr/bin/xcode-select", "-p").redirectErrorStream(true).start();
            if (p.waitFor() != 0)
                fatal.add("git isn't installed yet. Open Terminal and run:  xcode-select --install");
        }
        if (fatal.isEmpty()) {
            GitResult r = new Git(cfg.gitExe, cfg.stateDir, cfg.stateDir.resolve("empty-hooks"))
                    .run(Duration.ofSeconds(30), "--version");
            if (!r.ok()) fatal.add("git isn't working on this computer (" + r.err().strip() + ").");
        }
        if (cfg.worldRepoUrl.isBlank() && !Files.isDirectory(cfg.worldDir.resolve(".git")))
            fatal.add("The shared world's GitHub address isn't set (world_repo_url in config/shared.properties).");
        try {
            long free = Files.getFileStore(cfg.stateDir).getUsableSpace();
            if (free < 2L * 1024 * 1024 * 1024)
                fatal.add("Less than 2 GB free disk space. Free up some space and try again.");
        } catch (IOException ignored) { }
        if (!fatal.isEmpty()) throw new Finish(Ui.Tone.BAD, "Can't start yet", String.join("\n\n", fatal));
    }

    /**
     * The existing clone must come from the configured world repo (D-022). Otherwise changing world_repo_url
     * (test world → real world) would silently keep using the old clone. Nothing is touched before this check.
     */
    private void requireSameWorld() throws Exception {
        if (cfg.worldRepoUrl.isBlank()) return;   // not configured: keep using the existing clone (preflight rule)
        String origin = repo.originUrl();
        if (WorldRepo.sameRepoUrl(origin, cfg.worldRepoUrl)) return;
        log.warn("world clone origin " + origin + " != world_repo_url " + cfg.worldRepoUrl);
        String detail = "The world folder on this computer (" + cfg.worldDir + ") was downloaded from\n" + origin
                + "\nbut Play is set up for\n" + cfg.worldRepoUrl + "\n\nNothing was changed. ";
        detail += Files.exists(cfg.journalFile())
                ? "This computer also has an unfinished session from the old world, so don't switch yet: ask for help."
                : "To switch, close Play, rename that folder (for example to 'world-old'), and press Play again.";
        throw new Finish(Ui.Tone.BAD, "This computer has a copy of a different world", detail);
    }

    private void openRepo() throws Exception {
        repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        lock = new LockProtocol(repo, cfg.journalFile(),
                new LockProtocol.Identity(cfg.machineId, cfg.machineName), clock);
        if (!repo.exists()) {
            ui.status("Downloading the shared world…", "First time on this computer. This can take a while.");
            repo.cloneFrom(cfg.worldRepoUrl);
        } else {
            requireSameWorld();
            repo.configure();
        }
        List<String> removed = repo.removeStaleLockFiles();
        if (!removed.isEmpty()) log.warn("removed stale git lock files: " + removed);
        if (repo.head() != null && repo.repairIndexIfCorrupt()) log.warn("git index was corrupt; rebuilt it");
        // Housekeeping only when no session exists: an active session's commits are not referenced by local refs.
        if (!Files.exists(cfg.journalFile()) && repo.looseObjectCount() > 2000) {
            ui.status("Tidying up…", "Cleaning old data out of the local copy.");
            repo.maintenance();
        }
        long size = repo.sizeOnDisk();
        if (size > 3L * 1024 * 1024 * 1024)
            log.warn("world repo is " + (size >> 20) + " MB on disk; GitHub recommends keeping repos under ~5 GB");
    }

    // ------------------------------------------------------------------ recovery (DESIGN.md §6)

    private RecoveryResult recover() throws Exception {
        Journal.Loaded jl = Journal.load(cfg.journalFile());
        if (jl.status() == Journal.Status.INVALID) log.warn("journal unreadable: " + jl.problem());
        if (jl.status() == Journal.Status.VALID) {
            lock.adopt(jl.journal());
            ui.status("Checking your last session…", "");
            PushOutcome p = lock.resolvePending();
            if (p != null && p.kind() == PushOutcome.Kind.UNKNOWN)
                throw new Finish(Ui.Tone.BAD, "Can't reach GitHub",
                        "Your last session needs to be checked with GitHub before you can play. Check your internet connection and press Play again.");
        }
        repo.fetch();
        String remoteTip = repo.originMain();
        // Before anything is decided or changed: a tip without lock.properties would read as FREE (D-021).
        if (remoteTip != null) repo.requireIntact(remoteTip);
        LockInfo remoteLock = remoteTip == null ? null : readLock(remoteTip);
        Journal j = jl.status() == Journal.Status.VALID ? lock.journal() : null;
        boolean serverAlive = j != null && ServerProcess.isOurServerAlive(j.serverPid, j.rconPort, j.rconPassword);
        boolean dirty = repo.head() != null && repo.hasLocalChanges();
        Recovery.Case c = Recovery.analyze(jl.status(), j, remoteTip, remoteLock, cfg.machineId, serverAlive, dirty);
        log.info("recovery: " + c + " (journal " + jl.status() + ", remote " + remoteLock + ")");

        switch (c) {
            case NONE -> { return RecoveryResult.PROCEED; }
            case ACQUIRE_NEVER_LANDED -> { lock.clearSession(); return RecoveryResult.PROCEED; }
            case DISCARD_INVALID_JOURNAL, DIRTY_WITHOUT_SESSION -> {
                String name = dirty && repo.head() != null ? backupWorkingTree("unknown") : "";
                if (remoteTip != null) repo.resetHardClean(remoteTip);
                Journal.delete(cfg.journalFile());
                if (dirty)
                    ui.choose("Leftover changes found",
                            "This computer had world changes that were never uploaded. They don't belong to any session, so "
                                    + "they were kept as a backup (" + name + ") and the world was reset to the version on GitHub.",
                            List.of("OK"), 0);
                return RecoveryResult.PROCEED;
            }
            case PUBLISH_DONE -> {
                // The final commit already reached GitHub; only the local bookkeeping is missing.
                repo.updateRef(WorldRepo.MAIN, j.finalSha);
                repo.syncIndexToHead();
                lock.clearSession();
                return RecoveryResult.PROCEED;
            }
            case MINE_PUBLISH_PENDING -> {
                ui.status("Finishing the upload from last time…", "Your last session was saved but not fully uploaded.");
                publishWithRetries(false);
                return RecoveryResult.PROCEED;
            }
            case LOST_TO_OTHER -> {
                String name = handleLost(remoteTip, remoteLock);
                ui.choose("Your last session was interrupted",
                        (remoteLock == null ? "Someone" : remoteLock.holderName)
                                + " took over the world while this computer was away. Your session from that time is kept "
                                + "as a backup (" + name + "), and you now have the latest shared world.",
                        List.of("OK"), 0);
                return RecoveryResult.PROCEED;
            }
            case MINE_SERVER_ALIVE -> {
                log.info("re-attaching to running server pid " + j.serverPid);
                return RecoveryResult.RESUME_ALIVE;
            }
            case ORPHAN_REMOTE_MINE -> {
                lock.adoptOrphan(remoteTip, remoteLock);
                return askContinueOrDiscard(remoteLock.since);
            }
            case MINE_SERVER_DEAD -> {
                // Reserved but the server never ran (e.g. power cut right after pressing Play): nothing to ask.
                if (j.phase == Journal.Phase.ACQUIRING && !dirty) return RecoveryResult.RESUME_DEAD;
                return askContinueOrDiscard(j.startedAt);
            }
        }
        return RecoveryResult.PROCEED;
    }

    private RecoveryResult askContinueOrDiscard(Instant since) throws Exception {
        int c = ui.choose("Your last session ended unexpectedly",
                "The session you started " + Times.localDayHm(since) + " ended without saving (power cut or crash?). "
                        + "Nobody else has played since, so your progress is still on this computer.\n\n"
                        + "Continue playing: start the server on it (Minecraft repairs anything half-written) and save "
                        + "normally when you're done.\n\nDiscard: throw it away and go back to the last saved version.",
                List.of("Continue playing", "Discard"), 0);
        if (c < 0)
            throw new Finish(Ui.Tone.NEUTRAL, "Nothing was changed",
                    "Your unsaved session is still on this computer. Press Play again when you want to decide.");
        if (c == 1) {
            ui.status("Going back to the last saved version…", "");
            publishWithRetries(true);
            return RecoveryResult.PROCEED;
        }
        return RecoveryResult.RESUME_DEAD;
    }

    // ------------------------------------------------------------------ decide (DESIGN.md §5.2 step 4)

    private void decideLoop() throws Exception {
        Staleness.Thresholds th = new Staleness.Thresholds(cfg.onlineMax, cfg.offlineAfter);
        while (true) {
            if (cancelRequested.get()) throw new Finish(Ui.Tone.NEUTRAL, "Cancelled", "Nothing was changed.");
            stage = Stage.DECIDING;
            ui.status("Checking who's playing…", "");
            repo.fetch();
            String tip = repo.originMain();
            if (tip == null)
                throw new Finish(Ui.Tone.BAD, "The shared world isn't set up yet",
                        "The GitHub repo is empty. Run the 'init-world' command once to create the world.");
            repo.requireIntact(tip);
            LockInfo l = readLock(tip);
            pack = Pack.read(repo, tip);
            Decider.Decision d = Decider.decide(l, cfg.machineId, clock.now(), th, Version.PROTOCOL, Version.TOOL,
                    pack.toolMinVersion(), () -> Net.tcpProbe(l.joinAddress, Duration.ofSeconds(3)));
            log.info("decide: " + d.kind() + " lock=" + l + " age=" + d.age());
            String who = l.holderName.isBlank() ? "Your friend" : l.holderName;
            switch (d.kind()) {
                case HOST -> { if (host(tip, l, false)) return; }
                case RECOVER_SELF -> {
                    lock.adoptOrphan(tip, l);
                    RecoveryResult r = askContinueOrDiscard(l.since);
                    if (r != RecoveryResult.PROCEED) { resume(false); return; }
                }
                case JOIN -> { join(tip, l); return; }
                case PROBE_FAILED -> {
                    int c = ui.choose("Can't reach " + who + "'s server",
                            who + " is hosting (last seen " + Times.human(d.age()) + " ago), but their server isn't answering yet. "
                                    + "It may still be starting, or Tailscale may be off on one of the computers.",
                            List.of("Try again", "Cancel"), 0);
                    if (c != 0) throw new Finish(Ui.Tone.NEUTRAL, "Cancelled", "Nothing was changed.");
                    sleepQuietly(Duration.ofSeconds(3));
                }
                case WAIT_SAVING -> {
                    stage = Stage.WAITING;
                    ui.status(who + " is saving the world…", "Play continues automatically as soon as it's uploaded.");
                    sleepQuietly(Duration.ofSeconds(10));
                }
                case TAKEOVER -> {
                    boolean offline = d.staleness() == Staleness.OFFLINE;
                    String msg = who + " started hosting " + Times.localDayHm(l.since) + ", but their computer hasn't checked in for "
                            + Times.human(d.age()) + (offline ? " — it's probably switched off or lost power." : ".")
                            + "\n\nTake over: you host, starting from the last saved world. Anything " + who
                            + " did in that session stays only on their computer (as a backup), so it would be lost from the shared world."
                            + "\n\nJoin anyway: try to connect to " + who + "'s server.";
                    int c = ui.choose(offline ? who + " seems to be offline" : who + " isn't responding",
                            msg, List.of("Take over", "Join anyway", "Cancel"), offline ? 0 : 2);
                    if (c == 0) { if (host(tip, l, true)) return; }
                    else if (c == 1) { join(tip, l); return; }
                    else throw new Finish(Ui.Tone.NEUTRAL, "Cancelled", "Nothing was changed.");
                }
                case UPDATE_TOOL -> throw new Finish(Ui.Tone.BAD, "Please update the Play tool",
                        "The world was saved by a newer version of the tool. Close this window and press Play again "
                                + "(it updates itself when online). This version: " + Version.TOOL + ".");
            }
        }
    }

    // ------------------------------------------------------------------ host

    /** Returns false if someone else got the lock first (caller re-decides). */
    private boolean host(String tip, LockInfo observed, boolean takeover) throws Exception {
        stage = Stage.ACQUIRING;
        ui.status(takeover ? "Taking over the world…" : "Reserving the world for you…", "");
        if (!Net.portFree(cfg.serverPort))
            throw new Finish(Ui.Tone.BAD, "Port " + cfg.serverPort + " is already in use",
                    "Another Minecraft server seems to be running on this computer. Close it and press Play again.");
        if (repo.head() != null && repo.hasLocalChanges()) {
            String name = backupWorkingTree("before-host");
            log.warn("unexpected local changes before hosting; backed up as " + name);
        }
        repo.resetHardClean(tip);
        modsToApply = planServerMods();
        String joinAddress = !cfg.joinAddressOverride.isBlank() ? cfg.joinAddressOverride
                : Net.tailscaleIPv4().map(ip -> ip + ":" + cfg.serverPort).orElse("");
        if (joinAddress.isEmpty())
            ui.banner("Tailscale isn't connected on this computer, so your friend can't join this session.");
        PushOutcome o = lock.acquire(tip, observed, takeover, joinAddress);
        log.info("acquire: " + o.kind() + " " + o.detail());
        switch (o.kind()) {
            case APPLIED -> { }
            case LOST -> { return false; }
            case NOT_APPLIED, UNKNOWN -> throw new Finish(Ui.Tone.BAD, "Couldn't reserve the world",
                    "GitHub couldn't be reached to reserve the world. Check your internet connection and press Play again."
                            + (o.kind() == PushOutcome.Kind.UNKNOWN ? " (The next Play will double-check what happened.)" : ""));
        }
        startHeartbeats();
        runSession(false);
        return true;
    }

    /** Prepare, start (or re-attach to) the server, host until done, then stop and publish. */
    private void runSession(boolean reattach) throws Exception {
        stage = Stage.PREPARING;
        Journal j = lock.journal();
        String tip = j.lastPushed;
        pack = Pack.read(repo, tip);
        Path serverDir = cfg.serverDir();
        if (reattach) {
            rconPort = j.rconPort;
            rconPassword = j.rconPassword;
            server = ServerProcess.attach(j.serverPid, spec(List.of()), log, line -> ui.log("[server] " + line));
            sleepBlocker = SleepBlocker.start(server.pid(), log);
            ui.status("Back in your session", "The server was still running; carrying on.");
        } else {
            List<String> command;
            try {
                command = prepare(serverDir);
                ui.status("Starting the server…", firstRun(serverDir)
                        ? "First time on this computer: downloading Minecraft server files. This can take a few minutes."
                        : "This usually takes under a minute.");
                server = ServerProcess.start(spec(command), log, line -> ui.log("[server] " + line));
            } catch (Finish f) {
                throw f;
            } catch (Exception e) {
                log.error("could not start the session", e);
                releaseUnchanged();
                throw e;
            }
            lock.recordServer(server.pid(), rconPort, rconPassword);
            sleepBlocker = SleepBlocker.start(server.pid(), log);
            ServerProcess.Ready r = server.awaitReady(cfg.readyTimeout, () -> stopRequested.get() || lockLost);
            log.info("server ready: " + r);
            if (r != ServerProcess.Ready.READY) { serverFailedToStart(r); return; }
            whitelistIfNeeded();
            launchClient();
        }
        hostLoop();
        if (lockLost) { handleLostWhileHosting(); return; }
        stopAndPublish();
    }

    private ServerProcess.Spec spec(List<String> command) {
        return new ServerProcess.Spec(command, cfg.serverDir(), cfg.logsDir().resolve("server-console.log"),
                rconPort, rconPassword);
    }

    private boolean firstRun(Path serverDir) {
        return cfg.serverCommandOverride.isEmpty() && !Files.isDirectory(serverDir.resolve("libraries"));
    }

    private List<String> prepare(Path serverDir) throws Exception {
        ui.status("Preparing…", "Copying mods and settings.");
        Files.createDirectories(serverDir);
        Path packMods = cfg.packModsDir();
        if (modsToApply != null) {
            try {
                mods.applyTo(modsToApply.changes, modsToApply.autoRemoved, packMods);
                log.info("server mod changes applied: " + modsToApply.lines);
            } catch (ServerMods.ChangedMeanwhileException e) {
                log.warn("server mods folder changed after the check: " + e.getMessage());
                releaseUnchanged();
                throw new Finish(Ui.Tone.NEUTRAL, "Nothing was changed",
                        "Your Server mods folder changed (" + e.getMessage() + ") while Play was starting. "
                                + "Press Play again to see the new changes.");
            }
        }
        ModMirror.mirrorExact(packMods, serverDir.resolve("mods"), pack.serverExclude());

        Prism prism = prism();
        if (prism.configured()) {
            for (String p : prism.versionProblems(pack.mcVersion(), pack.fabricLoader())) ui.banner(p);
        } else {
            log.warn("Prism not configured: " + prism.whatIsMissing());
        }

        rconPassword = ServerFiles.randomPassword();
        rconPort = Net.portFree(cfg.rconPort) ? cfg.rconPort : Net.freePort();
        ServerFiles.writeServerProperties(serverDir, cfg.serverPort, rconPort, rconPassword);
        if (!cfg.eulaAccepted) {
            if (!ui.confirmEula()) {
                ui.status("Releasing the world…", "");
                publishWithRetries(true);
                throw new Finish(Ui.Tone.NEUTRAL, "Not started",
                        "The Minecraft EULA must be accepted to run a server. Nothing was changed.");
            }
            cfg.eulaAccepted = true;
            cfg.saveLocal();
        }
        ServerFiles.writeEula(serverDir);

        if (!cfg.serverCommandOverride.isEmpty()) return cfg.serverCommandOverride;
        if (!Files.isRegularFile(serverDir.resolve("fabric-server-launch.jar"))) {
            releaseUnchanged();
            throw new Finish(Ui.Tone.BAD, "The world is missing its server launcher",
                    "server/fabric-server-launch.jar is not in the world repo. Re-run init-world or add it. "
                            + "The world was released, unchanged.");
        }
        return List.of(Os.currentJava(), "-Xmx" + cfg.serverXmx, "-Dstdout.encoding=UTF-8",
                "-jar", "fabric-server-launch.jar", "nogui");
    }

    // ------------------------------------------------------------------ server mods folder (DESIGN.md §3.1)

    /**
     * Before reserving the world: sync the Server mods folder with the shared list just checked out and, if the
     * player changed it, check the changes and ask. Returns the plan to apply once the lock is ours, or null.
     */
    private ModPlan planServerMods() throws Exception {
        ModPlan plan;
        try {
            List<ServerMods.Change> pending = mods.refresh(cfg.packModsDir());
            if (pending.isEmpty()) return null;
            plan = ModPlan.build(cfg.packModsDir(), mods.folder(), pending, pack.mcVersion(), pack.fabricLoader(),
                    cfg.maxFileBytes);
        } catch (IOException e) {
            log.warn("could not read the Server mods folder: " + e);
            ui.banner("Couldn't read your Server mods folder (" + e.getMessage() + "), so mod changes were skipped this time.");
            return null;
        } finally {
            ui.serverModsChanged();
        }
        log.info("server mod changes: " + plan.lines + " problems=" + plan.problems + " warnings=" + plan.warnings);
        if (plan.hasProblems()) {
            int c = ui.choose("Some server mods can't be added", plan.problemText(), List.of("Play without them", "Cancel"), 0);
            if (c != 0) throw new Finish(Ui.Tone.NEUTRAL, "Nothing was changed",
                    "Fix the files in your Server mods folder, then press Play again.");
            return null;
        }
        int c = ui.choose("Server mod changes", plan.summary(), List.of("Apply and play", "Play without them", "Cancel"), 0);
        if (c == 0) return plan;
        if (c == 1) return null;
        throw new Finish(Ui.Tone.NEUTRAL, "Nothing was changed",
                "Your Server mods folder is as you left it. Press Play when you're ready.");
    }

    /** Sync the Server mods folder with the world copy's shared list. Returns how many changes are still waiting. */
    private int refreshServerMods() {
        try {
            return mods.refresh(cfg.packModsDir()).size();
        } catch (IOException e) {
            log.warn("could not sync the Server mods folder: " + e);
            return 0;
        } finally {
            ui.serverModsChanged();
        }
    }

    private static String waitingNote(int changes) {
        return changes <= 0 ? "" : "\n\n" + changes + (changes == 1 ? " change" : " changes")
                + " in your Server mods folder will be added the next time you host.";
    }

    private void serverFailedToStart(ServerProcess.Ready r) throws Exception {
        List<String> tail = server.recentLog();
        String last = String.join("\n", tail.subList(Math.max(0, tail.size() - 15), tail.size()));
        if (server.alive()) server.stop(Duration.ofSeconds(5), Duration.ofMinutes(2));
        stopHeartbeats();
        if (r == ServerProcess.Ready.CANCELLED && !lockLost) {
            ui.status("Releasing the world…", "");
            publishWithRetries(true);
            throw new Finish(Ui.Tone.NEUTRAL, "Stopped", "The server was stopped before it finished starting. Nothing was changed.");
        }
        if (lockLost) { handleLostWhileHosting(); return; }
        ui.status("Releasing the world…", "The server didn't start, so nothing was changed.");
        publishWithRetries(true);
        String why = switch (r) {
            case BIND_FAILED -> "Its network port is already in use.";
            case TIMEOUT -> "It took too long to start.";
            default -> "It stopped while starting (often a mod problem).";
        };
        String modsNote = modsToApply == null ? "" : "\n\nThis session was changing the server mods ("
                + String.join("; ", modsToApply.lines) + "), which is the likely cause. Those changes are still in your "
                + "Server mods folder: undo or fix the one causing trouble there, then press Play again.";
        throw new Finish(Ui.Tone.BAD, "The server didn't start",
                why + " The world was released, unchanged." + modsNote + "\n\nLast lines:\n" + last);
    }

    /** Add every player listed in pack.properties who isn't on the whitelist yet (e.g. a friend added later). */
    private void whitelistIfNeeded() {
        java.util.Set<String> have = ServerFiles.whitelistedNames(cfg.serverDir());
        for (String name : pack.players()) {
            if (have.contains(name.toLowerCase(java.util.Locale.ROOT))) continue;
            try {
                log.info("whitelist add " + name + ": " + server.rcon("whitelist add " + name).strip());
            } catch (IOException e) {
                log.warn("whitelist add " + name + " failed: " + e.getMessage());
            }
        }
    }

    private void launchClient() {
        Prism prism = prism();
        if (!prism.configured()) {
            ui.log("Open Minecraft yourself and join: localhost:" + cfg.serverPort + "  (" + prism.whatIsMissing() + ")");
            return;
        }
        try {
            prism.launch("127.0.0.1:" + cfg.serverPort);
        } catch (IOException e) {
            log.warn("could not start Prism: " + e.getMessage());
            ui.banner("Couldn't open Minecraft automatically. Open Prism and join localhost:" + cfg.serverPort);
        }
    }

    // ------------------------------------------------------------------ hosting loop

    private void hostLoop() {
        stage = Stage.HOSTING;
        ui.status("Hosting", "Have fun! The server stops and saves by itself when everyone has left.");
        long readyMono = clock.monoNanos();
        long lastNonEmpty = -1;
        boolean everJoined = false;
        long nextPoll = readyMono;   // nanoTime may be negative: never compare against 0
        boolean listUnreadable = false;
        List<String> players = List.of();
        while (true) {
            if (lockLost) return;
            if (!server.alive()) { log.warn("server process exited on its own"); return; }
            if (stopRequested.get()) { log.info("stop requested by player"); return; }
            long now = clock.monoNanos();
            if (openMinecraft.getAndSet(false)) launchClient();
            if (keepRunning.getAndSet(false)) {   // restart whichever countdown is running
                if (everJoined) lastNonEmpty = now; else readyMono = now;
            }
            if (now >= nextPoll) {
                try {
                    ServerLog.Players p = server.players();
                    if (p != null) {
                        players = p.names().isEmpty() && p.online() > 0 ? List.of(p.online() + " players") : p.names();
                    } else if (!listUnreadable) {
                        // Unknown reply format: never auto-stop on a guess (people might be playing).
                        listUnreadable = true;
                        log.warn("cannot parse the server's player list; auto-stop disabled for this session");
                        ui.banner("Can't read who is online, so the server won't stop by itself. "
                                + "Press 'Stop & save now' when everyone is done.");
                    }
                } catch (IOException e) {
                    log.warn("player list failed: " + e.getMessage());
                }
                nextPoll = now + cfg.playerPoll.toNanos();
            }
            if (!players.isEmpty()) { everJoined = true; lastNonEmpty = now; }
            String countdown = "";
            if (players.isEmpty() && !listUnreadable) {
                long elapsed = everJoined ? now - lastNonEmpty : now - readyMono;
                Duration limit = everJoined ? cfg.autoStop : cfg.firstJoinGrace;
                Duration remaining = limit.minusNanos(elapsed);
                if (remaining.isNegative() || remaining.isZero()) { log.info("auto-stop: nobody playing"); return; }
                countdown = "Nobody is playing — the server will stop and save in " + Times.human(remaining.plusSeconds(1)) + ".";
            }
            LockInfo cur = lock.currentLock();
            ui.hosting(new Ui.HostingView(players, cur == null ? "" : cur.joinAddress, countdown));
            sleepQuietly(Duration.ofMillis(500));
        }
    }

    private void stopAndPublish() throws Exception {
        stage = Stage.STOPPING;
        ui.hosting(null);
        ui.status("Stopping the server and saving…", "Don't turn off the computer yet.");
        ServerProcess.StopResult sr = server.stop(cfg.killAfterSaved, Duration.ofMinutes(10));
        log.info("server stop: " + sr);
        if (sleepBlocker != null) { sleepBlocker.close(); sleepBlocker = null; }
        if (lockLost) { handleLostWhileHosting(); return; }
        stopHeartbeats();
        lock.setPhase(Journal.Phase.STOPPING);
        boolean discard = false;
        if (sr == ServerProcess.StopResult.CRASHED) {
            String reports = server.newCrashReports().stream().map(Path::toString).reduce((a, b) -> a + "\n" + b).orElse("(none)");
            int c = ui.choose("The server crashed",
                    "Minecraft's server crashed. Crash report:\n" + reports
                            + "\n\nSave the world as it is now? (The previous save always stays in the history.)",
                    List.of("Save it", "Discard this session"), 0);
            discard = c == 1;
        }
        if (!discard) {
            List<String> big = repo.filesLargerThan(cfg.maxFileBytes);
            if (!big.isEmpty())
                throw new Finish(Ui.Tone.BAD, "Can't upload: some files are too big for GitHub",
                        "These files are over " + (cfg.maxFileBytes >> 20) + " MB:\n" + String.join("\n", big)
                                + "\n\nThe world is safe on this computer and still reserved for you. Usually a mod cache causes this; "
                                + "add it to the world repo's .gitignore, then press Play again.");
        }
        publishWithRetries(discard);
        int waiting = refreshServerMods();
        throw new Finish(Ui.Tone.GOOD, "✅ Saved to GitHub — safe to leave",
                "The world is uploaded and free for your friend. You can close this window and turn off the computer."
                        + waitingNote(waiting));
    }

    /** Release the lock without changing the world (used when a session fails before the server ran). */
    private void releaseUnchanged() {
        if (!lock.inSession()) return;
        try {
            ui.status("Releasing the world…", "Nothing was changed.");
            publishWithRetries(true);
        } catch (Finish f) {
            throw f;
        } catch (Exception e) {
            log.error("could not release the world", e);
        }
    }

    /** Publish (or discard-and-release) until GitHub confirms, or the player chooses to leave anyway. */
    private void publishWithRetries(boolean discard) throws Exception {
        stage = Stage.PUBLISHING;
        stopHeartbeats();   // never race a heartbeat against the final push
        try {
            PushOutcome hb = lock.heartbeat(LockInfo.State.SAVING);
            log.info("saving heartbeat: " + hb.kind());
            if (hb.kind() == PushOutcome.Kind.LOST) { lockLostTo = remoteHolder(hb.remote()); handleLostAfterStop(); }
        } catch (GitException e) {
            log.warn("saving heartbeat failed: " + e.getMessage());
        }
        if (!discard) ui.status("Uploading the world to GitHub…", "Don't turn off the computer or pull the key card yet.");
        int attempt = 0;
        long[] backoff = {5, 10, 20, 30, 60};
        boolean first = true;
        while (true) {
            PushOutcome o = (discard && first) ? lock.discardAndRelease() : lock.publish();
            first = false;
            log.info("publish: " + o.kind() + " " + o.detail());
            switch (o.kind()) {
                case APPLIED -> { ui.uploadPending(false); ui.banner(null); return; }
                case LOST -> { lockLostTo = remoteHolder(o.remote()); handleLostAfterStop(); return; }
                case NOT_APPLIED, UNKNOWN -> {
                    attempt++;
                    ui.uploadPending(true);
                    ui.status("⚠ Not uploaded yet — don't leave",
                            "Can't reach GitHub right now (attempt " + attempt + "). Retrying automatically.\n\n"
                                    + "If you really must go, press 'Leave anyway': the world stays safe on this computer and "
                                    + "uploads the next time you press Play — but your friend can't play this session's "
                                    + "progress until then.");
                    long wait = backoff[Math.min(attempt - 1, backoff.length - 1)];
                    long until = System.nanoTime() + wait * 1_000_000_000L;
                    while (System.nanoTime() < until) {
                        if (leaveAnyway.get())
                            throw new Finish(Ui.Tone.WARN, "Not uploaded — saved on this computer only",
                                    "The world is safe here and will upload the next time you press Play on this computer. "
                                            + "Until then your friend will see you as still hosting.");
                        sleepQuietly(Duration.ofMillis(250));
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ lock lost

    private void handleLostWhileHosting() throws Exception {
        log.warn("lock lost while hosting");
        ui.hosting(null);
        ui.status("Your friend took over the world", "Stopping your server and keeping your session as a backup…");
        stopHeartbeats();
        if (server != null && server.alive()) server.stop(cfg.killAfterSaved, Duration.ofMinutes(10));
        handleLostAfterStop();
    }

    private void handleLostAfterStop() throws Exception {
        String remoteTip;
        try { repo.fetch(); remoteTip = repo.originMain(); } catch (GitException e) { remoteTip = null; }
        String name = handleLost(remoteTip, remoteTip == null ? null : readLock(remoteTip));
        throw new Finish(Ui.Tone.WARN, "Your friend took over the world",
                (lockLostTo.isBlank() ? "Someone" : lockLostTo) + " started hosting while this computer couldn't reach GitHub "
                        + "(or was asleep). Their version is now the shared world. Your session is kept on this computer as "
                        + "backup '" + name + "'.");
    }

    /** Keep our session as a local backup branch, then make the working tree match GitHub. Returns the branch name. */
    private String handleLost(String remoteTip, LockInfo remoteLock) throws Exception {
        Journal j = lock.journal();
        String commit;
        if (j != null && !j.finalSha.isEmpty() && repo.hasObject(j.finalSha)) {
            commit = j.finalSha;
        } else {
            commit = repo.snapshotWorkingTree(repo.head(), "Backup of interrupted session", clock.now());
        }
        String name = backupName(j == null ? "session" : j.sessionId);
        repo.updateRef("refs/heads/" + name, commit);
        log.warn("lost lock to " + remoteLock + "; kept backup " + name);
        if (remoteTip != null) repo.resetHardClean(remoteTip);
        lock.clearSession();
        return name;
    }

    private String backupWorkingTree(String label) throws Exception {
        String commit = repo.snapshotWorkingTree(repo.head(), "Backup of unpublished changes", clock.now());
        String name = backupName(label);
        repo.updateRef("refs/heads/" + name, commit);
        return name;
    }

    private String backupName(String label) {
        String ts = Times.iso(clock.now()).replace(":", "").replace("-", "");
        String shortLabel = label.length() > 8 ? label.substring(0, 8) : label;
        return "backup/" + ts + "-" + shortLabel;
    }

    private String remoteHolder(String remoteSha) {
        if (remoteSha == null) return "";
        try { repo.fetch(); } catch (GitException ignored) { }
        LockInfo l = repo.hasObject(remoteSha) ? readLock(remoteSha) : null;
        return l == null ? "" : l.holderName;
    }

    // ------------------------------------------------------------------ join

    private void join(String tip, LockInfo l) throws Exception {
        String who = l.holderName.isBlank() ? "your friend" : l.holderName;
        repo.resetHardClean(tip);
        String note = waitingNote(refreshServerMods());   // the folder shows what the host's server runs
        Prism prism = prism();
        if (!prism.configured())
            throw new Finish(Ui.Tone.NEUTRAL, who + " is hosting right now",
                    "Open Minecraft and join this server address:\n\n" + l.joinAddress + note);
        for (String p : prism.versionProblems(pack.mcVersion(), pack.fabricLoader())) ui.banner(p);
        prism.launch(l.joinAddress);
        throw new Finish(Ui.Tone.GOOD, "Joining " + who + "'s world",
                "Minecraft is starting and will connect to " + who + "'s server (" + l.joinAddress
                        + "). You can close this window." + note);
    }

    // ------------------------------------------------------------------ heartbeats (DESIGN.md §4.5)

    private void startHeartbeats() {
        if (heartbeats != null) return;
        lastHeartbeatOkMono = clock.monoNanos();
        lastHeartbeatOkWall = clock.now();
        lastBeatWall = clock.now();
        heartbeats = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "heartbeat");
            t.setDaemon(true);
            return t;
        });
        long ms = cfg.heartbeat.toMillis();
        heartbeats.scheduleWithFixedDelay(this::beat, ms, ms, TimeUnit.MILLISECONDS);
    }

    private void beat() {
        if (lockLost || !lock.inSession()) return;
        Instant wall = clock.now();
        Duration gap = Duration.between(lastBeatWall, wall);
        lastBeatWall = wall;
        if (gap.compareTo(cfg.heartbeat.multipliedBy(3)) > 0)
            log.warn("heartbeat gap of " + Times.human(gap) + " (computer asleep or frozen?)");
        try {
            PushOutcome o = lock.heartbeat(LockInfo.State.HOSTING);
            switch (o.kind()) {
                case APPLIED -> {
                    lastHeartbeatOkMono = clock.monoNanos();
                    lastHeartbeatOkWall = wall;
                    if (offlineBannerShown) { offlineBannerShown = false; ui.banner(null); }
                }
                case LOST -> {
                    lockLostTo = remoteHolder(o.remote());
                    lockLost = true;
                }
                case NOT_APPLIED, UNKNOWN -> offlineWarning(wall);
            }
        } catch (Exception e) {
            log.warn("heartbeat failed: " + e.getMessage());
            offlineWarning(wall);
        }
    }

    private void offlineWarning(Instant wall) {
        offlineBannerShown = true;
        Duration out = Duration.between(lastHeartbeatOkWall, wall);
        if (out.compareTo(cfg.selfFenceAfter) >= 0)
            ui.banner("⚠ This computer hasn't reached GitHub for " + Times.human(out) + ". Your friend may think you're "
                    + "offline and take over — anything after " + Times.localHm(lastHeartbeatOkWall)
                    + " could end up only as a backup. Check your internet connection.");
        else
            ui.banner("Can't reach GitHub right now — retrying. (Playing is fine.)");
    }

    private void stopHeartbeats() {
        ScheduledExecutorService h = heartbeats;
        if (h == null) return;
        heartbeats = null;
        h.shutdown();   // let a heartbeat that is mid-push finish (interrupting it would kill git)
        try { h.awaitTermination(3, TimeUnit.MINUTES); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    // ------------------------------------------------------------------ helpers

    private LockInfo readLock(String commit) {
        return LockInfo.parse(repo.readFile(commit, WorldRepo.LOCK_FILE));
    }

    private Prism prism() { return new Prism(cfg.prismExe, cfg.prismDataDir, cfg.prismInstance); }

    private void sleepQuietly(Duration d) {
        long until = System.nanoTime() + d.toNanos();
        while (System.nanoTime() < until) {
            if (cancelRequested.get() && (stage == Stage.DECIDING || stage == Stage.WAITING)) return;
            try { Thread.sleep(Math.min(200, Math.max(1, (until - System.nanoTime()) / 1_000_000))); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private String detailFor(GitException e) {
        return e.getMessage() + "\n\nYour world on GitHub is unchanged unless this screen said it was saved.";
    }
}
