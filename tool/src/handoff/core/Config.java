package handoff.core;

import handoff.util.AtomicFile;
import handoff.util.Os;
import handoff.util.Props;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Configuration: shared settings from the tool repo (config/shared.properties) plus per-machine settings
 * (~/MinecraftHandoff/state/local.properties). Durations are held as Durations so tests can use seconds.
 */
public final class Config {
    // --- locations
    public Path toolRoot;
    public Path dataDir;
    public Path worldDir;
    public Path stateDir;

    // --- shared
    public String worldRepoUrl = "";
    public Duration heartbeat = Duration.ofSeconds(60);
    public Duration onlineMax = Duration.ofMinutes(3);
    public Duration offlineAfter = Duration.ofMinutes(15);
    public Duration selfFenceAfter = Duration.ofMinutes(10);
    public Duration autoStop = Duration.ofMinutes(5);
    public Duration firstJoinGrace = Duration.ofMinutes(20);
    public Duration killAfterSaved = Duration.ofSeconds(30);
    public Duration playerPoll = Duration.ofSeconds(30);
    public Duration readyTimeout = Duration.ofMinutes(30);
    public int serverPort = 25565;
    public int rconPort = 25575;
    public long maxFileBytes = 95L * 1024 * 1024;
    /** Save points kept in the world's history on GitHub (DESIGN.md §4.6); 0 switches trimming off. */
    public int historyKeep = 5;
    /** Above this, the world's size on GitHub is shown as a warning (D-033). */
    public long worldSizeWarnBytes = 1024L * 1024 * 1024;
    /** The snapshots folder may hold this much before `snapshot` warns (D-031). */
    public long snapshotBudgetBytes = 10L * 1024 * 1024 * 1024;
    /** Local copy clean-up (DESIGN.md §5.2 step 1) runs when this much is loose or no longer referenced. */
    public long tidyAfterBytes = 100L * 1024 * 1024;

    // --- local (per machine)
    public String machineId = "";
    public String machineName = "";
    public String gitExe = Os.isMac() ? "/usr/bin/git" : "git";
    public String serverXmx = "4G";
    public String prismExe = "";
    public String prismDataDir = "";
    public String prismInstance = "";
    public boolean eulaAccepted = false;
    /** Optional fixed address others use to join this computer (e.g. a Tailscale MagicDNS name:port). */
    public String joinAddressOverride = "";
    /** Dev/test only: replaces the real server command ("|"-separated). */
    public List<String> serverCommandOverride = List.of();
    /** Show the world's size on GitHub on the start screen (only on the computers of whoever looks after it, D-033). */
    public boolean showStorage = false;

    public static Config load(Path toolRoot, Path dataDir) throws IOException {
        Config c = new Config();
        c.toolRoot = toolRoot;
        c.dataDir = dataDir;
        c.worldDir = dataDir.resolve("world");
        c.stateDir = dataDir.resolve("state");
        Files.createDirectories(c.stateDir);

        // Shared settings come from the tool repo; this machine's local.properties may override any of them
        // (used for testing, e.g. a test world repo or shorter timeouts on the dev laptop).
        Props shared = Props.load(toolRoot.resolve("config").resolve("shared.properties"));
        Props localForOverrides = Props.load(c.stateDir.resolve("local.properties"));
        Props s = new Props();
        for (var e : shared.asMap().entrySet()) s.put(e.getKey(), e.getValue());
        for (var e : localForOverrides.asMap().entrySet())
            if (shared.has(e.getKey()) && !e.getValue().isBlank()) s.put(e.getKey(), e.getValue());
        c.worldRepoUrl = s.get("world_repo_url", "");
        c.heartbeat = Duration.ofSeconds(s.getInt("heartbeat_sec", 60));
        c.onlineMax = Duration.ofMinutes(s.getInt("online_max_min", 3));
        c.offlineAfter = Duration.ofMinutes(s.getInt("offline_after_min", 15));
        c.selfFenceAfter = Duration.ofMinutes(s.getInt("self_fence_after_min", 10));
        c.autoStop = Duration.ofMinutes(s.getInt("auto_stop_min", 5));
        c.firstJoinGrace = Duration.ofMinutes(s.getInt("first_join_grace_min", 20));
        c.serverPort = s.getInt("server_port", 25565);
        c.rconPort = s.getInt("rcon_port", 25575);
        c.killAfterSaved = Duration.ofSeconds(s.getInt("stop_kill_after_saved_sec", 30));
        c.maxFileBytes = s.getLong("max_file_mb", 95) * 1024 * 1024;
        c.historyKeep = s.getInt("history_keep_sessions", 5);
        c.worldSizeWarnBytes = s.getLong("world_size_warn_mb", 1024) * 1024 * 1024;
        c.snapshotBudgetBytes = s.getLong("snapshot_budget_gb", 10) * 1024 * 1024 * 1024;

        Path localFile = c.stateDir.resolve("local.properties");
        Props l = Props.load(localFile);
        c.machineId = l.get("machine_id", "");
        c.machineName = l.get("machine_name", "");
        c.gitExe = l.get("git_path", c.gitExe);
        c.serverXmx = l.get("server_xmx", c.serverXmx);
        c.prismExe = l.get("prism_exe", "");
        c.prismDataDir = l.get("prism_data_dir", defaultPrismDataDir());
        c.prismInstance = l.get("prism_instance", "");
        c.eulaAccepted = l.getBool("eula_accepted", false);
        c.joinAddressOverride = l.get("join_address", "");
        c.showStorage = l.getBool("show_storage", false);
        String override = l.get("server_command", "");
        if (!override.isBlank()) c.serverCommandOverride = List.of(override.split("\\|"));
        if (c.machineId.isBlank() || c.machineName.isBlank()) {
            if (c.machineId.isBlank()) c.machineId = UUID.randomUUID().toString();
            if (c.machineName.isBlank()) c.machineName = defaultMachineName();
            c.saveLocal();
        }
        return c;
    }

    public void saveLocal() throws IOException {
        Path localFile = stateDir.resolve("local.properties");
        Props l = Props.load(localFile);
        l.put("machine_id", machineId);
        l.put("machine_name", machineName);
        l.put("server_xmx", serverXmx);
        l.put("prism_exe", prismExe);
        l.put("prism_data_dir", prismDataDir);
        l.put("prism_instance", prismInstance);
        l.put("eula_accepted", eulaAccepted);
        AtomicFile.write(localFile, "# Per-machine settings for the Play tool\n" + l.serialize());
    }

    public Path journalFile() { return stateDir.resolve("session.journal"); }

    public Path logsDir() { return stateDir.resolve("logs"); }

    /** The last measured size of the world on GitHub ({@link WorldSize}). */
    public Path worldSizeFile() { return stateDir.resolve("world-size.properties"); }

    /** Where `snapshot` keeps its bundle files (D-031). */
    public Path snapshotsDir() { return dataDir.resolve("snapshots"); }

    public Path serverDir() { return worldDir.resolve("server"); }

    /** The shared server mod list in the world copy. */
    public Path packModsDir() { return worldDir.resolve("pack").resolve("mods"); }

    /** The player's "Server mods" folder (DESIGN.md §3.1), next to the world copy. */
    public Path serverModsDir() { return dataDir.resolve("server-mods"); }

    /** What the Server mods folder held after its last sync with the shared list. */
    public Path serverModsSnapshot() { return stateDir.resolve("server-mods.synced"); }

    /** The player's "Server settings" folder (DESIGN.md §3.2), next to the world copy. */
    public Path serverSettingsDir() { return dataDir.resolve("server-settings"); }

    /** What the Server settings folder held after its last sync with the world. */
    public Path serverSettingsSnapshot() { return stateDir.resolve("server-settings.synced"); }

    public String authorEmail() { return machineId + "@mc-handoff.local"; }

    /** Problems with where the data directory lives (OneDrive / iCloud would fight git over the files). */
    public List<String> dataDirProblems() {
        List<String> p = new ArrayList<>();
        String s = dataDir.toAbsolutePath().toString().toLowerCase(Locale.ROOT).replace('\\', '/');
        if (s.contains("onedrive")) p.add("The data folder is inside OneDrive (" + dataDir + "). OneDrive would fight git over the world files.");
        if (s.contains("mobile documents") || s.contains("icloud")) p.add("The data folder is inside iCloud Drive (" + dataDir + ").");
        if (Os.isMac() && (s.contains("/documents/") || s.contains("/desktop/")))
            p.add("On macOS the data folder must not be in Documents or Desktop (privacy prompts / iCloud sync).");
        return p;
    }

    static String defaultPrismDataDir() {
        String home = System.getProperty("user.home");
        if (Os.isWindows()) {
            String appdata = System.getenv("APPDATA");
            return Path.of(appdata == null ? home : appdata, "PrismLauncher").toString();
        }
        if (Os.isMac()) return Path.of(home, "Library", "Application Support", "PrismLauncher").toString();
        return Path.of(home, ".local", "share", "PrismLauncher").toString();
    }

    static String defaultMachineName() {
        String user = System.getProperty("user.name", "player");
        String host = System.getenv(Os.isWindows() ? "COMPUTERNAME" : "HOSTNAME");
        if (host == null || host.isBlank()) host = Os.isMac() ? "Mac" : "PC";
        return user + "'s " + host;
    }

    /** Default data dir: ~/MinecraftHandoff (overridable with -Dhandoff.dataDir for dev/tests). */
    public static Path defaultDataDir() {
        String override = System.getProperty("handoff.dataDir");
        if (override != null && !override.isBlank()) return Path.of(override);
        return Path.of(System.getProperty("user.home"), "MinecraftHandoff");
    }
}
