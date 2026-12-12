package handoff.settings;

import handoff.sync.SyncedFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The "Server settings" folder ({@code ~/MinecraftHandoff/server-settings}, DESIGN.md §3.2): the player's own copy
 * of the server's shared settings, edited in any text editor:
 * <ul>
 *   <li>{@code server.properties} ↔ the world's {@code server/server.base.properties};</li>
 *   <li>{@code config/...} ↔ the world's {@code server/config/...} (the mods' own settings).</li>
 * </ul>
 * Synced three-way like every {@link SyncedFolder}. {@code server.properties} can't be deleted: a missing one is
 * copied back from the world.
 */
public final class ServerSettings extends SyncedFolder {
    public static final String README = "How this folder works.txt";
    public static final String PROPERTIES = "server.properties";
    public static final String BASE_FILE = "server.base.properties";
    public static final String CONFIG = "config";

    private static final String README_TEXT = """
            SERVER SETTINGS
            These are the shared world's server settings. Open them in any text editor (Notepad, TextEdit).

            - server.properties: Minecraft's own settings (view-distance, difficulty, pvp, motd, max-players,
              spawn-protection, ...). One setting per line: name=value.
            - config: the server mods' own settings files. A mod creates its file the first time it runs.

            Nothing changes until you press Play and host, or press Restart server while hosting. Play then shows
            your changes and asks before using them. They are kept only if the server starts with them, and from
            then on every host uses them.

            Some settings are managed by the Play tool and can't be changed here, because they keep the world
            safe or are needed to run it: online-mode, white-list, enforce-whitelist, server-port, level-name,
            sync-chunk-writes and the RCON settings.

            Commands typed in the server console or in the game (for example /difficulty) last only until the
            server restarts. To keep a setting, change it here. Game rules (/gamerule) are kept with the world.
            """;

    private static final Layout LAYOUT = new Layout() {
        @Override public List<String> list(Path dir, boolean local) throws IOException {
            List<String> out = new ArrayList<>();
            if (!Files.isDirectory(dir)) return out;
            if (Files.isRegularFile(dir.resolve(local ? PROPERTIES : BASE_FILE))) out.add(PROPERTIES);
            Path config = dir.resolve(CONFIG);
            if (Files.isDirectory(config)) {
                try (Stream<Path> s = Files.walk(config)) {
                    for (Path p : s.filter(Files::isRegularFile).toList()) {
                        Path rel = config.relativize(p);
                        boolean junk = false;
                        for (Path part : rel) junk |= isJunk(part.toString());
                        if (!junk) out.add(CONFIG + "/" + rel.toString().replace('\\', '/'));
                    }
                }
            }
            out.sort(null);
            return out;
        }

        @Override public Path resolve(Path dir, String name, boolean local) {
            if (name.equals(PROPERTIES)) return dir.resolve(local ? PROPERTIES : BASE_FILE);
            Path p = dir;
            for (String part : name.split("/")) p = p.resolve(part);
            return p;
        }

        @Override public boolean required(String name) { return name.equals(PROPERTIES); }
    };

    public ServerSettings(Path folder, Path snapshotFile) {
        super(folder, snapshotFile, LAYOUT, README, README_TEXT);
    }

    /** Editor leftovers and system files that are never synced. */
    static boolean isJunk(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith(".") || n.equals("thumbs.db") || n.equals("desktop.ini") || n.endsWith("~")
                || n.endsWith(".copying") || n.endsWith(".tmp") || n.endsWith(".bak") || n.endsWith(".swp");
    }
}
