package handoff.client;

import handoff.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Copies the shared mod list (pack/mods) to the server and to the player's Prism instance. */
public final class ModMirror {
    private ModMirror() {}

    public static final String MANIFEST = ".handoff-managed";

    public record Report(int copied, int removed, List<String> warnings) {}

    /** Thrown when a jar can't be replaced because Minecraft is running and holds it open. */
    public static final class LockedException extends IOException {
        public LockedException(String file) { super(file); }
    }

    /** server/mods is fully owned by the tool: make it exactly pack/mods minus excludes. */
    public static Report mirrorExact(Path src, Path dst, Set<String> exclude) throws IOException {
        Files.createDirectories(dst);
        Set<String> want = jars(src, exclude);
        int removed = 0, copied = 0;
        for (Path p : list(dst)) {
            String n = p.getFileName().toString();
            if (Files.isRegularFile(p) && !want.contains(n)) { delete(p); removed++; }
        }
        for (String n : want) if (copyIfDifferent(src.resolve(n), dst.resolve(n))) copied++;
        return new Report(copied, removed, List.of());
    }

    /**
     * The player's instance mods folder may contain their own mods (minimap, shaders...). Only files the tool
     * placed earlier (listed in .handoff-managed) are removed; duplicates by mod id produce warnings.
     */
    public static Report mirrorManaged(Path src, Path dst, Set<String> exclude) throws IOException {
        Files.createDirectories(dst);
        Set<String> want = jars(src, exclude);
        Path manifest = dst.resolve(MANIFEST);
        Set<String> managed = new LinkedHashSet<>();
        if (Files.exists(manifest))
            for (String l : Files.readAllLines(manifest, StandardCharsets.UTF_8)) if (!l.isBlank()) managed.add(l.strip());
        int removed = 0, copied = 0;
        for (String n : managed) {
            if (!want.contains(n)) { if (delete(dst.resolve(n))) removed++; }
        }
        for (String n : want) if (copyIfDifferent(src.resolve(n), dst.resolve(n))) copied++;
        Files.writeString(manifest, String.join("\n", want) + "\n", StandardCharsets.UTF_8);

        List<String> warnings = new ArrayList<>();
        Map<String, String> idToPackJar = new HashMap<>();
        for (String n : want) { String id = modId(dst.resolve(n)); if (id != null) idToPackJar.put(id, n); }
        for (Path p : list(dst)) {
            String n = p.getFileName().toString();
            if (!n.endsWith(".jar") || want.contains(n)) continue;
            String id = modId(p);
            if (id != null && idToPackJar.containsKey(id))
                warnings.add("Your own mod '" + n + "' duplicates the shared mod '" + idToPackJar.get(id)
                        + "' (id " + id + "). Remove one of them or Minecraft may refuse to start.");
        }
        return new Report(copied, removed, warnings);
    }

    /** The "id" from a Fabric mod jar's fabric.mod.json, or null. */
    public static String modId(Path jar) {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry("fabric.mod.json");
            if (e == null) return null;
            try (InputStream in = z.getInputStream(e)) {
                return Json.str(Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8))).get("id"));
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Set<String> jars(Path dir, Set<String> exclude) throws IOException {
        Set<String> s = new LinkedHashSet<>();
        if (!Files.isDirectory(dir)) return s;
        for (Path p : list(dir)) {
            String n = p.getFileName().toString();
            if (Files.isRegularFile(p) && n.endsWith(".jar") && !exclude.contains(n)) s.add(n);
        }
        return s;
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) { return s.sorted().toList(); }
    }

    private static boolean copyIfDifferent(Path from, Path to) throws IOException {
        if (Files.exists(to) && Files.size(to) == Files.size(from) && sha256(to).equals(sha256(from))) return false;
        Path tmp = to.resolveSibling(to.getFileName() + ".tmp");
        Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (FileSystemException e) {
            Files.deleteIfExists(tmp);
            throw new LockedException(to.getFileName().toString());
        }
        return true;
    }

    private static boolean delete(Path p) throws IOException {
        try {
            return Files.deleteIfExists(p);
        } catch (FileSystemException e) {
            throw new LockedException(p.getFileName().toString());
        }
    }

    private static String sha256(Path p) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(p)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
