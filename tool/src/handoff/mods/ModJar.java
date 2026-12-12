package handoff.mods;

import handoff.util.Json;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * What a mod jar says about itself, read from its {@code fabric.mod.json} without loading it.
 *
 * @param provides the mod's id, its {@code provides}, and the ids of the mods bundled inside it (jar-in-jar,
 *                 e.g. Fabric API's modules): everything another mod can depend on
 * @param problem  set when the jar is a Fabric mod but its mod info can't be parsed
 */
public record ModJar(String file, Kind kind, String id, String name, String version, String environment,
                     Map<String, Object> depends, Set<String> provides, String problem) {

    public enum Kind { FABRIC, QUILT, FORGE, NOT_A_MOD, UNREADABLE }

    private static final String INFO = "fabric.mod.json";
    private static final int MAX_NESTING = 3;

    public static ModJar read(Path jar) {
        String file = jar.getFileName().toString();
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry(INFO);
            if (e == null) {
                Kind k = z.getEntry("quilt.mod.json") != null ? Kind.QUILT
                        : z.getEntry("META-INF/mods.toml") != null || z.getEntry("META-INF/neoforge.mods.toml") != null
                        ? Kind.FORGE : Kind.NOT_A_MOD;
                return other(file, k);
            }
            Map<String, Object> info;
            try (InputStream in = z.getInputStream(e)) {
                info = parseInfo(in.readAllBytes());
            } catch (RuntimeException ex) {
                return new ModJar(file, Kind.FABRIC, null, null, null, null, Map.of(), Set.of(),
                        "its mod info can't be read (" + ex.getMessage() + ")");
            }
            Set<String> provides = new LinkedHashSet<>();
            addIds(info, provides);
            for (String nested : nestedJars(info)) {
                ZipEntry ne = z.getEntry(nested);
                if (ne == null) continue;
                try (InputStream in = z.getInputStream(ne)) {
                    nestedIds(in.readAllBytes(), provides, 1);
                } catch (IOException | RuntimeException ignored) {
                    // a broken bundled jar is Fabric's problem to report; the outer mod is still readable
                }
            }
            String env = Json.str(info.get("environment"));
            return new ModJar(file, Kind.FABRIC, Json.str(info.get("id")), Json.str(info.get("name")),
                    Json.str(info.get("version")), env == null ? "*" : env, Json.obj(info.get("depends")),
                    provides, Json.str(info.get("id")) == null ? "it has no mod id" : null);
        } catch (IOException | RuntimeException e) {
            return other(file, Kind.UNREADABLE);
        }
    }

    /** "Sodium 0.6.0", falling back to the id or the file name. */
    public String label() {
        String n = name != null && !name.isBlank() ? name : id != null ? id : file;
        return version != null && !version.isBlank() && !version.startsWith("$") ? n + " " + version : n;
    }

    public boolean clientOnly() { return "client".equals(environment); }

    private static ModJar other(String file, Kind k) {
        return new ModJar(file, k, null, null, null, null, Map.of(), Set.of(), null);
    }

    private static Map<String, Object> parseInfo(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) text = text.substring(1);
        Map<String, Object> m = Json.obj(Json.parse(text));
        if (m.isEmpty()) throw new IllegalArgumentException("not a JSON object");
        return m;
    }

    private static void addIds(Map<String, Object> info, Set<String> out) {
        String id = Json.str(info.get("id"));
        if (id != null) out.add(id);
        for (Object p : Json.arr(info.get("provides"))) if (p instanceof String s) out.add(s);
    }

    private static List<String> nestedJars(Map<String, Object> info) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.arr(info.get("jars"))) {
            String f = Json.str(Json.obj(o).get("file"));
            if (f != null && !f.isBlank()) out.add(f);
        }
        return out;
    }

    /** Ids of a bundled jar (and the jars bundled in it), read from its bytes. */
    private static void nestedIds(byte[] jarBytes, Set<String> out, int depth) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName();
                if (n.equals(INFO) || (depth < MAX_NESTING && n.endsWith(".jar"))) entries.put(n, zin.readAllBytes());
            }
        }
        byte[] infoBytes = entries.get(INFO);
        if (infoBytes == null) return;
        Map<String, Object> info = parseInfo(infoBytes);
        addIds(info, out);
        if (depth >= MAX_NESTING) return;
        for (String nested : nestedJars(info)) {
            byte[] b = entries.get(nested);
            if (b != null) nestedIds(b, out, depth + 1);
        }
    }
}
