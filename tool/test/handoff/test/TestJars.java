package handoff.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds small mod jars for tests. */
public final class TestJars {
    private TestJars() {}

    /**
     * A Fabric mod jar. {@code extraJson} goes into fabric.mod.json as more members (e.g. {@code "depends":{...}}).
     * The name is the id with a capital first letter. Different id/version pairs give different file contents.
     */
    public static Path fabric(Path dir, String file, String id, String version, String extraJson) throws IOException {
        return zip(dir, file, Map.of(
                "fabric.mod.json", info(id, version, extraJson),
                "data/" + id + ".txt", id + " " + version));
    }

    /** A Fabric mod that bundles other mods (jar-in-jar), like Fabric API bundles its modules. */
    public static Path fabricBundle(Path dir, String file, String id, String version, String extraJson,
                                    String... bundledIds) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        StringBuilder jars = new StringBuilder();
        for (String b : bundledIds) {
            String path = "META-INF/jars/" + b + ".jar";
            entries.put(path, zipBytes(Map.of("fabric.mod.json", info(b, "1.0", "").getBytes(StandardCharsets.UTF_8))));   // one entry
            jars.append(jars.isEmpty() ? "" : ",").append("{\"file\":\"").append(path).append("\"}");
        }
        String extra = (extraJson.isBlank() ? "" : extraJson + ",") + "\"jars\":[" + jars + "]";
        entries.put("fabric.mod.json", info(id, version, extra).getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(dir);
        Path p = dir.resolve(file);
        Files.write(p, zipBytes(entries));
        return p;
    }

    /** A jar holding one named entry: "META-INF/mods.toml" makes a Forge mod, "quilt.mod.json" a Quilt mod. */
    public static Path withEntry(Path dir, String file, String entry, String content) throws IOException {
        return zip(dir, file, Map.of(entry, content));
    }

    /** Not a zip at all (e.g. a half-downloaded file). */
    public static Path garbage(Path dir, String file) throws IOException {
        Files.createDirectories(dir);
        return Files.writeString(dir.resolve(file), "<html>not a jar</html>", StandardCharsets.UTF_8);
    }

    private static String info(String id, String version, String extraJson) {
        String name = Character.toUpperCase(id.charAt(0)) + id.substring(1);
        return "{\n  \"schemaVersion\": 1,\n  \"id\": \"" + id + "\",\n  \"version\": \"" + version + "\",\n  \"name\": \""
                + name + "\"" + (extraJson.isBlank() ? "" : ",\n  " + extraJson) + "\n}\n";
    }

    private static Path zip(Path dir, String file, Map<String, String> entries) throws IOException {
        Map<String, byte[]> bytes = new java.util.TreeMap<>();   // fixed order: same content → same bytes
        for (var e : entries.entrySet()) bytes.put(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(dir);
        Path p = dir.resolve(file);
        Files.write(p, zipBytes(bytes));
        return p;
    }

    private static byte[] zipBytes(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (var e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTime(0);   // same content → same bytes
                z.putNextEntry(ze);
                z.write(e.getValue());
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
