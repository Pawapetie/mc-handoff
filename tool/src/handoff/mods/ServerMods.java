package handoff.mods;

import handoff.util.AtomicFile;
import handoff.util.Hashes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The "Server mods" folder ({@code ~/MinecraftHandoff/server-mods}, DESIGN.md §3.1): the player's own copy of the
 * shared server mod list ({@code pack/mods} in the world repo), where mods are added, updated or removed by
 * dragging files.
 * <p>
 * It is synced three-way against a snapshot of what it held after the last sync ({@code state/server-mods.synced}):
 * a file the player didn't touch follows the shared list; a file the player added, replaced or deleted is a
 * <b>pending change</b> until a hosted session applies it. Nothing here touches git or the world repo.
 */
public final class ServerMods {
    public enum Kind { ADD, REPLACE, REMOVE }

    /** A pending change; {@code sha256} is the folder file's content (null for REMOVE). */
    public record Change(Kind kind, String file, String sha256) {}

    /** Thrown by {@link #applyTo} when a file changed after it was checked. */
    public static final class ChangedMeanwhileException extends IOException {
        public ChangedMeanwhileException(String file) { super(file); }
    }

    /** The window and the Play controller both use the folder: one at a time. */
    private static final Object LOCK = new Object();

    private final Path folder;
    private final Path snapshotFile;
    private final Map<String, String> hashCache = new ConcurrentHashMap<>();

    public ServerMods(Path folder, Path snapshotFile) {
        this.folder = folder;
        this.snapshotFile = snapshotFile;
    }

    public Path folder() { return folder; }

    public static boolean isJar(String fileName) { return fileName.toLowerCase(Locale.ROOT).endsWith(".jar"); }

    /**
     * Create the folder if it's missing. A missing folder is never read as "every mod deleted": the snapshot goes
     * too, so the next sync fills the folder. If {@code seedFrom} is given (the world copy's pack/mods, only when no
     * session is running), the folder is filled from it right away.
     */
    public void ensureFolder(Path seedFrom) throws IOException {
        synchronized (LOCK) {
            if (Files.isDirectory(folder)) { writeReadme(); return; }
            Files.createDirectories(folder);
            Files.deleteIfExists(snapshotFile);
            writeReadme();
            if (seedFrom != null && Files.isDirectory(seedFrom)) {
                Map<String, String> shared = scan(seedFrom, false);
                for (String n : shared.keySet()) copyAtomic(seedFrom.resolve(n), folder.resolve(n));
                saveSnapshot(shared);
            }
        }
    }

    public static final String README = "How this folder works.txt";

    private void writeReadme() throws IOException {
        Path f = folder.resolve(README);
        if (Files.exists(f)) return;
        Files.writeString(f, """
                SERVER MODS
                These are the mods the shared world's server runs: Fabric mods for the world's Minecraft version.

                - To add a mod: put its .jar file here.
                - To update a mod: put the new .jar here. The old version is replaced automatically.
                - To remove a mod: delete its .jar from here.

                Nothing changes until you press Play and host. Play then shows your changes and asks before
                adding them. They are kept only if the server starts with them, and from then on every host uses them.

                Removing a mod deletes its blocks, items and creatures from the world.
                Mods for your own game (minimaps, shaders, ...) don't go here: put them in your own Minecraft.
                Mods that add blocks, items or creatures must be in both places.
                """, StandardCharsets.UTF_8);
    }

    /**
     * Sync with the shared list {@code shared} (pack/mods of the world copy, as checked out): untouched files follow
     * it, the player's changes stay. Returns the changes still pending afterwards.
     * <p>
     * Safe against interruption: the folder is updated first and the snapshot last, and a half-done update only
     * looks like changes that already match the shared list, which are not pending.
     */
    public List<Change> refresh(Path shared) throws IOException {
        synchronized (LOCK) {
            boolean missing = !Files.isDirectory(folder);
            Files.createDirectories(folder);
            writeReadme();
            Map<String, String> local = scan(folder, false);
            Map<String, String> remote = scan(shared, false);
            Map<String, String> base = missing ? null : loadSnapshot();
            if (base == null) {   // never synced: a file is only "deleted" if it was there; extra files are additions
                base = new TreeMap<>();
                for (var e : remote.entrySet()) if (local.containsKey(e.getKey())) base.put(e.getKey(), e.getValue());
            }
            Set<String> names = new TreeSet<>(local.keySet());
            names.addAll(base.keySet());
            names.addAll(remote.keySet());
            for (String n : names) {
                if (!Objects.equals(local.get(n), base.get(n))) continue;   // the player's change: keep it
                String want = remote.get(n);
                if (want == null) {
                    if (local.containsKey(n)) Files.deleteIfExists(folder.resolve(n));
                } else if (!want.equals(local.get(n))) {
                    copyAtomic(shared.resolve(n), folder.resolve(n));
                }
            }
            saveSnapshot(remote);
            return diff(scan(folder, false), remote);
        }
    }

    /** Changes since the last sync, without looking at the world; null if the folder was never synced. */
    public List<Change> pending() throws IOException {
        synchronized (LOCK) {
            if (!Files.isDirectory(folder)) return null;
            Map<String, String> base = loadSnapshot();
            return base == null ? null : diff(scan(folder, true), base);
        }
    }

    /** Number of mod files in the folder (0 if it doesn't exist). */
    public int jarCount() throws IOException {
        synchronized (LOCK) {
            return Files.isDirectory(folder) ? jarNames(folder).size() : 0;
        }
    }

    /**
     * Put the given pending changes into {@code dst} (pack/mods of the world copy, lock held), and delete
     * {@code alsoRemove} there (older versions replaced by a new file). Each copied file is checked against the
     * content that was shown to the player.
     */
    public void applyTo(List<Change> changes, Collection<String> alsoRemove, Path dst) throws IOException {
        synchronized (LOCK) {
            Files.createDirectories(dst);
            for (Change c : changes) {
                Path target = dst.resolve(c.file());
                if (c.kind() == Kind.REMOVE) {
                    Files.deleteIfExists(target);
                    continue;
                }
                Path src = folder.resolve(c.file());
                if (!Files.isRegularFile(src)) throw new ChangedMeanwhileException(c.file());
                Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                if (!Hashes.sha256(target).equals(c.sha256())) throw new ChangedMeanwhileException(c.file());
            }
            for (String n : alsoRemove) Files.deleteIfExists(dst.resolve(n));
        }
    }

    /** Copy dropped files into the folder. Returns the names copied (only .jar files are taken). */
    public List<String> importJars(List<Path> files) throws IOException {
        synchronized (LOCK) {
            Files.createDirectories(folder);
            List<String> copied = new ArrayList<>();
            for (Path f : files) {
                String n = f.getFileName().toString();
                if (!isJar(n) || !Files.isRegularFile(f)) continue;
                if (f.toAbsolutePath().normalize().equals(folder.resolve(n).toAbsolutePath().normalize())) continue;
                copyAtomic(f, folder.resolve(n));
                copied.add(n);
            }
            return copied;
        }
    }

    // ------------------------------------------------------------------ internals

    static List<Change> diff(Map<String, String> now, Map<String, String> base) {
        Set<String> names = new TreeSet<>(now.keySet());
        names.addAll(base.keySet());
        List<Change> out = new ArrayList<>();
        for (String n : names) {
            String a = now.get(n), b = base.get(n);
            if (a != null && b == null) out.add(new Change(Kind.ADD, n, a));
            else if (a == null && b != null) out.add(new Change(Kind.REMOVE, n, null));
            else if (a != null && !a.equals(b)) out.add(new Change(Kind.REPLACE, n, a));
        }
        return out;
    }

    /**
     * Mod files (name → SHA-256) directly in {@code dir}. With {@code cached}, a hash may be reused for a file with
     * the same path, size and time: good enough for the window's counter, never for deciding what to change.
     */
    private Map<String, String> scan(Path dir, boolean cached) throws IOException {
        Map<String, String> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) return out;
        for (String n : jarNames(dir)) {
            Path p = dir.resolve(n);
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
            String key = p.toAbsolutePath() + "|" + a.size() + "|" + a.lastModifiedTime().toMillis();
            String h = cached ? hashCache.get(key) : null;
            if (h == null) {
                h = Hashes.sha256(p);
                hashCache.put(key, h);
            }
            out.put(n, h);
        }
        return out;
    }

    private static List<String> jarNames(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).filter(ServerMods::isJar)
                    .sorted().toList();
        }
    }

    private Map<String, String> loadSnapshot() throws IOException {
        if (!Files.exists(snapshotFile)) return null;
        Map<String, String> m = new TreeMap<>();
        for (String line : Files.readAllLines(snapshotFile, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            int tab = line.indexOf('\t');
            if (tab <= 0) return null;   // unreadable: treat as never synced (never as "all deleted")
            m.put(line.substring(tab + 1), line.substring(0, tab));
        }
        return m;
    }

    private void saveSnapshot(Map<String, String> files) throws IOException {
        StringBuilder sb = new StringBuilder("# The Server mods folder as last synced with the shared world. Written by the Play tool.\n");
        for (var e : files.entrySet()) sb.append(e.getValue()).append('\t').append(e.getKey()).append('\n');
        AtomicFile.write(snapshotFile, sb.toString());
    }

    private static void copyAtomic(Path from, Path to) throws IOException {
        Path tmp = to.resolveSibling(to.getFileName() + ".copying");
        Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
    }
}
