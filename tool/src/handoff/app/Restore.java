package handoff.app;

import handoff.core.Config;
import handoff.core.Version;
import handoff.git.DamagedWorldException;
import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.util.Log;
import handoff.util.Times;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Admin command: put an earlier version of the world back (D-032), from a snapshot file on this computer
 * ({@link Snapshot}) or from one of the save points still in the history on GitHub.
 * <ul>
 *   <li>Only while the world is FREE, like add-player: a commit on top of a session would stop that host's server.</li>
 *   <li>One fresh commit on top of the current version: the old version's files, except {@code lock.properties}
 *       (the current one) and the player list in {@code pack.properties} (the current one, so nobody added since is
 *       locked out). The version it replaces stays a save point, so a restore can itself be undone.</li>
 *   <li>Without {@code --yes} it only says what it would do (nothing is pushed).</li>
 *   <li>A failed push is decided from {@code ls-remote} only, with no journal; running it again is safe (a restore
 *       that already happened is recognised and not repeated).</li>
 * </ul>
 * The caller must make sure no Play window runs on this computer (Main takes the instance lock).
 */
public final class Restore {
    private Restore() {}

    public enum Result {
        LISTED, DRY_RUN, RESTORED, ALREADY_RESTORED,
        BUSY, MY_SESSION, NO_LOCAL_COPY, WRONG_WORLD, UPDATE_TOOL, NOT_FOUND, DAMAGED_TARGET, UNKNOWN
    }

    public record Outcome(Result result, String message) {}

    /** Where a bundle's commit is put in the clone while restoring. */
    static final String RESTORE_REF = "refs/handoff/restore";
    private static final Pattern SHA = Pattern.compile("[0-9a-fA-F]{7,40}");
    private static final Duration PUSH_TIMEOUT = Duration.ofMinutes(2);
    private static final int ATTEMPTS = 3;

    public static Outcome run(Config cfg, String target, boolean apply, Log log) throws GitException, IOException {
        return run(cfg, target, apply, log, () -> { });
    }

    /** {@code beforePush} runs just before each push attempt (tests use it to simulate a race). */
    public static Outcome run(Config cfg, String target, boolean apply, Log log, Runnable beforePush)
            throws GitException, IOException {
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (!repo.exists())
            return new Outcome(Result.NO_LOCAL_COPY, "This computer doesn't have a copy of the world yet. Press Play once, then try again.");
        if (!cfg.worldRepoUrl.isBlank() && !WorldRepo.sameRepoUrl(repo.originUrl(), cfg.worldRepoUrl))
            return new Outcome(Result.WRONG_WORLD, "This computer's copy of the world (" + cfg.worldDir + ") comes from "
                    + repo.originUrl() + ", not " + cfg.worldRepoUrl + ". Press Play to see how to switch.");
        repo.fetch();
        String tip = repo.originMain();
        if (tip == null) throw new GitException("the world repo on GitHub is empty (run init-world first)", null);
        repo.requireIntact(tip);

        if (target == null || target.isBlank()) return new Outcome(Result.LISTED, choices(cfg, repo, tip));
        try {
            Target t = resolve(cfg, repo, tip, target.strip());
            if (t == null)
                return new Outcome(Result.NOT_FOUND, "'" + target + "' is neither a snapshot file nor a save point in the "
                        + "world's history on GitHub. Run 'restore' alone to see the choices.");
            try {
                repo.requireIntact(t.commit);
            } catch (DamagedWorldException e) {
                return new Outcome(Result.DAMAGED_TARGET, t.label + " isn't a complete world (it has no "
                        + String.join(" or ", e.missing()) + "). Nothing was changed.");
            }
            if (Version.compare(Version.TOOL, Pack.read(repo, t.commit).toolMinVersion()) < 0)
                return new Outcome(Result.UPDATE_TOOL, t.label + " was saved by a newer version of the Play tool. "
                        + "Update the tool (press Play once while online), then try again.");
            return restore(cfg, repo, t, apply, log, beforePush);
        } finally {
            repo.deleteRef(RESTORE_REF);
        }
    }

    private record Target(String commit, String label) {}

    /** A snapshot file (a path, or a name in the snapshots folder), or a commit on {@code main}'s first-parent history. */
    private static Target resolve(Config cfg, WorldRepo repo, String tip, String target) throws GitException, IOException {
        Path file = null;
        try {
            file = Path.of(target);
            if (!Files.isRegularFile(file)) file = cfg.snapshotsDir().resolve(target);
        } catch (java.nio.file.InvalidPathException ignored) { }
        if (file != null && Files.isRegularFile(file)) {
            Map<String, String> heads = repo.bundleHeads(file);
            String ref = heads.containsKey(Snapshot.REF) ? Snapshot.REF : heads.keySet().stream().findFirst().orElse(null);
            if (ref == null) return null;
            repo.fetchBundle(file, ref, RESTORE_REF);
            String commit = repo.revParse(RESTORE_REF);
            if (commit == null) return null;
            WorldRepo.LogEntry e = repo.firstParentLog(commit).getFirst();
            return new Target(commit, "The snapshot " + file.getFileName() + " (\"" + e.subject() + "\", "
                    + Times.localDayHm(e.when()) + ")");
        }
        if (!SHA.matcher(target).matches()) return null;
        String want = target.toLowerCase(Locale.ROOT);
        for (WorldRepo.LogEntry e : repo.firstParentLog(tip))
            if (e.sha().startsWith(want))
                return new Target(e.sha(), "The save point " + e.sha().substring(0, 7) + " (\"" + e.subject() + "\", "
                        + Times.localDayHm(e.when()) + ")");
        return null;
    }

    private static Outcome restore(Config cfg, WorldRepo repo, Target t, boolean apply, Log log, Runnable beforePush)
            throws GitException {
        String targetTree = repo.treeOf(t.commit);
        String targetPack = repo.readFile(t.commit, WorldRepo.PACK_FILE);
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            if (attempt > 1) repo.fetch();
            String tip = repo.originMain();
            repo.requireIntact(tip);
            String lockText = repo.readFile(tip, WorldRepo.LOCK_FILE);
            LockInfo lock = LockInfo.parse(lockText);
            Pack now = Pack.read(repo, tip);
            if (lock.protocol > Version.PROTOCOL || Version.compare(Version.TOOL, now.toolMinVersion()) < 0)
                return new Outcome(Result.UPDATE_TOOL, "The world was saved by a newer version of the Play tool. "
                        + "Update the tool (press Play once while online), then try again.");
            if (lock.state != LockInfo.State.FREE) {
                if (lock.holderId.equals(cfg.machineId))
                    return new Outcome(Result.MY_SESSION, "This computer still has an unfinished session. "
                            + "Press Play to finish it, then try again.");
                String who = lock.holderName.isBlank() ? "Someone" : lock.holderName;
                return new Outcome(Result.BUSY, who + " is " + (lock.state == LockInfo.State.SAVING ? "saving" : "playing")
                        + " right now. Try again when the world is free (nothing was changed).");
            }

            // The old version's files, with today's lock and today's player list.
            String tree = repo.treeWithFiles(targetTree, Map.of(
                    WorldRepo.LOCK_FILE, lockText,
                    WorldRepo.PACK_FILE, AddPlayer.withPlayers(targetPack, now.players())));
            WorldRepo.LogEntry current = repo.firstParentLog(tip).getFirst();
            String currentLabel = "\"" + current.subject() + "\" (" + Times.localDayHm(current.when()) + ", "
                    + tip.substring(0, 7) + ")";
            if (tree.equals(repo.treeOf(tip)))
                return new Outcome(Result.ALREADY_RESTORED, t.label + " is already the world on GitHub. Nothing to do.");
            if (!apply)
                return new Outcome(Result.DRY_RUN, "Would restore: " + t.label + ".\nIt replaces the world on GitHub, now "
                        + currentLabel + ". That version stays in the history (for a while) and can be restored again."
                        + "\nThe player list stays as it is now: " + String.join(", ", now.players()) + "."
                        + "\nNothing was changed. To do it, run the same command again with --yes.");

            String commit = repo.newCommit(tree, tip, "Restore " + shortLabel(t) + " — " + cfg.machineName, Instant.now());
            log.info("restore " + t.commit + ": pushing " + commit + " over " + tip + " (attempt " + attempt + ")");
            beforePush.run();
            GitResult r = repo.push(commit, tip, PUSH_TIMEOUT);
            String remote;
            try {
                remote = repo.lsRemoteMain();
            } catch (GitException e) {
                log.warn("restore: push result unknown: " + r + " / " + e.getMessage());
                return new Outcome(Result.UNKNOWN, "Couldn't reach GitHub to check whether it worked. Run the same "
                        + "command again later; it never restores twice.");
            }
            if (commit.equals(remote)) {
                log.info("restore " + t.commit + ": APPLIED as " + commit);
                return new Outcome(Result.RESTORED, "Restored: " + t.label + ".\nThe next time anyone presses Play, they "
                        + "get this version (their Server mods and Server settings folders follow by themselves).\n"
                        + "To undo it, restore " + tip.substring(0, 7) + ", the version it replaced: " + currentLabel + ".");
            }
            if (tip.equals(remote)) throw new GitException("pushing to GitHub failed", r);
            log.info("restore: the world changed meanwhile (now " + remote + "); re-reading");
        }
        return new Outcome(Result.BUSY, "The world kept changing on GitHub. Try again in a minute (nothing was changed).");
    }

    private static String shortLabel(Target t) {
        return t.label.startsWith("The snapshot ") ? "snapshot " + t.label.substring("The snapshot ".length()).split(" ")[0]
                : "save point " + t.commit.substring(0, 7);
    }

    /** What `restore` without a target lists: the save points on GitHub and the snapshot files here. */
    static String choices(Config cfg, WorldRepo repo, String tip) throws GitException, IOException {
        StringBuilder sb = new StringBuilder("Save points in the world's history on GitHub (newest first):\n");
        for (HistoryTrim.SavePoint p : HistoryTrim.savePointList(repo, tip))
            sb.append("  ").append(p.sha(), 0, 7).append("  ").append(Times.localDayHm(p.when())).append("  ")
                    .append(p.subject()).append('\n');
        List<Path> files = Snapshot.list(cfg);
        sb.append("\nSnapshot files on this computer (").append(cfg.snapshotsDir()).append("):\n");
        if (files.isEmpty()) sb.append("  none\n");
        for (Path f : files) sb.append("  ").append(f.getFileName()).append('\n');
        sb.append("\nTo restore one: restore <save point or file name>   (shows what it would do; add --yes to do it)");
        return sb.toString();
    }
}
