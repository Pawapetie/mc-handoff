package handoff.core;

import handoff.lock.LockInfo;

/**
 * Recovery analysis (DESIGN.md §6). Pure function of: the local journal (after its in-flight pushes were
 * resolved against GitHub), GitHub's current main + lock, whether the server process is still alive,
 * and whether the working tree has changes.
 */
public final class Recovery {
    private Recovery() {}

    public enum Case {
        /** Nothing to recover. */
        NONE,
        /** Our acquire never reached GitHub (or was superseded before the server ran): just forget the journal. */
        ACQUIRE_NEVER_LANDED,
        /** Journal unreadable and nothing points to an active session: drop it (backing up a dirty tree). */
        DISCARD_INVALID_JOURNAL,
        /** No session, but the working tree has unpublished changes: back up, then reset. */
        DIRTY_WITHOUT_SESSION,
        /** We still hold the lock and the server process is alive: reattach. */
        MINE_SERVER_ALIVE,
        /** We still hold the lock but the server is gone (power cut / crash): Continue or Discard. */
        MINE_SERVER_DEAD,
        /** We were publishing; the final commit has not landed yet: re-push the identical sha. */
        MINE_PUBLISH_PENDING,
        /** The final commit already landed: just finish locally. */
        PUBLISH_DONE,
        /** Someone else took over while we were gone: back up our session, reset to theirs. */
        LOST_TO_OTHER,
        /** GitHub says we hold the lock but our journal is missing/invalid: rebuild from GitHub. */
        ORPHAN_REMOTE_MINE
    }

    /**
     * @param status      journal load status
     * @param j           the journal (VALID only; after resolving in-flight pushes)
     * @param remoteTip   GitHub's main sha right now (null if the repo has no main)
     * @param remoteLock  lock.properties at remoteTip
     * @param myId        this machine's id
     * @param serverAlive the server process from the journal is still running and answering
     * @param dirty       the working tree differs from HEAD
     */
    public static Case analyze(Journal.Status status, Journal j, String remoteTip, LockInfo remoteLock,
                               String myId, boolean serverAlive, boolean dirty) {
        boolean remoteSaysMe = remoteLock != null && remoteLock.heldBy(myId);
        if (status != Journal.Status.VALID) {
            if (remoteSaysMe) return Case.ORPHAN_REMOTE_MINE;
            if (status == Journal.Status.INVALID) return Case.DISCARD_INVALID_JOURNAL;
            return dirty ? Case.DIRTY_WITHOUT_SESSION : Case.NONE;
        }
        if (remoteTip == null) return Case.LOST_TO_OTHER;
        if (!j.finalSha.isEmpty() && remoteTip.equals(j.finalSha)) return Case.PUBLISH_DONE;
        boolean mine = remoteTip.equals(j.lastPushed) || j.inflight.contains(remoteTip);
        if (j.phase == Journal.Phase.ACQUIRING) {
            if (remoteTip.equals(j.base) && j.lastPushed.equals(j.base)) return Case.ACQUIRE_NEVER_LANDED;
            // The server never ran in this session, so a clean tree means there is nothing to keep.
            if (!mine && !dirty) return Case.ACQUIRE_NEVER_LANDED;
        }
        if (!mine) return Case.LOST_TO_OTHER;
        if (j.phase == Journal.Phase.PUBLISHING && !j.finalSha.isEmpty()) return Case.MINE_PUBLISH_PENDING;
        return serverAlive ? Case.MINE_SERVER_ALIVE : Case.MINE_SERVER_DEAD;
    }
}
