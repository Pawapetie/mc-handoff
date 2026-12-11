package handoff.app;

import handoff.core.Config;
import handoff.core.Version;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.ui.PlayWindow;
import handoff.util.Clock;
import handoff.util.Log;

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
 *   status               print who holds the world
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
            case "status" -> status(cfg);
            default -> { System.err.println("unknown command: " + cmd); System.exit(2); }
        }
    }

    private static void play(Config cfg, Log log) {
        if (!InstanceLock.acquire(cfg.stateDir)) {
            JOptionPane.showMessageDialog(null, "Play is already running on this computer.", "Play",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        PlayWindow window = new PlayWindow();
        PlayController controller = new PlayController(cfg, window, Clock.SYSTEM, log);
        window.bind(controller);
        log.addListener(window::log);
        Runtime.getRuntime().addShutdownHook(new Thread(controller::emergencyStop, "shutdown-hook"));
        Thread t = new Thread(controller, "play-controller");
        t.start();
    }

    private static void status(Config cfg) throws Exception {
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (!repo.exists()) { System.out.println("No local copy of the world yet."); return; }
        repo.fetch();
        String tip = repo.originMain();
        System.out.println("main: " + tip);
        System.out.println(LockInfo.parse(repo.readFile(tip, WorldRepo.LOCK_FILE)).serialize());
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
