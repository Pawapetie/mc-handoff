package handoff.mods;

import handoff.util.Hashes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Copies the shared server mod list (pack/mods) into the server's own mods folder before it starts. */
public final class ModMirror {
    private ModMirror() {}

    public record Report(int copied, int removed) {}

    /** server/mods is fully owned by the tool: make it exactly pack/mods minus excludes. */
    public static Report mirrorExact(Path src, Path dst, Set<String> exclude) throws IOException {
        Files.createDirectories(dst);
        Set<String> want = jars(src, exclude);
        int removed = 0, copied = 0;
        for (Path p : list(dst)) {
            String n = p.getFileName().toString();
            if (Files.isRegularFile(p) && !want.contains(n)) { Files.deleteIfExists(p); removed++; }
        }
        for (String n : want) if (copyIfDifferent(src.resolve(n), dst.resolve(n))) copied++;
        return new Report(copied, removed);
    }

    private static Set<String> jars(Path dir, Set<String> exclude) throws IOException {
        Set<String> s = new LinkedHashSet<>();
        if (!Files.isDirectory(dir)) return s;
        for (Path p : list(dir)) {
            String n = p.getFileName().toString();
            if (Files.isRegularFile(p) && ServerMods.isJar(n) && !exclude.contains(n)) s.add(n);
        }
        return s;
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) { return s.sorted().toList(); }
    }

    private static boolean copyIfDifferent(Path from, Path to) throws IOException {
        if (Files.exists(to) && Files.size(to) == Files.size(from) && Hashes.sha256(to).equals(Hashes.sha256(from))) return false;
        Path tmp = to.resolveSibling(to.getFileName() + ".tmp");
        Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }
}
