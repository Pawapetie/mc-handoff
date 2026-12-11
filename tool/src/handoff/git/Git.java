package handoff.git;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs git with a hardened, non-interactive environment:
 * never prompts, never runs hooks or LFS filters, C locale, and always with a timeout.
 */
public final class Git {
    private final String exe;
    private final Path workDir;
    private final List<String> preArgs;

    /**
     * @param exe        git executable ("git", or an absolute path such as /usr/bin/git)
     * @param workDir    working directory for commands
     * @param emptyHooks an empty directory used as core.hooksPath (so no repo hooks ever run)
     */
    public Git(String exe, Path workDir, Path emptyHooks) {
        this.exe = exe;
        this.workDir = workDir;
        try { Files.createDirectories(emptyHooks); } catch (IOException ignored) { }
        this.preArgs = List.of(
                "-c", "core.hooksPath=" + emptyHooks.toAbsolutePath().toString().replace('\\', '/'),
                "-c", "filter.lfs.required=false",
                "-c", "filter.lfs.smudge=",
                "-c", "filter.lfs.clean=",
                "-c", "filter.lfs.process=",
                "-c", "core.quotepath=false",
                "-c", "advice.detachedHead=false");
    }

    public Path workDir() { return workDir; }

    public GitResult run(Duration timeout, String... args) {
        return run(timeout, Map.of(), null, List.of(args));
    }

    public GitResult run(Duration timeout, Map<String, String> extraEnv, byte[] stdin, List<String> args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(exe);
        cmd.addAll(preArgs);
        cmd.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (workDir != null && Files.isDirectory(workDir)) pb.directory(workDir.toFile());
        Map<String, String> env = pb.environment();
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GCM_INTERACTIVE", "never");
        env.put("LC_ALL", "C");
        env.put("LANG", "C");
        env.put("GIT_SSH_COMMAND",
                "ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=20");
        env.remove("GIT_DIR");
        env.remove("GIT_WORK_TREE");
        env.remove("GIT_INDEX_FILE");
        env.putAll(extraEnv);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            return new GitResult(args, 127, "", "cannot start git: " + e.getMessage(), false);
        }
        CompletableFuture<String> out = drain(p.getInputStream());
        CompletableFuture<String> err = drain(p.getErrorStream());
        try (OutputStream os = p.getOutputStream()) {
            if (stdin != null) os.write(stdin);
        } catch (IOException ignored) {
            // process may have exited early; its exit code will tell
        }
        boolean finished;
        try {
            finished = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        if (!finished) {
            kill(p);
            return new GitResult(args, -1, safeGet(out), safeGet(err), true);
        }
        return new GitResult(args, p.exitValue(), safeGet(out), safeGet(err), false);
    }

    /** Like run(), but throws unless exit code is 0; returns trimmed stdout. */
    public String ok(Duration timeout, String... args) throws GitException {
        GitResult r = run(timeout, args);
        if (!r.ok()) throw new GitException("git " + args[0] + " failed", r);
        return r.out().strip();
    }

    public String ok(Duration timeout, Map<String, String> env, byte[] stdin, List<String> args) throws GitException {
        GitResult r = run(timeout, env, stdin, args);
        if (!r.ok()) throw new GitException("git " + args.get(0) + " failed", r);
        return r.out().strip();
    }

    private static void kill(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        try { p.waitFor(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "git-io");
        t.setDaemon(true);
        return t;
    });

    private static CompletableFuture<String> drain(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return "";
            }
        }, IO);
    }

    private static String safeGet(CompletableFuture<String> f) {
        try { return f.get(5, TimeUnit.SECONDS); } catch (Exception e) { return ""; }
    }
}
