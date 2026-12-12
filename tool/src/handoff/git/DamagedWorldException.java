package handoff.git;

import java.util.List;

/**
 * The world at a commit lacks files every world has ({@code lock.properties}, {@code pack.properties}), so the
 * tool must never reset to it, build on it or read its lock (a missing lock would parse as FREE). See D-021.
 */
public final class DamagedWorldException extends GitException {
    private final String commit;
    private final List<String> missing;

    public DamagedWorldException(String commit, List<String> missing) {
        super("the world at " + commit + " is missing " + String.join(", ", missing), null);
        this.commit = commit;
        this.missing = List.copyOf(missing);
    }

    public String commit() { return commit; }

    public List<String> missing() { return missing; }

    @Override public String friendly() { return "The shared world on GitHub looks damaged"; }

    /** Plain-language detail for the window. */
    public String explanation() {
        String shortSha = commit.length() > 10 ? commit.substring(0, 10) : commit;
        return "The version of the world on GitHub (" + shortSha + ") is missing " + String.join(" and ", missing)
                + ", which every world has. Play didn't use it: the world on this computer was left as it is, "
                + "and nothing was uploaded.\n\nOlder versions are still on GitHub, so it can be repaired. "
                + "Don't press Play again until it is.";
    }
}
