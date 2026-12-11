package handoff.test;

import java.util.Arrays;
import java.util.Objects;

/** Tiny assertion helpers. */
public final class Assert {
    private Assert() {}

    public static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void eq(Object expected, Object actual, String msg) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError(msg + "\n  expected: " + expected + "\n  actual:   " + actual);
    }

    public static void ne(Object a, Object b, String msg) {
        if (Objects.equals(a, b)) throw new AssertionError(msg + " (both " + a + ")");
    }

    public static void bytesEq(byte[] expected, byte[] actual, String msg) {
        if (!Arrays.equals(expected, actual))
            throw new AssertionError(msg + " (lengths " + expected.length + " vs " + (actual == null ? "null" : actual.length) + ")");
    }

    public static void contains(String haystack, String needle, String msg) {
        if (haystack == null || !haystack.contains(needle))
            throw new AssertionError(msg + "\n  expected to contain: " + needle + "\n  actual: " + haystack);
    }
}
