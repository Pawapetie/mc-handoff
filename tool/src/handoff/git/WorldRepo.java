package handoff.git;

import handoff.util.Times;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Git operations on the world repo clone. Low level and policy-free: the lock rules live in
 * {@code handoff.lock.LockProtocol}. Callers must serialise all calls on one repo (see CLAUDE.md).
 */
public final class WorldRepo {
    public static final String MAIN = "refs/heads/main";
    public static final String ORIGIN_MAIN = "refs/remotes/origin/main";
    public static final String LOCK_FILE = "lock.properties";
    public static final String PACK_FILE = "pack.properties";
    /** Files every world commit has (init-world creates them; sessions never delete them). */
    public static final List<String> ESSENTIAL_FILES = List.of(LOCK_FILE, PACK_FILE);

    static final Duration LOCAL = Duration.ofMinutes(5);
    static final Duration HEAVY = Duration.ofMinutes(30);
    static final Duration NET = Duration.ofSeconds(90);
    static final Duration NET_LONG = Duration.ofMinutes(30);

    private final String gitExe;
    private final Git git;
    private final Path dir;
    private final Path tmpDir;
    private final Path hooksDir;
    private final String authorName;
    private final String authorEmail;

    public WorldRepo(String gitExe, Path dir, Path stateDir, String authorName, String authorEmail) {
        this.gitExe = gitExe;
        this.dir = dir.toAbsolutePath().normalize();
        this.tmpDir = stateDir.resolve("tmp");
        this.hooksDir = stateDir.resolve("empty-hooks");
        this.git = new Git(gitExe, this.dir, hooksDir);
        this.authorName = authorName;
        this.authorEmail = authorEmail;
    }

    public Path dir() { return dir; }

    public Git git() { return git; }

    public boolean exists() { return Files.isDirectory(dir.resolve(".git")); }

    // ------------------------------------------------------------------ setup

    /** Clone the world repo. Line-ending conversion is disabled before checkout. */
    public void cloneFrom(String url) throws GitException {
        try { Files.createDirectories(dir.getParent()); } catch (IOException e) { throw new GitException(e.getMessage(), null); }
        Git parent = new Git(gitExe, dir.getParent(), hooksDir);
        parent.ok(NET_LONG, Map.of(), null, List.of("clone", "--no-tags",
                "-c", "core.autocrlf=false", "-c", "core.longpaths=true", url, dir.toString()));
        configure();
    }

    /** Durability and hygiene settings (see DESIGN.md §3). Idempotent. */
    public void configure() throws GitException {
        String[][] cfg = {
                {"core.fsync", "committed,index"},
                {"core.fsyncMethod", "batch"},
                {"gc.auto", "0"},
                {"maintenance.auto", "false"},
                {"repack.writeBitmaps", "true"},   // keeps the history trim's push tiny (DESIGN.md §4.6)
                {"core.logAllRefUpdates", "false"},
                {"core.autocrlf", "false"},
                {"core.safecrlf", "false"},
                {"core.longpaths", "true"},
                {"core.compression", "1"},
                {"core.fileMode", "false"},
                {"pull.rebase", "false"},
                {"user.name", authorName},
                {"user.email", authorEmail},
        };
        for (String[] kv : cfg) git.ok(LOCAL, "config", kv[0], kv[1]);
    }

    // ---------------------------------------------------------------- reading

    /** The URL this clone fetches from (remote "origin"), or "" if there is none. */
    public String originUrl() {
        GitResult r = git.run(LOCAL, "remote", "get-url", "origin");
        return r.ok() ? r.out().strip() : "";
    }

    /** Same repository? Ignores case, surrounding spaces, backslashes, and a trailing "/" or ".git". */
    public static boolean sameRepoUrl(String a, String b) {
        String x = normalizeUrl(a), y = normalizeUrl(b);
        return !x.isEmpty() && x.equals(y);
    }

    private static String normalizeUrl(String u) {
        String s = u == null ? "" : u.strip().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** Current sha of main on GitHub, or null if the remote has no main yet. Network. */
    public String lsRemoteMain() throws GitException {
        GitResult r = git.run(NET, "ls-remote", "origin", MAIN);
        if (!r.ok()) throw new GitException("ls-remote failed", r);
        String out = r.out().strip();
        if (out.isEmpty()) return null;
        return out.split("\\s+")[0];
    }

    /** Fetch main into refs/remotes/origin/main (forced: history may have been rewritten). Network. */
    public void fetch() throws GitException {
        git.ok(NET_LONG, "fetch", "--no-tags", "origin", "+" + MAIN + ":" + ORIGIN_MAIN);
    }

    /** Full sha of a commit-ish, or null if it does not resolve. */
    public String revParse(String rev) {
        GitResult r = git.run(LOCAL, "rev-parse", "--verify", "--quiet", rev + "^{commit}");
        return r.ok() ? r.out().strip() : null;
    }

    public String originMain() { return revParse(ORIGIN_MAIN); }

    public String head() { return revParse("HEAD"); }

    public String treeOf(String commit) throws GitException {
        return git.ok(LOCAL, "rev-parse", "--verify", commit + "^{tree}");
    }

    /** First parent of a commit, or null for a root commit. */
    public String firstParent(String commit) {
        GitResult r = git.run(LOCAL, "rev-parse", "--verify", "--quiet", commit + "^1");
        return r.ok() ? r.out().strip() : null;
    }

    public boolean hasObject(String sha) {
        return sha != null && git.run(LOCAL, "cat-file", "-e", sha).ok();
    }

    /** One commit of a first-parent walk: its sha, all its parents, commit time and subject line. */
    public record LogEntry(String sha, List<String> parents, Instant when, String subject) {}

    /** {@code tip}'s first-parent chain, newest first (the commit itself, its first parent, and so on to the root). */
    public List<LogEntry> firstParentLog(String tip) throws GitException {
        String out = git.ok(HEAVY, "log", "--first-parent", "--no-show-signature", "--format=%H%x01%P%x01%ct%x01%s", tip);
        List<LogEntry> chain = new ArrayList<>();
        for (String line : out.split("\n")) {
            if (line.isBlank()) continue;
            String[] f = line.split("\u0001", 4);
            List<String> parents = f[1].isBlank() ? List.of() : List.of(f[1].strip().split(" "));
            chain.add(new LogEntry(f[0].strip(), parents, Instant.ofEpochSecond(Long.parseLong(f[2].strip())),
                    f.length > 3 ? f[3] : ""));
        }
        return chain;
    }

    /**
     * For each commit, the ids of its {@code server/} and {@code pack/} trees ("-" when absent), in one git call.
     * Two commits with the same fingerprint hold the same world, mods and settings (the lock and the player list
     * aside). Used to tell save points apart (DESIGN.md §4.6).
     */
    public List<String> worldFingerprints(List<String> commits) throws GitException {
        if (commits.isEmpty()) return List.of();
        StringBuilder in = new StringBuilder();
        for (String c : commits) in.append(c).append(":server\n").append(c).append(":pack\n");
        GitResult r = git.run(HEAVY, Map.of(), in.toString().getBytes(StandardCharsets.UTF_8),
                List.of("cat-file", "--batch-check=%(objectname)"));
        if (!r.ok()) throw new GitException("git cat-file failed", r);
        String[] lines = r.out().split("\n");
        if (lines.length < 2 * commits.size()) throw new GitException("git cat-file gave too few answers", r);
        List<String> fps = new ArrayList<>();
        for (int i = 0; i < commits.size(); i++)
            fps.add(idOrDash(lines[2 * i]) + " " + idOrDash(lines[2 * i + 1]));
        return fps;
    }

    private static String idOrDash(String line) {
        String t = line.strip();
        return t.endsWith(" missing") || t.isEmpty() ? "-" : t;
    }

    /** The raw commit object exactly as stored (header lines, a blank line, the message). */
    public String rawCommit(String sha) throws GitException {
        GitResult r = git.run(LOCAL, "cat-file", "commit", sha);
        if (!r.ok()) throw new GitException("git cat-file commit failed", r);
        return r.out();
    }

    /** Store a raw commit object (as {@link #rawCommit} returns them) and return its sha. Refs are not moved. */
    public String writeRawCommit(String raw) throws GitException {
        return git.ok(LOCAL, Map.of(), raw.getBytes(StandardCharsets.UTF_8),
                List.of("hash-object", "-t", "commit", "-w", "--stdin"));
    }

    /**
     * Bytes this clone keeps on disk for every object reachable from {@code revs} (e.g. "refs/remotes/origin/main",
     * or "--all"): packed objects at their packed size, loose ones at their own. On a freshly packed clone this is
     * exactly what a download from GitHub weighs. -1 if this git can't tell (older than 2.31).
     */
    public long diskUsage(String... revs) {
        List<String> args = new ArrayList<>(List.of("rev-list", "--objects", "--disk-usage"));
        args.addAll(List.of(revs));
        GitResult r = git.run(HEAVY, Map.of(), null, args);
        if (!r.ok()) return -1;
        try { return Long.parseLong(r.out().strip()); } catch (NumberFormatException e) { return -1; }
    }

    /** True if a pack in this clone has a reachability bitmap (what keeps the history trim's push small). */
    public boolean hasBitmap() {
        try (var files = Files.list(dir.resolve(".git").resolve("objects").resolve("pack"))) {
            return files.anyMatch(p -> p.getFileName().toString().endsWith(".bitmap"));
        } catch (IOException e) {
            return false;
        }
    }

    /** Pack every reachable object into one pack with a reachability bitmap (DESIGN.md §4.6). */
    public void writeBitmap() throws GitException {
        git.ok(HEAVY, "repack", "-a", "-d", "--write-bitmap-index", "-q");
    }

    /**
     * How many objects a push of {@code newTip} sends to a remote at {@code remoteTip}. Exact when this clone has
     * a reachability bitmap; without one git can't see past commit ancestry and the count is far too high.
     * -1 if git can't tell.
     */
    public long objectsToSend(String newTip, String remoteTip) {
        GitResult r = git.run(HEAVY, Map.of(), null,
                List.of("rev-list", "--objects", "--use-bitmap-index", newTip, "--not", remoteTip));
        if (!r.ok()) return -1;
        return r.out().lines().filter(l -> !l.isBlank()).count();
    }

    /** Contents of a file at a commit, or null if absent. */
    public String readFile(String commit, String path) {
        GitResult r = git.run(LOCAL, "cat-file", "blob", commit + ":" + path);
        return r.ok() ? r.out() : null;
    }

    /** Which of {@link #ESSENTIAL_FILES} the commit lacks (empty = looks like a world). */
    public List<String> missingEssentials(String commit) {
        List<String> missing = new ArrayList<>();
        for (String f : ESSENTIAL_FILES)
            if (!git.run(LOCAL, "cat-file", "-e", commit + ":" + f).ok()) missing.add(f);
        return missing;
    }

    /** Throw {@link DamagedWorldException} unless the commit has every essential file (D-021). */
    public void requireIntact(String commit) throws DamagedWorldException {
        List<String> missing = missingEssentials(commit);
        if (!missing.isEmpty()) throw new DamagedWorldException(commit, missing);
    }

    /** True if the working tree or index differs from HEAD (including untracked, non-ignored files). */
    public boolean hasLocalChanges() throws GitException {
        String out = git.ok(HEAVY, "status", "--porcelain=v1", "--untracked-files=all");
        return !out.isBlank();
    }

    // --------------------------------------------------------------- writing

    /**
     * Build a commit whose tree is {@code baseTree} with one file replaced, WITHOUT touching the main
     * index or the working tree (uses a temporary index). Used for lock-only commits.
     */
    public String commitWithFile(String baseTree, String path, String content, String parent,
                                 String message, Instant when) throws GitException {
        return commitTree(treeWithFiles(baseTree, Map.of(path, content)), parent, message, when);
    }

    /**
     * A tree: {@code baseTree} (null = empty) with the given files (path → text) put in or replaced. Built in a
     * temporary index, so the main index and the working tree are never touched.
     */
    public String treeWithFiles(String baseTree, Map<String, String> files) throws GitException {
        Path idx = tempIndex();
        Map<String, String> env = Map.of("GIT_INDEX_FILE", idx.toString());
        try {
            if (baseTree == null) git.ok(LOCAL, env, null, List.of("read-tree", "--empty"));
            else git.ok(LOCAL, env, null, List.of("read-tree", baseTree));
            for (var f : new java.util.TreeMap<>(files).entrySet()) {
                String blob = git.ok(LOCAL, Map.of(), f.getValue().getBytes(StandardCharsets.UTF_8),
                        List.of("hash-object", "-w", "--no-filters", "--stdin"));
                git.ok(LOCAL, env, null, List.of("update-index", "--add", "--cacheinfo", "100644," + blob + "," + f.getKey()));
            }
            return git.ok(LOCAL, env, null, List.of("write-tree"));
        } finally {
            deleteQuietly(idx);
            deleteQuietly(Path.of(idx + ".lock"));
        }
    }

    /** A new commit of {@code tree} with the given parent (null = none). Refs are not moved. */
    public String newCommit(String tree, String parent, String message, Instant when) throws GitException {
        return commitTree(tree, parent, message, when);
    }

    /** {@code git add -A} into the main index (server must be stopped). */
    public void addAll() throws GitException {
        git.ok(HEAVY, "add", "-A");
    }

    /** Commit the current main index as a new commit with the given parent (refs are not moved). */
    public String commitIndex(String parent, String message, Instant when) throws GitException {
        String tree = git.ok(HEAVY, "write-tree");
        return commitTree(tree, parent, message, when);
    }

    /**
     * Snapshot the whole working tree into a new commit using a temporary index (main index untouched).
     * Used to keep a backup of an orphaned session before resetting.
     */
    public String snapshotWorkingTree(String parent, String message, Instant when) throws GitException {
        Path idx = tempIndex();
        Map<String, String> env = Map.of("GIT_INDEX_FILE", idx.toString());
        try {
            if (parent == null) git.ok(LOCAL, env, null, List.of("read-tree", "--empty"));
            else git.ok(LOCAL, env, null, List.of("read-tree", parent));
            git.ok(HEAVY, env, null, List.of("add", "-A"));
            String tree = git.ok(HEAVY, env, null, List.of("write-tree"));
            return commitTree(tree, parent, message, when);
        } finally {
            deleteQuietly(idx);
            deleteQuietly(Path.of(idx + ".lock"));
        }
    }

    private String commitTree(String tree, String parent, String message, Instant when) throws GitException {
        Map<String, String> env = new HashMap<>();
        env.put("GIT_AUTHOR_NAME", authorName);
        env.put("GIT_AUTHOR_EMAIL", authorEmail);
        env.put("GIT_COMMITTER_NAME", authorName);
        env.put("GIT_COMMITTER_EMAIL", authorEmail);
        env.put("GIT_AUTHOR_DATE", Times.gitDate(when));
        env.put("GIT_COMMITTER_DATE", Times.gitDate(when));
        List<String> args = new ArrayList<>(List.of("commit-tree", tree));
        if (parent != null) { args.add("-p"); args.add(parent); }
        args.add("-m");
        args.add(message);
        return git.ok(LOCAL, env, null, args);
    }

    /**
     * Compare-and-swap push: main := sha, only if main is still {@code expected}
     * ({@code expected == null} means "main must not exist yet"). Returns the raw result; callers
     * must resolve any non-zero exit via {@link #lsRemoteMain()}.
     */
    public GitResult push(String sha, String expected, Duration timeout) {
        String lease = "--force-with-lease=" + MAIN + ":" + (expected == null ? "" : expected);
        return git.run(timeout, Map.of(), null,
                List.of("push", "--porcelain", "--no-verify", lease, "origin", sha + ":" + MAIN));
    }

    public void updateRef(String ref, String sha) throws GitException {
        git.ok(LOCAL, "update-ref", ref, sha);
    }

    /** Move {@code ref} to {@code sha} only if it still points at {@code expectedOld} (a local compare-and-swap). */
    public boolean updateRef(String ref, String sha, String expectedOld) {
        return git.run(LOCAL, "update-ref", ref, sha, expectedOld).ok();
    }

    public void deleteRef(String ref) {
        git.run(LOCAL, "update-ref", "-d", ref);
    }

    // ---------------------------------------------------------------- bundles (snapshots)

    /** Write a bundle file holding {@code ref} and everything it needs. */
    public void bundleCreate(Path file, String ref) throws GitException {
        git.ok(HEAVY, "bundle", "create", file.toAbsolutePath().toString(), ref);
    }

    /** The refs a bundle file holds (ref name → sha). Throws if the file isn't a complete, readable bundle. */
    public Map<String, String> bundleHeads(Path file) throws GitException {
        String f = file.toAbsolutePath().toString();
        git.ok(HEAVY, "bundle", "verify", "--quiet", f);
        Map<String, String> heads = new java.util.LinkedHashMap<>();
        for (String line : git.ok(HEAVY, "bundle", "list-heads", f).split("\n")) {
            String[] p = line.strip().split("\\s+");
            if (p.length == 2) heads.put(p[1], p[0]);
        }
        return heads;
    }

    /** Copy a bundle's {@code srcRef} into this clone as {@code dstRef}. */
    public void fetchBundle(Path file, String srcRef, String dstRef) throws GitException {
        git.ok(HEAVY, "fetch", "--no-tags", file.toAbsolutePath().toString(), "+" + srcRef + ":" + dstRef);
    }

    /** Make the index match HEAD without touching the working tree (git reset --mixed). */
    public void syncIndexToHead() throws GitException {
        git.ok(HEAVY, "reset", "--quiet");
    }

    /**
     * Make the working tree exactly {@code sha}: reset --hard + remove untracked (non-ignored) files.
     * Refuses a commit that doesn't look like a world (last line of defence, D-021).
     */
    public void resetHardClean(String sha) throws GitException {
        assertIsWorldRoot();
        requireIntact(sha);
        git.ok(HEAVY, "reset", "--hard", "--quiet", sha);
        git.ok(HEAVY, "clean", "-fdq");
    }

    // ------------------------------------------------------------- hygiene

    /** Remove lock files left by a git process that died (e.g. power cut). Call only at startup. */
    public List<String> removeStaleLockFiles() {
        List<String> removed = new ArrayList<>();
        Path gitDir = dir.resolve(".git");
        if (!Files.isDirectory(gitDir)) return removed;
        try (Stream<Path> s = Files.walk(gitDir, 4)) {
            s.filter(p -> p.getFileName().toString().endsWith(".lock"))
                    .filter(p -> !p.startsWith(gitDir.resolve("objects")))
                    .forEach(p -> { if (deleteQuietly(p)) removed.add(gitDir.relativize(p).toString()); });
        } catch (IOException ignored) { }
        return removed;
    }

    /** If the index is corrupt (e.g. after a power cut), delete and rebuild it from HEAD. */
    public boolean repairIndexIfCorrupt() throws GitException {
        GitResult r = git.run(HEAVY, "status", "--porcelain=v1");
        if (r.ok()) return false;
        String e = r.err().toLowerCase(Locale.ROOT);
        if (e.contains("index") && (e.contains("corrupt") || e.contains("signature") || e.contains("smaller than")
                || e.contains("bad") || e.contains("unknown"))) {
            deleteQuietly(dir.resolve(".git").resolve("index"));
            git.ok(HEAVY, "reset", "--quiet");
            return true;
        }
        throw new GitException("git status failed", r);
    }

    /** What {@code git count-objects -v} says: loose objects (count, bytes) and packs (count, bytes). */
    public record ObjectStats(long looseCount, long looseBytes, long packs, long packBytes) {
        public long totalBytes() { return looseBytes + packBytes; }
    }

    public ObjectStats objectStats() {
        GitResult r = git.run(LOCAL, "count-objects", "-v");
        long count = 0, sizeKib = 0, packs = 0, packKib = 0;
        if (r.ok()) {
            for (String line : r.out().split("\n")) {
                int c = line.indexOf(':');
                if (c < 0) continue;
                long v;
                try { v = Long.parseLong(line.substring(c + 1).strip()); } catch (NumberFormatException e) { continue; }
                switch (line.substring(0, c).strip()) {
                    case "count" -> count = v;
                    case "size" -> sizeKib = v;
                    case "packs" -> packs = v;
                    case "size-pack" -> packKib = v;
                    default -> { }
                }
            }
        }
        return new ObjectStats(count, sizeKib * 1024, packs, packKib * 1024);
    }

    public long looseObjectCount() { return objectStats().looseCount(); }

    /** Approximate repository size on disk (packs + loose), in bytes. */
    public long sizeOnDisk() { return objectStats().totalBytes(); }

    /**
     * Roughly how much of the clone's disk space holds objects nothing points at any more (sessions dropped by a
     * history trim, old amended session commits). -1 if this git can't tell.
     */
    public long unreferencedBytes(ObjectStats stats) {
        long used = diskUsage("--all");
        return used < 0 ? -1 : Math.max(0, stats.totalBytes() - used);
    }

    /** Drop unreachable objects (old amended session commits). Never run after "Safe to leave". */
    public void maintenance() throws GitException {
        git.ok(HEAVY, "reflog", "expire", "--expire=now", "--expire-unreachable=now", "--all");
        git.ok(HEAVY, "gc", "--prune=now", "--quiet");
    }

    /** Files that would be published (tracked or new, not ignored) that are larger than {@code bytes}. */
    public List<String> filesLargerThan(long bytes) throws GitException {
        String out = git.ok(HEAVY, "ls-files", "-z", "--cached", "--others", "--exclude-standard");
        List<String> big = new ArrayList<>();
        for (String rel : out.split("\0")) {
            if (rel.isEmpty()) continue;
            Path p = dir.resolve(rel);
            try {
                if (Files.isRegularFile(p) && Files.size(p) > bytes) big.add(rel);
            } catch (IOException ignored) { }
        }
        return big;
    }

    // ------------------------------------------------------------- helpers

    private void assertIsWorldRoot() throws GitException {
        String top = git.ok(LOCAL, "rev-parse", "--show-toplevel");
        Path a = Path.of(top).toAbsolutePath().normalize();
        boolean same;
        try {
            same = Files.isSameFile(a, dir);
        } catch (IOException e) {
            same = a.toString().equalsIgnoreCase(dir.toString());
        }
        if (!same) throw new GitException("refusing to reset: " + dir + " is not the repo root (" + top + ")", null);
        if (!Files.exists(dir.resolve(LOCK_FILE)) && head() != null)
            throw new GitException("refusing to reset: " + dir + " does not look like a world repo", null);
    }

    private Path tempIndex() throws GitException {
        try {
            Files.createDirectories(tmpDir);
        } catch (IOException e) {
            throw new GitException("cannot create " + tmpDir + ": " + e.getMessage(), null);
        }
        return tmpDir.resolve("index-" + UUID.randomUUID()).toAbsolutePath();
    }

    private static boolean deleteQuietly(Path p) {
        try { return Files.deleteIfExists(p); } catch (IOException e) { return false; }
    }
}
