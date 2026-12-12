package handoff.mods;

import java.util.List;

/**
 * Fabric-style version predicates, as used in {@code fabric.mod.json} "depends": {@code *}, {@code 26.3},
 * {@code >=1.21}, {@code ~1.21.4}, {@code ^0.16}, {@code 1.21.x}, several separated by spaces (all must hold),
 * or a list of those (any may hold). Only used to warn: anything unusual answers "can't tell" (null).
 */
public final class Versions {
    private Versions() {}

    private static final List<String> OPS = List.of(">=", "<=", ">", "<", "=", "~", "^");

    /** TRUE or FALSE, or null when the predicate can't be judged. */
    public static Boolean satisfies(String version, Object predicate) {
        if (version == null || version.isBlank()) return null;
        if (predicate instanceof String s) return matchAll(version.strip(), s);
        if (predicate instanceof List<?> list) {
            if (list.isEmpty()) return null;
            boolean unknown = false;
            for (Object o : list) {
                Boolean b = o instanceof String s ? matchAll(version.strip(), s) : null;
                if (Boolean.TRUE.equals(b)) return Boolean.TRUE;
                if (b == null) unknown = true;
            }
            return unknown ? null : Boolean.FALSE;
        }
        return null;
    }

    /** Human form of a predicate for messages: "26.3", ">=1.21 <1.22", "1.21.4 or 1.21.5". */
    public static String describe(Object predicate) {
        if (predicate instanceof String s) return s.strip();
        if (predicate instanceof List<?> list)
            return String.join(" or ", list.stream().map(o -> o instanceof String s ? s.strip() : String.valueOf(o)).toList());
        return String.valueOf(predicate);
    }

    private static Boolean matchAll(String version, String predicate) {
        String p = predicate.strip();
        if (p.isEmpty()) return null;
        boolean unknown = false;
        for (String term : p.split("\\s+")) {
            Boolean b = matchOne(version, term);
            if (Boolean.FALSE.equals(b)) return Boolean.FALSE;
            if (b == null) unknown = true;
        }
        return unknown ? null : Boolean.TRUE;
    }

    private static Boolean matchOne(String version, String term) {
        if (term.equals("*")) return Boolean.TRUE;
        String op = "";
        for (String o : OPS) if (term.startsWith(o)) { op = o; break; }
        String v = term.substring(op.length()).strip();
        if (v.isEmpty()) return null;
        Sem target = Sem.parse(version);

        if (hasWildcard(v)) {   // "1.21.x": the components before the wildcard must match
            if (!op.isEmpty() && !op.equals("=")) return null;
            if (target == null) return null;
            String[] parts = v.split("\\.", -1);
            for (int i = 0; i < parts.length; i++) {
                if (isWildcard(parts[i])) {
                    for (int k = i; k < parts.length; k++) if (!isWildcard(parts[k])) return null;
                    return Boolean.TRUE;
                }
                if (!parts[i].matches("\\d{1,9}")) return null;
                if (target.comp(i) != Integer.parseInt(parts[i])) return Boolean.FALSE;
            }
            return Boolean.TRUE;
        }

        Sem want = Sem.parse(v);
        if (want == null || target == null) {   // not a numbered version: Fabric compares those as plain text
            return op.isEmpty() || op.equals("=") ? (Boolean) version.equals(v) : null;
        }
        int c = target.compareTo(want);
        return switch (op) {
            case "", "=" -> c == 0;
            case ">=" -> c >= 0;
            case "<=" -> c <= 0;
            case ">" -> c > 0;
            case "<" -> c < 0;
            case "~" -> c >= 0 && target.compareTo(new Sem(new int[]{want.comp(0), want.comp(1) + 1}, "")) < 0;
            case "^" -> c >= 0 && target.compareTo(new Sem(new int[]{want.comp(0) + 1}, "")) < 0;
            default -> null;
        };
    }

    private static boolean hasWildcard(String v) {
        for (String part : v.split("\\.", -1)) if (isWildcard(part)) return true;
        return false;
    }

    private static boolean isWildcard(String part) { return part.equals("x") || part.equals("X") || part.equals("*"); }

    /** A semantic version: numeric components, optional pre-release ("" = lowest possible), build metadata ignored. */
    record Sem(int[] comps, String pre) {
        static Sem parse(String s) {
            String t = s.strip();
            int plus = t.indexOf('+');
            if (plus >= 0) t = t.substring(0, plus);
            String pre = null;
            int dash = t.indexOf('-');
            if (dash >= 0) { pre = t.substring(dash + 1); t = t.substring(0, dash); }
            if (t.isEmpty()) return null;
            String[] parts = t.split("\\.", -1);
            int[] c = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                if (!parts[i].matches("\\d{1,9}")) return null;
                c[i] = Integer.parseInt(parts[i]);
            }
            return new Sem(c, pre);
        }

        int comp(int i) { return i < comps.length ? comps[i] : 0; }

        int compareTo(Sem o) {
            for (int i = 0; i < Math.max(comps.length, o.comps.length); i++) {
                int c = Integer.compare(comp(i), o.comp(i));
                if (c != 0) return c;
            }
            if (pre == null || o.pre == null) return pre == null ? (o.pre == null ? 0 : 1) : -1;
            if (pre.isEmpty() || o.pre.isEmpty()) return pre.isEmpty() ? (o.pre.isEmpty() ? 0 : -1) : 1;
            String[] a = pre.split("\\.", -1), b = o.pre.split("\\.", -1);
            for (int i = 0; i < Math.min(a.length, b.length); i++) {
                boolean an = a[i].matches("\\d{1,9}"), bn = b[i].matches("\\d{1,9}");
                int c = an && bn ? Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]))
                        : an ? -1 : bn ? 1 : a[i].compareTo(b[i]);
                if (c != 0) return c;
            }
            return Integer.compare(a.length, b.length);
        }
    }
}
