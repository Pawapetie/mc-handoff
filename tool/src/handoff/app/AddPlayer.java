package handoff.app;

import handoff.core.Config;
import handoff.core.Version;
import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.util.Log;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Admin command: add a Minecraft username to {@code players=} in the world repo's pack.properties, so the next
 * host whitelists it (DESIGN.md §2 "Whitelist", D-020).
 * <ul>
 *   <li>Only while the lock is FREE: a commit on top of someone's session would make their next heartbeat
 *       lease fail and stop their server.</li>
 *   <li>One fresh commit = the remote tip's tree with only pack.properties replaced (temporary index; the local
 *       index and working tree are never touched), pushed with a lease on the tip that was read.</li>
 *   <li>A failed push is decided from {@code ls-remote} only. No journal: nothing local depends on the result,
 *       and running the command again is safe (an already-listed name is a no-op).</li>
 * </ul>
 * The caller must make sure no Play window runs on this computer (Main takes the instance lock).
 */
public final class AddPlayer {
    private AddPlayer() {}

    public enum Result { ADDED, ALREADY_LISTED, BUSY, MY_SESSION, NO_LOCAL_COPY, WRONG_WORLD, UPDATE_TOOL, UNKNOWN }

    public record Outcome(Result result, String message) {}

    /** Java Edition usernames: 3–16 letters, digits or underscores. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final Duration PUSH_TIMEOUT = Duration.ofMinutes(2);
    private static final int ATTEMPTS = 3;

    public static Outcome run(Config cfg, String name, Log log) throws GitException {
        return run(cfg, name, log, () -> { });
    }

    /** {@code beforePush} runs just before each push attempt (tests use it to simulate a race). */
    public static Outcome run(Config cfg, String name, Log log, Runnable beforePush) throws GitException {
        String player = name == null ? "" : name.strip();
        if (!NAME.matcher(player).matches())
            throw new IllegalArgumentException("'" + player + "' isn't a valid Minecraft Java username "
                    + "(3 to 16 letters, digits or underscores).");
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (!repo.exists())
            return new Outcome(Result.NO_LOCAL_COPY,
                    "This computer doesn't have a copy of the world yet. Press Play once, then try again.");
        if (!cfg.worldRepoUrl.isBlank() && !WorldRepo.sameRepoUrl(repo.originUrl(), cfg.worldRepoUrl))
            return new Outcome(Result.WRONG_WORLD, "This computer's copy of the world (" + cfg.worldDir
                    + ") comes from " + repo.originUrl() + ", not " + cfg.worldRepoUrl + ". Press Play to see how to switch.");

        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            repo.fetch();
            String tip = repo.originMain();
            if (tip == null) throw new GitException("the world repo on GitHub is empty (run init-world first)", null);
            repo.requireIntact(tip);   // a tip without lock.properties would read as FREE (D-021)
            String lockText = repo.readFile(tip, WorldRepo.LOCK_FILE);
            String packText = repo.readFile(tip, WorldRepo.PACK_FILE);
            LockInfo lock = LockInfo.parse(lockText);
            Pack pack = Pack.parse(packText);
            if (lock.protocol > Version.PROTOCOL || Version.compare(Version.TOOL, pack.toolMinVersion()) < 0)
                return new Outcome(Result.UPDATE_TOOL, "The world was saved by a newer version of the Play tool. "
                        + "Update the tool (press Play once while online), then try again.");
            for (String p : pack.players()) {
                if (p.equalsIgnoreCase(player))
                    return new Outcome(Result.ALREADY_LISTED, p + " is already on the player list. Nothing to do.");
            }
            if (lock.state != LockInfo.State.FREE) {
                if (lock.holderId.equals(cfg.machineId))
                    return new Outcome(Result.MY_SESSION, "This computer still has an unfinished session. "
                            + "Press Play to finish it, then try again.");
                String who = lock.holderName.isBlank() ? "Someone" : lock.holderName;
                return new Outcome(Result.BUSY, who + " is " + (lock.state == LockInfo.State.SAVING ? "saving" : "playing")
                        + " right now. Try again when the world is free (nothing was changed).");
            }

            List<String> players = new ArrayList<>(pack.players());
            players.add(player);
            String commit = repo.commitWithFile(repo.treeOf(tip), WorldRepo.PACK_FILE, withPlayers(packText, players), tip,
                    "Add player " + player + " — " + cfg.machineName, Instant.now());
            log.info("add-player " + player + ": pushing " + commit + " over " + tip + " (attempt " + attempt + ")");
            beforePush.run();
            GitResult r = repo.push(commit, tip, PUSH_TIMEOUT);
            String remote;
            try {
                remote = repo.lsRemoteMain();
            } catch (GitException e) {
                log.warn("add-player " + player + ": push result unknown: " + r + " / " + e.getMessage());
                return new Outcome(Result.UNKNOWN, "Couldn't reach GitHub to check whether it worked. "
                        + "Run the same command again later; it never adds a name twice.");
            }
            if (commit.equals(remote)) {
                log.info("add-player " + player + ": APPLIED");
                return new Outcome(Result.ADDED, "Added " + player + ". The next time anyone hosts, "
                        + player + " is put on the whitelist and can join.");
            }
            if (tip.equals(remote)) throw new GitException("pushing to GitHub failed", r);
            log.info("add-player " + player + ": the world changed meanwhile (now " + remote + "); re-reading");
        }
        return new Outcome(Result.BUSY, "The world kept changing on GitHub. Try again in a minute (nothing was changed).");
    }

    /**
     * pack.properties text with its {@code players=} line set to {@code players}. Every other line is kept
     * byte for byte; a missing line is appended, and any duplicate {@code players=} lines are dropped.
     */
    public static String withPlayers(String packText, List<String> players) {
        String line = "players=" + String.join(",", players);
        String[] lines = packText.split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean done = false;
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            boolean last = i == lines.length - 1;
            if (isPlayersLine(raw)) {
                if (!done) { out.append(line); done = true; if (!last) out.append('\n'); }
                continue;
            }
            out.append(raw);
            if (!last) out.append('\n');
        }
        if (!done) {
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static boolean isPlayersLine(String raw) {
        String t = raw.strip();
        if (t.startsWith("#")) return false;
        int eq = t.indexOf('=');
        return eq > 0 && t.substring(0, eq).strip().equals("players");   // case-sensitive, like Props
    }

    /** Exit code for the command line: 0 when the name is on the list afterwards. */
    public static int exitCode(Result r) {
        return (r == Result.ADDED || r == Result.ALREADY_LISTED) ? 0 : 1;
    }
}
