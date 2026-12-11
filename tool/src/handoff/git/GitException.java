package handoff.git;

import java.util.Locale;

/** A git command failed. {@link #kind()} classifies the failure for plain-language messages. */
public final class GitException extends Exception {
    public enum Kind { NETWORK, AUTH, NOT_FOUND, TIMEOUT, OTHER }

    private final transient GitResult result;

    public GitException(String message, GitResult result) {
        super(message + (result == null ? "" : "\n" + result));
        this.result = result;
    }

    public GitResult result() { return result; }

    public Kind kind() { return classify(result); }

    public static Kind classify(GitResult r) {
        if (r == null) return Kind.OTHER;
        if (r.timedOut()) return Kind.TIMEOUT;
        String e = (r.err() + "\n" + r.out()).toLowerCase(Locale.ROOT);
        if (e.contains("permission denied (publickey)") || e.contains("authentication failed")
                || e.contains("could not read username") || e.contains("host key verification failed"))
            return Kind.AUTH;
        if (e.contains("repository not found") || e.contains("does not appear to be a git repository")
                || e.contains("not found"))
            return Kind.NOT_FOUND;
        if (e.contains("could not resolve host") || e.contains("connection timed out")
                || e.contains("operation timed out") || e.contains("network is unreachable")
                || e.contains("connection refused") || e.contains("connection reset")
                || e.contains("could not read from remote repository") || e.contains("unable to access"))
            return Kind.NETWORK;
        return Kind.OTHER;
    }

    /** One-line, non-technical explanation for the window. */
    public String friendly() {
        return switch (kind()) {
            case NETWORK -> "Can't reach GitHub. Check your internet connection.";
            case AUTH -> "GitHub refused the login. The SSH key on this computer isn't added to your GitHub account.";
            case NOT_FOUND -> "The world repository wasn't found on GitHub. Check the repo URL and that you were added to it.";
            case TIMEOUT -> "GitHub took too long to answer. The connection may be slow or down.";
            case OTHER -> "A git command failed (see Details).";
        };
    }
}
