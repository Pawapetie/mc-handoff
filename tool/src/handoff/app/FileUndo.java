package handoff.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Remembers files before they're changed, so the change can be undone (a restart whose new mods or settings stop
 * the server from starting goes back to the files it ran with). Copies live in a scratch folder under state/tmp.
 */
final class FileUndo {
    private final Path dir;
    /** Changed file → its saved copy, or null if it didn't exist. */
    private final Map<Path, Path> saved = new LinkedHashMap<>();

    FileUndo(Path dir) throws IOException {
        this.dir = dir;
        deleteTree(dir);
        Files.createDirectories(dir);
    }

    /** Call before changing or deleting {@code file}. Only the first call for a file counts. */
    void remember(Path file) throws IOException {
        if (saved.containsKey(file)) return;
        if (Files.isRegularFile(file)) {
            Path copy = dir.resolve(String.valueOf(saved.size()));
            Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
            saved.put(file, copy);
        } else {
            saved.put(file, null);
        }
    }

    boolean isEmpty() { return saved.isEmpty(); }

    /** Put every remembered file back as it was. */
    void restore() throws IOException {
        for (var e : saved.entrySet()) {
            if (e.getValue() == null) {
                Files.deleteIfExists(e.getKey());
            } else {
                Files.createDirectories(e.getKey().toAbsolutePath().getParent());
                Files.copy(e.getValue(), e.getKey(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Forget the copies. */
    void discard() {
        try { deleteTree(dir); } catch (IOException ignored) { }
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(x);
        }
    }
}
