package handoff.lock;

import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.util.Log;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps the world's history on GitHub short (DESIGN.md §4.6, D-030): after every publish, only the newest
 * {@code keep} save points stay in {@code main}'s history.
 * <ul>
 *   <li><b>Save point</b> = a run of consecutive commits holding the same world, mods and settings (the same
 *       {@code server/} and {@code pack/} trees). Lock-only commits, released-unchanged sessions and add-player
 *       don't make one, so they never push out a real restore point.</li>
 *   <li>The kept commits are re-created oldest first with only their parent changed (the oldest gets none): tree,
 *       author, dates and message stay byte for byte. The world files are already on GitHub, but git chooses what
 *       to upload by commit ancestry, and the rebuilt chain shares none with GitHub's: without help it would send
 *       every file of the kept save points again (175 MiB on 2026-12-13). A reachability bitmap lets git see the
 *       exact set GitHub has, so only the rebuilt commits go up (a few hundred bytes), but git uses it only if
 *       GitHub's tip is in the bitmapped pack, and that tip is always the commit just published. So the trim first
 *       repacks this copy with a bitmap (6.5 s after a 5-hour session on the laptop; it also drops what the previous
 *       trim left behind here), then counts what the push would send and stands back if that is more than the
 *       rebuilt commits.</li>
 *   <li>One compare-and-swap push expecting the commit just published. Journal-free, like add-player (D-020):
 *       whatever happens, both histories hold the same world, so an unknown outcome is simply left for the next
 *       session's trim. {@code main} never returns to an old sha: the new tip carries the just-published (unique)
 *       tree on a parent chain that never existed before.</li>
 * </ul>
 */
public final class HistoryTrim {
    private HistoryTrim() {}

    public enum Result {
        /** Nothing older than the kept save points: no push. */
        NOTHING_TO_DO,
        /** GitHub now has the short history (local refs moved too). */
        TRIMMED,
        /** GitHub still has the long history (the push failed); the next session tries again. */
        NOT_APPLIED,
        /** Someone moved the world meanwhile (e.g. pressed Play); left alone. */
        MOVED_ON,
        /** Couldn't ask GitHub what happened; the next session sorts it out. */
        UNKNOWN,
        /** Refused to rewrite (merge commit, undecodable commit, a push that would re-upload world files, off). */
        SKIPPED
    }

    public record Outcome(Result result, String newTip, int savePointsBefore, int commitsDropped, String detail) {
        @Override public String toString() {
            return result + (newTip == null ? "" : " " + newTip) + " (save points " + savePointsBefore + ", dropped "
                    + commitsDropped + " commits)" + (detail.isBlank() ? "" : ": " + detail);
        }
    }

    /** A save point as people see it: the commit that made that world state, with its time and subject. */
    public record SavePoint(String sha, Instant when, String subject) {}

    // ------------------------------------------------------------------ pure parts (unit-tested)

    /** How many save points a chain holds (fingerprints newest first). */
    public static int savePoints(List<String> fingerprints) {
        int n = 0;
        for (int i = 0; i < fingerprints.size(); i++)
            if (i == 0 || !fingerprints.get(i).equals(fingerprints.get(i - 1))) n++;
        return n;
    }

    /**
     * How many of the newest commits to keep so that exactly the newest {@code keep} save points stay
     * (fingerprints newest first). Returns the chain's length when nothing would be dropped, or when {@code keep}
     * is 0 or less (trimming switched off).
     */
    public static int keepCount(List<String> fingerprints, int keep) {
        if (keep <= 0) return fingerprints.size();
        int groups = 0;
        for (int i = 0; i < fingerprints.size(); i++) {
            if (i == 0 || !fingerprints.get(i).equals(fingerprints.get(i - 1))) groups++;
            if (groups > keep) return i;
        }
        return fingerprints.size();
    }

    /**
     * A raw commit object with its parents replaced by {@code parent} (null: a root commit). Signature headers are
     * dropped (they would no longer match); every other byte stays.
     */
    public static String withParent(String raw, String parent) {
        int split = raw.indexOf("\n\n");
        if (split < 0 || !raw.startsWith("tree ")) throw new IllegalArgumentException("not a commit object");
        String[] header = raw.substring(0, split).split("\n", -1);
        StringBuilder out = new StringBuilder(raw.length());
        out.append(header[0]).append('\n');
        if (parent != null) out.append("parent ").append(parent).append('\n');
        boolean inSignature = false;
        for (int i = 1; i < header.length; i++) {
            String line = header[i];
            if (inSignature && line.startsWith(" ")) continue;
            inSignature = false;
            if (line.startsWith("parent ")) continue;
            if (line.startsWith("gpgsig ") || line.startsWith("gpgsig-sha256 ")) { inSignature = true; continue; }
            out.append(line).append('\n');
        }
        out.setLength(out.length() - 1);   // the header's last newline is part of the "\n\n" kept below
        return out.append(raw.substring(split)).toString();
    }

    /** The save points of {@code tip}'s history, newest first (each shown as the commit that made that state). */
    public static List<SavePoint> savePointList(WorldRepo repo, String tip) throws GitException {
        List<WorldRepo.LogEntry> chain = repo.firstParentLog(tip);
        List<String> fps = repo.worldFingerprints(chain.stream().map(WorldRepo.LogEntry::sha).toList());
        List<SavePoint> out = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            boolean lastOfGroup = i == chain.size() - 1 || !fps.get(i).equals(fps.get(i + 1));
            WorldRepo.LogEntry e = chain.get(i);
            if (lastOfGroup) out.add(new SavePoint(e.sha(), e.when(), e.subject()));
        }
        return out;
    }

    public static int countSavePoints(WorldRepo repo, String tip) throws GitException {
        List<WorldRepo.LogEntry> chain = repo.firstParentLog(tip);
        return savePoints(repo.worldFingerprints(chain.stream().map(WorldRepo.LogEntry::sha).toList()));
    }

    // ------------------------------------------------------------------ the trim

    public static Outcome run(WorldRepo repo, String tip, int keep, Duration pushTimeout, Log log) {
        return run(repo, tip, keep, pushTimeout, log, () -> { });
    }

    /**
     * Trim {@code main} on GitHub, which must point at {@code tip} (the commit this computer just published).
     * Never throws: the session is already saved, so any problem is only logged and left for the next session.
     * {@code beforePush} runs just before the push (tests use it to simulate a race).
     */
    public static Outcome run(WorldRepo repo, String tip, int keep, Duration pushTimeout, Log log, Runnable beforePush) {
        try {
            return trim(repo, tip, keep, pushTimeout, log, beforePush);
        } catch (Exception e) {
            if (log != null) log.warn("history trim failed: " + e.getMessage());
            return new Outcome(Result.SKIPPED, null, 0, 0, String.valueOf(e.getMessage()));
        }
    }

    private static Outcome trim(WorldRepo repo, String tip, int keep, Duration pushTimeout, Log log, Runnable beforePush)
            throws GitException {
        if (keep <= 0) return new Outcome(Result.SKIPPED, null, 0, 0, "trimming is switched off");
        List<WorldRepo.LogEntry> chain = repo.firstParentLog(tip);
        List<String> shas = chain.stream().map(WorldRepo.LogEntry::sha).toList();
        List<String> fps = repo.worldFingerprints(shas);
        int before = savePoints(fps);
        int k = keepCount(fps, keep);
        if (k >= chain.size()) return new Outcome(Result.NOTHING_TO_DO, null, before, 0, "");
        for (int i = 0; i < k; i++)
            if (chain.get(i).parents().size() > 1)
                return new Outcome(Result.SKIPPED, null, before, 0, "merge commit " + chain.get(i).sha() + " in the history");

        // One pack with a bitmap that includes GitHub's tip, so the push sends only the rebuilt commits.
        long t0 = System.nanoTime();
        repo.writeBitmap();
        if (log != null) log.info("history trim: packed this copy with a bitmap in " + (System.nanoTime() - t0) / 1_000_000 + " ms");

        // Re-create the kept commits, oldest first, each on top of the previous one (the oldest becomes a root).
        String parent = null;
        for (int i = k - 1; i >= 0; i--) {
            String sha = shas.get(i);
            String raw = repo.rawCommit(sha);
            if (raw.indexOf('�') >= 0)
                return new Outcome(Result.SKIPPED, null, before, 0, "commit " + sha + " isn't plain UTF-8");
            String rebuilt = repo.writeRawCommit(withParent(raw, parent));
            String originalTree = raw.substring("tree ".length(), raw.indexOf('\n')).strip();
            if (!repo.treeOf(rebuilt).equals(originalTree))
                return new Outcome(Result.SKIPPED, null, before, 0, "rebuilt commit has a different tree: " + sha);
            parent = rebuilt;
        }
        String newTip = parent;
        Set<String> old = new HashSet<>(shas);
        if (old.contains(newTip))   // can't happen: the parent chain changed. Never push an old sha (ABA).
            return new Outcome(Result.SKIPPED, null, before, 0, "rebuilt tip equals an existing commit");
        int dropped = chain.size() - k;

        // Upload only the k rebuilt commits, never the world files again (see the class comment).
        long toSend = repo.objectsToSend(newTip, tip);
        if (toSend < 0 || toSend > k)
            return new Outcome(Result.SKIPPED, null, before, 0, "the push would upload " + toSend
                    + " objects, not just the " + k + " rebuilt commits");
        if (log != null) log.info("history trim: keeping " + k + " of " + chain.size() + " commits (" + keep + " of "
                + before + " save points); pushing " + newTip + " over " + tip + " (" + toSend + " objects)");

        beforePush.run();
        GitResult r = repo.push(newTip, tip, pushTimeout);
        String remote;
        if (r.ok()) {
            remote = newTip;
        } else {
            try {
                remote = repo.lsRemoteMain();
            } catch (GitException e) {
                return new Outcome(Result.UNKNOWN, newTip, before, dropped, r + " / " + e.getMessage());
            }
        }
        if (Objects.equals(remote, newTip)) {
            // Same tree as the tip, so moving the refs leaves the index and working tree exactly as they are.
            repo.updateRef(WorldRepo.ORIGIN_MAIN, newTip);
            if (!repo.updateRef(WorldRepo.MAIN, newTip, tip) && log != null)
                log.info("history trim: local main wasn't at " + tip + "; left for the next Play to reset");
            return new Outcome(Result.TRIMMED, newTip, before, dropped, "");
        }
        if (Objects.equals(remote, tip)) return new Outcome(Result.NOT_APPLIED, newTip, before, dropped, r.toString());
        return new Outcome(Result.MOVED_ON, newTip, before, dropped, "GitHub is now at " + remote);
    }
}
