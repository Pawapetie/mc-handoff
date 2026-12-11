package handoff.lock;

/**
 * Result of a compare-and-swap push, decided only from GitHub's actual state (DESIGN.md §4.4).
 *
 * @param kind   what happened
 * @param remote the remote main sha observed while resolving (may be null)
 * @param detail human-readable detail for logs
 */
public record PushOutcome(Kind kind, String remote, String detail) {
    public enum Kind {
        /** GitHub now points at our commit. */
        APPLIED,
        /** GitHub still points at our lease value; nothing changed; safe to retry. */
        NOT_APPLIED,
        /** GitHub points somewhere else: someone else took the lock. */
        LOST,
        /** Could not even ask GitHub (network down). In-flight sha kept for later resolution. */
        UNKNOWN
    }

    public boolean applied() { return kind == Kind.APPLIED; }

    public static PushOutcome applied(String remote) { return new PushOutcome(Kind.APPLIED, remote, ""); }
}
