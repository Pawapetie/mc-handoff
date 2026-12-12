package handoff.sync;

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
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A folder the player edits by hand (Server mods, Server settings: DESIGN.md §3.1, §3.2) that mirrors files of the
 * world copy. It is synced three-way against a snapshot of what it held after the last sync: a file the player
 * didn't touch follows the shared files; a file the player added, changed or deleted is a <b>pending change</b>
 * until a hosted session applies it. Nothing here touches git.
 * <p>
 * Files are named by a relative path with '/' (e.g. {@code config/c2me.toml}); a {@link Layout} says which files
 * take part and where each one lives on either side.
 */
public class SyncedFolder {
    public enum Kind { ADD, REPLACE, REMOVE }

    /** A pending change; {@code sha256} is the folder file's content (null for REMOVE). */
    public record Change(Kind kind, String file, String sha256) {}

    /** Thrown by {@link #applyTo} when a file changed after it was checked. */
    public static final class ChangedMeanwhileException extends IOException {
        public ChangedMeanwhileException(String file) { super(file); }
    }

    /** Which files take part, and where they are. */
    public interface Layout {
        /** The synced files under {@code dir} (the player's folder if {@code local}, else the world copy's side). */
        List<String> list(Path dir, boolean local) throws IOException;

        /** Where file {@code name} lives under {@code dir}. */
        Path resolve(Path dir, String name, boolean local);

        /** A required file is never "deleted by the player": if it's missing, the shared one is copied back. */
        default boolean required(String name) { return false; }
    }

    /** The window and the Play controller both use the folders: one operation at a time. */
    private static final Object LOCK = new Object();

    private final Path folder;
    private final Path snapshotFile;
    private final Layout layout;
    private final String readmeName;
    private final String readmeText;
    private final Map<String, String> hashCache = new ConcurrentHashMap<>();

    protected SyncedFolder(Path folder, Path snapshotFile, Layout layout, String readmeName, String readmeText) {
        this.folder = folder;
        this.snapshotFile = snapshotFile;
        this.layout = layout;
        this.readmeName = readmeName;
        this.readmeText = readmeText;
    }

    public Path folder() { return folder; }

    protected static Object lock() { return LOCK; }

    /**
     * Create the folder if it's missing. A missing folder is never read as "everything deleted": the snapshot goes
     * too, so the next sync fills the folder. If {@code seedFrom} is given (the world copy's side, only when no
     * session is running), the folder is filled from it right away.
     */
    public void ensureFolder(Path seedFrom) throws IOException {
        synchronized (LOCK) {
            if (Files.isDirectory(folder)) { writeReadme(); return; }
            Files.createDirectories(folder);
            Files.deleteIfExists(snapshotFile);
            writeReadme();
            if (seedFrom != null && Files.isDirectory(seedFrom)) {
                Map<String, String> shared = scan(seedFrom, false, false);
                for (String n : shared.keySet()) copyAtomic(layout.resolve(seedFrom, n, false), local(n));
                saveSnapshot(shared);
            }
        }
    }

    private void writeReadme() throws IOException {
        Path f = folder.resolve(readmeName);
        if (!Files.exists(f)) Files.writeString(f, readmeText, StandardCharsets.UTF_8);
    }

    /**
     * Sync with the world copy's side {@code shared} (as checked out): untouched files follow it, the player's
     * changes stay. Returns the changes still pending afterwards.
     * <p>
     * Safe against interruption: the folder is updated first and the snapshot last, and a half-done update only
     * looks like changes that already match the shared files, which are not pending.
     */
    public List<Change> refresh(Path shared) throws IOException {
        synchronized (LOCK) {
            boolean missing = !Files.isDirectory(folder);
            Files.createDirectories(folder);
            writeReadme();
            Map<String, String> local = scan(folder, true, false);
            Map<String, String> remote = scan(shared, false, false);
            Map<String, String> base = missing ? null : loadSnapshot();
            if (base == null) {   // never synced: a file is only "deleted" if it was there; extra files are additions
                base = new TreeMap<>();
                for (var e : remote.entrySet()) if (local.containsKey(e.getKey())) base.put(e.getKey(), e.getValue());
            }
            Set<String> names = new TreeSet<>(local.keySet());
            names.addAll(base.keySet());
            names.addAll(remote.keySet());
            for (String n : names) {
                boolean untouched = Objects.equals(local.get(n), base.get(n))
                        || (layout.required(n) && !local.containsKey(n));
                if (!untouched) continue;   // the player's change: keep it
                String want = remote.get(n);
                if (want == null) {
                    if (local.containsKey(n)) delete(local(n));
                } else if (!want.equals(local.get(n))) {
                    copyAtomic(layout.resolve(shared, n, false), local(n));
                }
            }
            saveSnapshot(remote);
            return diff(scan(folder, true, false), remote);
        }
    }

    /** Changes since the last sync, without looking at the world; null if the folder was never synced. */
    public List<Change> pending() throws IOException {
        synchronized (LOCK) {
            if (!Files.isDirectory(folder)) return null;
            Map<String, String> base = loadSnapshot();
            return base == null ? null : diff(scan(folder, true, true), base);
        }
    }

    /**
     * The player's changes that the world copy's side {@code shared} doesn't have yet, without syncing (nothing is
     * written, so this is safe during a session: the snapshot only moves outside sessions). A change already in
     * {@code shared} (applied this session) isn't waiting any more. Null if the folder doesn't exist. With
     * {@code exact}, every file is hashed afresh (for deciding what to apply, not just for showing a count).
     */
    public List<Change> pendingAgainst(Path shared, boolean exact) throws IOException {
        synchronized (LOCK) {
            if (!Files.isDirectory(folder)) return null;
            Map<String, String> local = scan(folder, true, !exact);
            Map<String, String> remote = scan(shared, false, !exact);
            Map<String, String> base = loadSnapshot();
            if (base == null) {   // never synced: same rule as refresh
                base = new TreeMap<>();
                for (var e : remote.entrySet()) if (local.containsKey(e.getKey())) base.put(e.getKey(), e.getValue());
            }
            List<Change> out = new ArrayList<>();
            for (Change c : diff(local, base)) {
                String have = remote.get(c.file());
                if (c.kind() == Kind.REMOVE ? have != null : !c.sha256().equals(have)) out.add(c);
            }
            return out;
        }
    }

    /** Where file {@code name} lives on the world copy's side {@code shared}. */
    public Path sharedPath(Path shared, String name) { return layout.resolve(shared, name, false); }

    /** Number of synced files in the folder (0 if it doesn't exist). */
    public int fileCount() throws IOException {
        synchronized (LOCK) {
            return Files.isDirectory(folder) ? layout.list(folder, true).size() : 0;
        }
    }

    /**
     * Put the given pending changes into {@code dst} (the world copy's side, lock held), and delete
     * {@code alsoRemove} there. Each copied file is checked against the content that was shown to the player.
     */
    public void applyTo(List<Change> changes, Collection<String> alsoRemove, Path dst) throws IOException {
        synchronized (LOCK) {
            Files.createDirectories(dst);
            for (Change c : changes) {
                Path target = layout.resolve(dst, c.file(), false);
                if (c.kind() == Kind.REMOVE) {
                    delete(target);
                    continue;
                }
                Path src = local(c.file());
                if (!Files.isRegularFile(src)) throw new ChangedMeanwhileException(c.file());
                Files.createDirectories(target.toAbsolutePath().getParent());
                Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                if (!Hashes.sha256(target).equals(c.sha256())) throw new ChangedMeanwhileException(c.file());
            }
            for (String n : alsoRemove) delete(layout.resolve(dst, n, false));
        }
    }

    // ------------------------------------------------------------------ internals

    protected Path local(String name) { return layout.resolve(folder, name, true); }

    List<Change> diff(Map<String, String> now, Map<String, String> base) {
        Set<String> names = new TreeSet<>(now.keySet());
        names.addAll(base.keySet());
        List<Change> out = new ArrayList<>();
        for (String n : names) {
            String a = now.get(n), b = base.get(n);
            if (a != null && b == null) out.add(new Change(Kind.ADD, n, a));
            else if (a == null && b != null && !layout.required(n)) out.add(new Change(Kind.REMOVE, n, null));
            else if (a != null && b != null && !a.equals(b)) out.add(new Change(Kind.REPLACE, n, a));
        }
        return out;
    }

    /**
     * Synced files (name → SHA-256) under {@code dir}. With {@code cached}, a hash may be reused for a file with the
     * same path, size and time: good enough for the window's counter, never for deciding what to change.
     */
    private Map<String, String> scan(Path dir, boolean isLocal, boolean cached) throws IOException {
        Map<String, String> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) return out;
        for (String n : layout.list(dir, isLocal)) {
            Path p = layout.resolve(dir, n, isLocal);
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
        StringBuilder sb = new StringBuilder("# The folder as last synced with the shared world. Written by the Play tool.\n");
        for (var e : files.entrySet()) sb.append(e.getValue()).append('\t').append(e.getKey()).append('\n');
        AtomicFile.write(snapshotFile, sb.toString());
    }

    protected static void copyAtomic(Path from, Path to) throws IOException {
        Files.createDirectories(to.toAbsolutePath().getParent());
        Path tmp = to.resolveSibling(to.getFileName() + ".copying");
        Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Delete a file. In the player's folder, also remove nested folders it leaves empty (never on the world side). */
    private void delete(Path file) throws IOException {
        Files.deleteIfExists(file);
        Path top = folder.toAbsolutePath().normalize();
        Path d = file.toAbsolutePath().normalize().getParent();
        if (d == null || !d.startsWith(top)) return;
        while (d != null && !d.equals(top) && d.getParent() != null && !d.getParent().equals(top)) {
            try (var s = Files.list(d)) {
                if (s.findAny().isPresent()) return;
            }
            Files.deleteIfExists(d);
            d = d.getParent();
        }
    }
}
