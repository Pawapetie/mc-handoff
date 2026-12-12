package handoff.settings;

import handoff.server.ServerFiles;
import handoff.sync.SyncedFolder;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * What applying the Server settings folder's pending changes would do (DESIGN.md §3.2), checked before anything is
 * changed. <b>Problems</b> stop the changes (a setting the tool manages, a value Minecraft can't read, a file too big
 * for GitHub); <b>warnings</b> are shown and the player decides.
 */
public final class SettingsPlan {
    public final List<SyncedFolder.Change> changes;
    public final List<String> lines = new ArrayList<>();
    public final List<String> problems = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    private SettingsPlan(List<SyncedFolder.Change> changes) { this.changes = List.copyOf(changes); }

    public boolean hasProblems() { return !problems.isEmpty(); }

    private static final Set<String> WORLDGEN = Set.of("level-seed", "level-type", "generator-settings",
            "generate-structures");

    /** Whole-number settings and their allowed range. */
    private static final Map<String, long[]> INTS = Map.ofEntries(
            Map.entry("view-distance", new long[]{2, 32}),
            Map.entry("simulation-distance", new long[]{2, 32}),
            Map.entry("max-players", new long[]{1, 1000}),
            Map.entry("spawn-protection", new long[]{0, 1_000_000}),
            Map.entry("op-permission-level", new long[]{0, 4}),
            Map.entry("function-permission-level", new long[]{1, 4}),
            Map.entry("entity-broadcast-range-percentage", new long[]{10, 1000}),
            Map.entry("player-idle-timeout", new long[]{0, 1_000_000}),
            Map.entry("max-world-size", new long[]{1, 29_999_984}),
            Map.entry("max-tick-time", new long[]{-1, Long.MAX_VALUE}),
            Map.entry("network-compression-threshold", new long[]{-1, 1_000_000}),
            Map.entry("rate-limit", new long[]{0, 1_000_000}),
            Map.entry("pause-when-empty-seconds", new long[]{0, 1_000_000}),
            Map.entry("max-chained-neighbor-updates", new long[]{-1, Long.MAX_VALUE}));

    private static final Set<String> BOOLEANS = Set.of("pvp", "allow-flight", "hardcore", "enable-command-block",
            "generate-structures", "force-gamemode", "allow-nether", "spawn-monsters", "enable-status",
            "hide-online-players", "enforce-secure-profile", "require-resource-pack", "accepts-transfers", "log-ips",
            "use-native-transport", "prevent-proxy-connections", "enable-query", "enable-jmx-monitoring",
            "broadcast-console-to-ops", "spawn-npcs", "spawn-animals");

    private static final Map<String, Set<String>> CHOICES = Map.of(
            "difficulty", Set.of("peaceful", "easy", "normal", "hard", "0", "1", "2", "3"),
            "gamemode", Set.of("survival", "creative", "adventure", "spectator", "0", "1", "2", "3"));

    /**
     * @param serverDir the world copy's {@code server/} folder (the shared settings now)
     * @param folder    the Server settings folder
     * @param changes   its pending changes
     */
    public static SettingsPlan build(Path serverDir, Path folder, List<SyncedFolder.Change> changes, int serverPort,
                                     long maxBytes) throws IOException {
        SettingsPlan plan = new SettingsPlan(changes);
        for (SyncedFolder.Change c : changes) {
            String name = c.file();
            Path local = folder.resolve(name.replace('/', java.io.File.separatorChar));
            if (c.kind() != SyncedFolder.Kind.REMOVE && Files.size(local) > maxBytes)
                plan.problems.add(name + " is " + (Files.size(local) >> 20) + " MB, but GitHub only takes files up to "
                        + (maxBytes >> 20) + " MB.");
            if (name.equals(ServerSettings.PROPERTIES)) {
                plan.properties(load(serverDir.resolve(ServerSettings.BASE_FILE)), load(local), serverPort);
                continue;
            }
            switch (c.kind()) {
                case ADD -> plan.lines.add("Add: " + name);
                case REPLACE -> plan.lines.add("Change: " + name);
                case REMOVE -> plan.lines.add("Remove: " + name + " (the mod writes a fresh one with its defaults)");
            }
        }
        return plan;
    }

    private void properties(Properties before, Properties after, int serverPort) {
        Map<String, String> managed = ServerFiles.managedSettings(serverPort);
        Set<String> keys = new TreeSet<>(before.stringPropertyNames());
        keys.addAll(after.stringPropertyNames());
        int shown = 0, problemsBefore = problems.size();
        for (String k : keys) {
            String a = before.getProperty(k), b = after.getProperty(k);
            if (a != null && a.equals(b)) continue;
            if (managed.containsKey(k)) {
                String fixed = managed.get(k);
                if (b == null || b.equals(fixed)) continue;   // no effect: the tool sets it anyway
                problems.add(k.equals("online-mode")
                        ? "online-mode can't be turned off: it checks that every player has a real Minecraft account."
                        : k + " is managed by the Play tool and can't be changed here"
                        + (fixed == null ? "." : " (it's always " + fixed + ")."));
                continue;
            }
            shown++;
            if (b == null) lines.add(k + ": removed (back to Minecraft's default)");
            else if (a == null) lines.add(k + " = " + quoteIfOdd(b) + " (new)");
            else lines.add(k + ": " + quoteIfOdd(a) + " → " + quoteIfOdd(b));
            if (b != null) check(k, b);
        }
        if (shown == 0 && problems.size() == problemsBefore)
            lines.add("server.properties: nothing that changes the server (only comments, spacing or settings the Play tool manages)");
    }

    private void check(String k, String v) {
        long[] range = INTS.get(k);
        if (range != null) {
            boolean ok;
            try {
                long n = Long.parseLong(v);
                ok = n >= range[0] && n <= range[1];
            } catch (NumberFormatException e) {
                ok = false;
            }
            if (!ok) problems.add(k + " must be a whole number" + (range[1] == Long.MAX_VALUE ? " of at least " + range[0]
                    : " from " + range[0] + " to " + range[1]) + " (it's " + quote(v) + ").");
        } else if (BOOLEANS.contains(k)) {
            if (!v.equals("true") && !v.equals("false"))
                problems.add(k + " must be true or false (it's " + quote(v) + ").");
        } else if (CHOICES.containsKey(k)) {
            if (!CHOICES.get(k).contains(v.toLowerCase(Locale.ROOT)))
                problems.add(k + " must be one of " + String.join(", ", CHOICES.get(k).stream()
                        .filter(x -> !Character.isDigit(x.charAt(0))).sorted().toList()) + " (it's " + quote(v) + ").");
        }
        if (WORLDGEN.contains(k))
            warnings.add(k + " only affects parts of the world nobody has visited yet.");
        if (k.equals("hardcore") && v.equals("true"))
            warnings.add("hardcore = true: a player who dies can only watch (spectator) from then on.");
    }

    /** The confirmation text. */
    public String summary() {
        StringBuilder sb = new StringBuilder("These changes in your Server settings folder will go into the shared world:\n\n");
        for (String l : lines) sb.append("• ").append(l).append('\n');
        if (!warnings.isEmpty()) sb.append('\n');
        for (String w : warnings) sb.append("⚠ ").append(w).append('\n');
        sb.append("\nThe changes are kept only if the server starts with them, and from then on every host uses them.");
        return sb.toString();
    }

    /** Why the changes can't be applied, and what to do. */
    public String problemText() {
        StringBuilder sb = new StringBuilder("Some of your server settings can't be used:\n\n");
        for (String p : problems) sb.append("• ").append(p).append('\n');
        sb.append("\nNothing has been changed. Fix the Server settings folder and try again, or carry on with the "
                + "settings the server already has (your changes stay in the folder).");
        return sb.toString();
    }

    /** Read a properties file the way Minecraft does (UTF-8, or Latin-1 if it isn't valid UTF-8). */
    static Properties load(Path file) throws IOException {
        Properties p = new Properties();
        if (!Files.isRegularFile(file)) return p;
        try (InputStream in = Files.newInputStream(file)) {
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)));
        } catch (CharacterCodingException e) {
            p = new Properties();
            try (InputStream in = Files.newInputStream(file)) {
                p.load(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            }
        }
        return p;
    }

    private static String quote(String v) { return "\"" + v + "\""; }

    private static String quoteIfOdd(String v) {
        return v.isEmpty() || !v.strip().equals(v) ? quote(v) : v;
    }
}
