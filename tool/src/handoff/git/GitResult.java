package handoff.git;

import java.util.List;

/** Result of one git invocation. */
public record GitResult(List<String> args, int exit, String out, String err, boolean timedOut) {
    public boolean ok() { return exit == 0 && !timedOut; }

    @Override public String toString() {
        return "git " + String.join(" ", args) + " -> exit " + exit + (timedOut ? " (TIMED OUT)" : "")
                + (err.isBlank() ? "" : "\n" + err.strip());
    }
}
