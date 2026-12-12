package handoff.core;

/** Tool version and protocol constants, plus dotted-version comparison. */
public final class Version {
    private Version() {}

    /** Version of this tool. Bump on releases; worlds can require a minimum via pack.properties. */
    public static final String TOOL = "0.2.0";

    /** Lock protocol version understood by this tool (lock.properties "protocol"). */
    public static final int PROTOCOL = 1;

    /** Compare "1.2.3"-style versions; missing/garbage parts count as 0. */
    public static int compare(String a, String b) {
        String[] x = (a == null ? "" : a).split("\\.");
        String[] y = (b == null ? "" : b).split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(num(x, i), num(y, i));
            if (c != 0) return c;
        }
        return 0;
    }

    private static int num(String[] parts, int i) {
        if (i >= parts.length) return 0;
        try { return Integer.parseInt(parts[i].replaceAll("[^0-9]", "")); } catch (NumberFormatException e) { return 0; }
    }
}
