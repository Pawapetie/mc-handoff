package handoff.mods;

import handoff.sync.SyncedFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The "Server mods" folder ({@code ~/MinecraftHandoff/server-mods}, DESIGN.md §3.1): the player's own copy of the
 * shared server mod list ({@code pack/mods} in the world repo), where mods are added, updated or removed by
 * dragging files. Synced three-way like every {@link SyncedFolder}: the .jar files directly in the folder.
 */
public final class ServerMods extends SyncedFolder {
    public static final String README = "How this folder works.txt";

    private static final String README_TEXT = """
            SERVER MODS
            These are the mods the shared world's server runs: Fabric mods for the world's Minecraft version.

            - To add a mod: put its .jar file here.
            - To update a mod: put the new .jar here. The old version is replaced automatically.
            - To remove a mod: delete its .jar from here.

            Nothing changes until you press Play and host (or press Restart server while hosting). Play then
            shows your changes and asks before adding them. They are kept only if the server starts with them,
            and from then on every host uses them.

            Removing a mod deletes its blocks, items and creatures from the world.
            Mods for your own game (minimaps, shaders, ...) don't go here: put them in your own Minecraft.
            Mods that add blocks, items or creatures must be in both places.
            A mod's own settings are in the Server settings folder (config).
            """;

    /** The .jar files directly in a folder (both sides are laid out the same way). */
    private static final Layout JARS = new Layout() {
        @Override public List<String> list(Path dir, boolean local) throws IOException {
            if (!Files.isDirectory(dir)) return List.of();
            try (Stream<Path> s = Files.list(dir)) {
                return s.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).filter(ServerMods::isJar)
                        .sorted().toList();
            }
        }

        @Override public Path resolve(Path dir, String name, boolean local) { return dir.resolve(name); }
    };

    public ServerMods(Path folder, Path snapshotFile) {
        super(folder, snapshotFile, JARS, README, README_TEXT);
    }

    public static boolean isJar(String fileName) { return fileName.toLowerCase(Locale.ROOT).endsWith(".jar"); }

    /** Number of mod files in the folder (0 if it doesn't exist). */
    public int jarCount() throws IOException { return fileCount(); }

    /** Copy dropped files into the folder. Returns the names copied (only .jar files are taken). */
    public List<String> importJars(List<Path> files) throws IOException {
        synchronized (lock()) {
            Files.createDirectories(folder());
            List<String> copied = new ArrayList<>();
            for (Path f : files) {
                String n = f.getFileName().toString();
                if (!isJar(n) || !Files.isRegularFile(f)) continue;
                if (f.toAbsolutePath().normalize().equals(folder().resolve(n).toAbsolutePath().normalize())) continue;
                copyAtomic(f, folder().resolve(n));
                copied.add(n);
            }
            return copied;
        }
    }
}
