package handoff.app;

import handoff.core.Config;
import handoff.core.WorldSize;
import handoff.git.GitException;
import handoff.git.WorldRepo;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.util.Log;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Admin command: keep the latest saved world as one file on this computer (D-031), so it can be restored long
 * after it has left the history on GitHub (which keeps only the newest save points, DESIGN.md §4.6).
 * <ul>
 *   <li>Read-only for the world repo: it fetches, then writes a bundle file into {@code <data>/snapshots/}.</li>
 *   <li>It saves the newest FREE commit of {@code main}'s history, so it also works while someone is playing
 *       (their session isn't saved yet).</li>
 *   <li>The bundle holds a parentless copy of that commit (same tree, author, dates and message): exactly one
 *       world state, nothing of the history before it.</li>
 *   <li>It never deletes snapshots; above the budget it only says so.</li>
 * </ul>
 * The caller must make sure no Play window runs on this computer (Main takes the instance lock).
 */
public final class Snapshot {
    private Snapshot() {}

    public enum Result { SAVED, ALREADY_SAVED, NO_LOCAL_COPY, WRONG_WORLD }

    public record Outcome(Result result, String message, Path file) {}

    /** The ref a snapshot's commit has inside its bundle (and, briefly, in the clone while the bundle is written). */
    public static final String REF = "refs/handoff/snapshot";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC);

    public static Outcome run(Config cfg, Log log) throws GitException, IOException {
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (!repo.exists())
            return new Outcome(Result.NO_LOCAL_COPY, "This computer doesn't have a copy of the world yet. Press Play once, then try again.", null);
        if (!cfg.worldRepoUrl.isBlank() && !WorldRepo.sameRepoUrl(repo.originUrl(), cfg.worldRepoUrl))
            return new Outcome(Result.WRONG_WORLD, "This computer's copy of the world (" + cfg.worldDir + ") comes from "
                    + repo.originUrl() + ", not " + cfg.worldRepoUrl + ". Press Play to see how to switch.", null);

        repo.fetch();
        String tip = repo.originMain();
        if (tip == null) throw new GitException("the world repo on GitHub is empty (run init-world first)", null);
        repo.requireIntact(tip);
        WorldRepo.LogEntry saved = newestFree(repo, tip);
        if (saved == null) throw new GitException("no saved (FREE) version of the world in its history", null);
        repo.requireIntact(saved.sha());

        Path dir = cfg.snapshotsDir();
        Files.createDirectories(dir);
        Path file = dir.resolve("world-" + STAMP.format(saved.when()) + "Z-" + saved.sha().substring(0, 7) + ".bundle");
        if (Files.exists(file))
            return new Outcome(Result.ALREADY_SAVED, "There is already a snapshot of this save point: " + file
                    + "\n" + describe(saved) + "\n" + folderLine(cfg), file);

        String parentless = repo.writeRawCommit(HistoryTrim.withParent(repo.rawCommit(saved.sha()), null));
        Path tmp = dir.resolve(file.getFileName() + ".tmp");
        try {
            repo.updateRef(REF, parentless);
            Files.deleteIfExists(tmp);
            repo.bundleCreate(tmp, REF);
            if (!parentless.equals(repo.bundleHeads(tmp).get(REF)))
                throw new GitException("the snapshot file doesn't hold the expected version", null);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file);
            }
        } finally {
            repo.deleteRef(REF);
            Files.deleteIfExists(tmp);
        }
        log.info("snapshot " + file + " (" + Files.size(file) + " bytes) of " + saved.sha() + " as " + parentless);
        String msg = "Saved a snapshot of the world: " + file + " (" + WorldSize.size(Files.size(file)) + ")\n"
                + describe(saved) + "\n" + folderLine(cfg);
        return new Outcome(Result.SAVED, msg, file);
    }

    /** The newest commit of {@code tip}'s first-parent history whose lock is FREE (the latest saved world). */
    static WorldRepo.LogEntry newestFree(WorldRepo repo, String tip) throws GitException {
        for (WorldRepo.LogEntry e : repo.firstParentLog(tip)) {
            String lock = repo.readFile(e.sha(), WorldRepo.LOCK_FILE);
            if (lock != null && LockInfo.parse(lock).state == LockInfo.State.FREE) return e;
        }
        return null;
    }

    static String describe(WorldRepo.LogEntry e) {
        return "It holds the world as saved by \"" + e.subject() + "\" (" + handoff.util.Times.localDayHm(e.when()) + ").";
    }

    /** The snapshot files on this computer, newest name first. */
    public static List<Path> list(Config cfg) throws IOException {
        Path dir = cfg.snapshotsDir();
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> out = new ArrayList<>(s.filter(p -> p.getFileName().toString().endsWith(".bundle")).toList());
            out.sort((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()));
            return out;
        }
    }

    private static String folderLine(Config cfg) throws IOException {
        long total = 0;
        List<Path> all = list(cfg);
        for (Path p : all) total += Files.size(p);
        String line = "The snapshots folder holds " + all.size() + (all.size() == 1 ? " file, " : " files, ")
                + WorldSize.size(total) + " of " + WorldSize.size(cfg.snapshotBudgetBytes) + ".";
        if (total > cfg.snapshotBudgetBytes)
            line += " That's over the budget: delete the oldest files you no longer need (" + cfg.snapshotsDir() + ").";
        return line;
    }
}
