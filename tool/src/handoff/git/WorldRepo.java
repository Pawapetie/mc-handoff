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
        Path idx = tempIndex();
        Map<String, String> env = Map.of("GIT_INDEX_FILE", idx.toString());
        try {
            if (baseTree == null) git.ok(LOCAL, env, null, List.of("read-tree", "--empty"));
            else git.ok(LOCAL, env, null, List.of("read-tree", baseTree));
            String blob = git.ok(LOCAL, Map.of(), content.getBytes(StandardCharsets.UTF_8),
                    List.of("hash-object", "-w", "--no-filters", "--stdin"));
            git.ok(LOCAL, env, null, List.of("update-index", "--add", "--cacheinfo", "100644," + blob + "," + path));
            String tree = git.ok(LOCAL, env, null, List.of("write-tree"));
            return commitTree(tree, parent, message, when);
        } finally {
            deleteQuietly(idx);
            deleteQuietly(Path.of(idx + ".lock"));
        }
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

    public long looseObjectCount() {
        GitResult r = git.run(LOCAL, "count-objects", "-v");
        if (!r.ok()) return 0;
        for (String line : r.out().split("\n")) {
            if (line.startsWith("count:")) {
                try { return Long.parseLong(line.substring(6).strip()); } catch (NumberFormatException ignored) { }
            }
        }
        return 0;
    }

    /** Approximate repository size on disk (packs + loose), in bytes. */
    public long sizeOnDisk() {
        GitResult r = git.run(LOCAL, "count-objects", "-v");
        if (!r.ok()) return 0;
        long kib = 0;
        for (String line : r.out().split("\n")) {
            try {
                if (line.startsWith("size:")) kib += Long.parseLong(line.substring(5).strip());
                if (line.startsWith("size-pack:")) kib += Long.parseLong(line.substring(10).strip());
            } catch (NumberFormatException ignored) { }
        }
        return kib * 1024;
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
