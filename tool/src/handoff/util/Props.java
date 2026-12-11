package handoff.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ordered, deterministic key=value files. Unlike java.util.Properties this never escapes,
 * always writes '\n', keeps insertion order and is UTF-8. Values must not contain newlines.
 */
public final class Props {
    private final LinkedHashMap<String, String> map = new LinkedHashMap<>();

    public static Props parse(String text) {
        Props p = new Props();
        if (text == null) return p;
        for (String raw : text.split("\n", -1)) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            p.map.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
        }
        return p;
    }

    public static Props load(Path file) throws IOException {
        if (!Files.exists(file)) return new Props();
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public String get(String key) { return map.get(key); }

    public String get(String key, String dflt) {
        String v = map.get(key);
        return (v == null || v.isEmpty()) ? dflt : v;
    }

    public int getInt(String key, int dflt) {
        String v = map.get(key);
        if (v == null || v.isBlank()) return dflt;
        try { return Integer.parseInt(v.strip()); } catch (NumberFormatException e) { return dflt; }
    }

    public long getLong(String key, long dflt) {
        String v = map.get(key);
        if (v == null || v.isBlank()) return dflt;
        try { return Long.parseLong(v.strip()); } catch (NumberFormatException e) { return dflt; }
    }

    public boolean getBool(String key, boolean dflt) {
        String v = map.get(key);
        if (v == null || v.isBlank()) return dflt;
        return v.strip().equalsIgnoreCase("true");
    }

    public Props put(String key, Object value) {
        if (key.contains("=") || key.contains("\n")) throw new IllegalArgumentException("bad key " + key);
        String v = value == null ? "" : value.toString();
        if (v.contains("\n") || v.contains("\r")) throw new IllegalArgumentException("newline in value of " + key);
        map.put(key, v);
        return this;
    }

    public Props remove(String key) { map.remove(key); return this; }

    public boolean has(String key) { return map.containsKey(key); }

    public Map<String, String> asMap() { return java.util.Collections.unmodifiableMap(map); }

    /** Deterministic serialisation: "key=value\n" in insertion order. */
    public String serialize() {
        StringBuilder sb = new StringBuilder();
        for (var e : map.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        return sb.toString();
    }
}
