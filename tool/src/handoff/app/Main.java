package handoff.app;

import handoff.core.Config;
import handoff.core.Version;
import handoff.core.WorldSize;
import handoff.git.WorldRepo;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.ui.PlayWindow;
import handoff.util.Clock;
import handoff.util.Log;
import handoff.util.Times;

import javax.swing.JOptionPane;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;

/**
 * Entry point.
 * <pre>
 *   play                 (default) open the Play window
 *   init-world [opts]    one-time: seed an empty GitHub repo with a new world
 *   add-player NAME      add a Minecraft username to the world's player list (world must be free)
 *   snapshot             keep the latest saved world as a file in ~/MinecraftHandoff/snapshots
 *   restore [TARGET] [--yes]   list save points and snapshots, or put one back (world must be free)
 *   status               print who holds the world, its size and its save points
 *   --version
 * </pre>
 * System properties: -Dhandoff.dataDir=..., -Dhandoff.toolRoot=... (dev/testing).
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "play";
        if (cmd.equals("--version")) { System.out.println("mc-handoff " + Version.TOOL + " (protocol " + Version.PROTOCOL + ")"); return; }
        Path toolRoot = toolRoot();
        Config cfg = Config.load(toolRoot, Config.defaultDataDir());
        Log log = new Log(cfg.logsDir().resolve("tool-" + LocalDate.now() + ".log"));
        log.info("mc-handoff " + Version.TOOL + " " + cmd + " | java " + Runtime.version() + " | " + System.getProperty("os.name")
                + " | data " + cfg.dataDir);
        switch (cmd) {
            case "play" -> play(cfg, log);
            case "init-world" -> InitWorld.run(cfg, Arrays.copyOfRange(args, 1, args.length), log);
            case "add-player" -> System.exit(addPlayer(cfg, Arrays.copyOfRange(args, 1, args.length), log));
            case "snapshot" -> System.exit(snapshot(cfg, log));
            case "restore" -> System.exit(restore(cfg, Arrays.copyOfRange(args, 1, args.length), log));
            case "status" -> status(cfg);
            default -> { System.err.println("unknown command: " + cmd); System.exit(2); }
        }
    }

    private static int addPlayer(Config cfg, String[] args, Log log) {
        if (args.length != 1) {
            System.err.println("usage: add-player <Minecraft username>");
            return 2;
        }
        // Same rule as Play: one tool process per computer at a time, so world-repo git calls never overlap.
        if (!InstanceLock.acquire(cfg.stateDir)) {
            System.err.println("Play is running on this computer. Close it first, then try again.");
            return 1;
        }
        try {
            AddPlayer.Outcome o = AddPlayer.run(cfg, args[0], log);
            log.info("add-player " + args[0] + ": " + o.result());
            (AddPlayer.exitCode(o.result()) == 0 ? System.out : System.err).println(o.message());
            return AddPlayer.exitCode(o.result());
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            return 2;
        } catch (Exception e) {
            log.error("add-player failed", e);
            System.err.println("Couldn't add the player: " + e.getMessage());
            return 1;
        }
    }

    private static int snapshot(Config cfg, Log log) {
        if (!InstanceLock.acquire(cfg.stateDir)) {
            System.err.println("Play is running on this computer. Close it first, then try again.");
            return 1;
        }
        try {
            Snapshot.Outcome o = Snapshot.run(cfg, log);
            log.info("snapshot: " + o.result());
            boolean ok = o.result() == Snapshot.Result.SAVED || o.result() == Snapshot.Result.ALREADY_SAVED;
            (ok ? System.out : System.err).println(o.message());
            return ok ? 0 : 1;
        } catch (Exception e) {
            log.error("snapshot failed", e);
            System.err.println("Couldn't take a snapshot: " + e.getMessage());
            return 1;
        }
    }

    private static int restore(Config cfg, String[] args, Log log) {
        boolean yes = false;
        String target = null;
        for (String a : args) {
            if (a.equals("--yes")) yes = true;
            else if (target == null) target = a;
            else { System.err.println("usage: restore [<save point or snapshot file>] [--yes]"); return 2; }
        }
        if (!InstanceLock.acquire(cfg.stateDir)) {
            System.err.println("Play is running on this computer. Close it first, then try again.");
            return 1;
        }
        try {
            Restore.Outcome o = Restore.run(cfg, target, yes, log);
            log.info("restore " + target + (yes ? " --yes" : "") + ": " + o.result());
            boolean ok = switch (o.result()) {
                case LISTED, DRY_RUN, RESTORED, ALREADY_RESTORED -> true;
                default -> false;
            };
            (ok ? System.out : System.err).println(o.message());
            return ok ? 0 : 1;
        } catch (Exception e) {
            log.error("restore failed", e);
            System.err.println("Couldn't restore: " + e.getMessage());
            return 1;
        }
    }

    private static void play(Config cfg, Log log) {
        if (!InstanceLock.acquire(cfg.stateDir)) {
            JOptionPane.showMessageDialog(null, "Play is already running on this computer.", "Play",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // The window opens on a start screen; each press of Play runs a fresh controller (D-024).
        PlayWindow window = new PlayWindow(cfg);
        window.bind(() -> new PlayController(cfg, window, Clock.SYSTEM, log));
        log.addListener(window::log);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            PlayController c = window.controller();
            if (c != null) c.emergencyStop();
        }, "shutdown-hook"));
    }

    private static void status(Config cfg) throws Exception {
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (!repo.exists()) { System.out.println("No local copy of the world yet."); return; }
        System.out.println("world copy: " + cfg.worldDir + " (from " + repo.originUrl() + ")");
        if (!cfg.worldRepoUrl.isBlank() && !WorldRepo.sameRepoUrl(repo.originUrl(), cfg.worldRepoUrl))
            System.out.println("WARNING: Play is set up for " + cfg.worldRepoUrl + ", a different world. Play will refuse "
                    + "until that folder is renamed.");
        repo.fetch();
        String tip = repo.originMain();
        System.out.println("main: " + tip);
        if (tip == null) return;
        java.util.List<String> missing = repo.missingEssentials(tip);
        if (!missing.isEmpty()) {
            System.out.println("DAMAGED: this version of the world is missing " + String.join(", ", missing)
                    + ". Play and add-player refuse to use it until it is repaired.");
            return;
        }
        System.out.println(LockInfo.parse(repo.readFile(tip, WorldRepo.LOCK_FILE)).serialize());
        long bytes = repo.diskUsage(WorldRepo.ORIGIN_MAIN);
        if (bytes >= 0)
            System.out.println("size on GitHub: about " + WorldSize.size(bytes) + " (limit we aim for: "
                    + WorldSize.size(cfg.worldSizeWarnBytes) + ")");
        System.out.println("save points (newest first; history keeps " + cfg.historyKeep + "):");
        for (HistoryTrim.SavePoint p : HistoryTrim.savePointList(repo, tip))
            System.out.println("  " + p.sha().substring(0, 7) + "  " + Times.localDayHm(p.when()) + "  " + p.subject());
    }

    /** The tool repo root: -Dhandoff.toolRoot, else walk up from the jar/classes until config/shared.properties. */
    static Path toolRoot() throws URISyntaxException {
        String override = System.getProperty("handoff.toolRoot");
        if (override != null && !override.isBlank()) return Path.of(override);
        Path p = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath();
        for (Path cur = p; cur != null; cur = cur.getParent())
            if (Files.isRegularFile(cur.resolve("config").resolve("shared.properties"))) return cur;
        return p.getParent();
    }
}
