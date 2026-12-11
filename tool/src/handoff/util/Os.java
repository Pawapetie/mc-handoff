package handoff.util;

import java.util.Locale;

/** Operating-system helpers. */
public final class Os {
    private Os() {}

    private static final String NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

    public static boolean isWindows() { return NAME.contains("win"); }

    public static boolean isMac() { return NAME.contains("mac") || NAME.contains("darwin"); }

    /** Path to the java executable of the JVM we are running in (never the one on PATH). */
    public static String currentJava() {
        String home = System.getProperty("java.home");
        String exe = isWindows() ? "java.exe" : "java";
        return java.nio.file.Path.of(home, "bin", exe).toString();
    }
}
