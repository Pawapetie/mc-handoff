package handoff.server;

import handoff.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The dedicated server process. stdout/stderr go to a log file (never a pipe that can fill up);
 * control is via RCON (stdin only as a fallback). Can re-attach to a running server by PID.
 */
public final class ServerProcess implements AutoCloseable {
    public record Spec(List<String> command, Path serverDir, Path consoleLog, int rconPort, String rconPassword) {}

    public enum Ready { READY, EXITED, BIND_FAILED, TIMEOUT, CANCELLED }

    public enum StopResult { CLEAN, KILLED_AFTER_SAVE, KILLED_NO_SAVE_LINE, CRASHED, ALREADY_DEAD }

    private final Spec spec;
    private final Log log;
    private final Process process;        // null when re-attached
    private final ProcessHandle handle;
    private final LogTail tail;
    private final Set<String> crashReportsBefore;
    private Rcon rcon;

    private ServerProcess(Spec spec, Log log, Process process, ProcessHandle handle, LogTail tail) {
        this.spec = spec;
        this.log = log;
        this.process = process;
        this.handle = handle;
        this.tail = tail;
        this.crashReportsBefore = crashReports(spec.serverDir());
    }

    public static ServerProcess start(Spec spec, Log log, Consumer<String> onLine) throws IOException {
        Files.createDirectories(spec.consoleLog().toAbsolutePath().getParent());
        long offset = Files.exists(spec.consoleLog()) ? Files.size(spec.consoleLog()) : 0;
        Set<String> before = crashReports(spec.serverDir());
        ProcessBuilder pb = new ProcessBuilder(spec.command())
                .directory(spec.serverDir().toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(spec.consoleLog().toFile()));
        log.info("starting server: " + String.join(" ", spec.command()) + " in " + spec.serverDir());
        Process p = pb.start();
        LogTail tail = new LogTail(spec.consoleLog(), offset, onLine);
        ServerProcess sp = new ServerProcess(spec, log, p, p.toHandle(), tail);
        sp.crashReportsBefore.clear();
        sp.crashReportsBefore.addAll(before);
        return sp;
    }

    /** Re-attach to a server started by an earlier run of the tool (tool crashed, server kept running). */
    public static ServerProcess attach(long pid, Spec spec, Log log, Consumer<String> onLine) throws IOException {
        ProcessHandle h = ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
                .orElseThrow(() -> new IOException("server process " + pid + " is not running"));
        long offset = Files.exists(spec.consoleLog()) ? Files.size(spec.consoleLog()) : 0;
        return new ServerProcess(spec, log, null, h, new LogTail(spec.consoleLog(), offset, onLine));
    }

    /** True if a process with this PID is alive and answers RCON with this password. */
    public static boolean isOurServerAlive(long pid, int rconPort, String password) {
        if (pid <= 0 || rconPort <= 0 || password == null || password.isEmpty()) return false;
        if (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)) {
            try (Rcon r = Rcon.connect("127.0.0.1", rconPort, password, Duration.ofSeconds(3))) {
                return true;
            } catch (IOException e) {
                return false;
            }
        }
        return false;
    }

    public long pid() { return handle.pid(); }

    public boolean alive() { return handle.isAlive(); }

    public List<String> recentLog() { return tail.recentLines(); }

    public Ready awaitReady(Duration timeout, BooleanSupplier cancelled) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (cancelled.getAsBoolean()) return Ready.CANCELLED;
            if (!alive()) return Ready.EXITED;
            if (tail.bindFailed) return Ready.BIND_FAILED;
            try {
                connectRcon(Duration.ofSeconds(2));
                return Ready.READY;
            } catch (Rcon.AuthException e) {
                log.warn("RCON password rejected — server.properties not ours?");
                return Ready.EXITED;
            } catch (IOException e) {
                // not up yet
            }
            sleep(1000);
        }
        return Ready.TIMEOUT;
    }

    public synchronized String rcon(String cmd) throws IOException {
        try {
            return connectRcon(Duration.ofSeconds(5)).command(cmd);
        } catch (IOException e) {
            if (rcon != null) { rcon.close(); rcon = null; }
            return connectRcon(Duration.ofSeconds(5)).command(cmd);   // one reconnect
        }
    }

    public ServerLog.Players players() throws IOException {
        return ServerLog.parseList(rcon("list"));
    }

    /**
     * Stop gracefully: RCON "stop" (stdin fallback); once the "saved" line appears, give it
     * {@code killAfterSaved} to exit and then kill it (Fabric servers sometimes hang after saving).
     * If no saved line ever appears within {@code maxWait}, kill anyway.
     */
    public StopResult stop(Duration killAfterSaved, Duration maxWait) {
        if (!alive()) return crashed() ? StopResult.CRASHED : StopResult.ALREADY_DEAD;
        boolean sent = false;
        try {
            rcon("stop");
            sent = true;
        } catch (IOException e) {
            log.warn("RCON stop failed (" + e.getMessage() + "), trying stdin");
        }
        if (!sent && process != null) {
            try {
                OutputStream os = process.getOutputStream();
                os.write("stop\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
                sent = true;
            } catch (IOException e) {
                log.warn("stdin stop failed: " + e.getMessage());
            }
        }
        long start = System.nanoTime();
        long savedAt = -1;
        while (alive()) {
            if (tail.savedSeen && savedAt < 0) savedAt = System.nanoTime();
            if (savedAt >= 0 && System.nanoTime() - savedAt > killAfterSaved.toNanos()) {
                log.warn("server still running " + killAfterSaved.toSeconds() + "s after saving; killing it");
                kill();
                return StopResult.KILLED_AFTER_SAVE;
            }
            if (System.nanoTime() - start > maxWait.toNanos()) {
                log.warn("no 'saved' line after " + maxWait.toMinutes() + " min; killing server");
                kill();
                return StopResult.KILLED_NO_SAVE_LINE;
            }
            sleep(250);
        }
        if (rcon != null) { rcon.close(); rcon = null; }
        return crashed() ? StopResult.CRASHED : StopResult.CLEAN;
    }

    /** Non-zero exit code or a new crash report since start. */
    public boolean crashed() {
        if (process != null && !process.isAlive() && process.exitValue() != 0 && !tail.savedSeen) return true;
        Set<String> now = crashReports(spec.serverDir());
        now.removeAll(crashReportsBefore);
        return !now.isEmpty();
    }

    public List<Path> newCrashReports() {
        Set<String> now = crashReports(spec.serverDir());
        now.removeAll(crashReportsBefore);
        return now.stream().map(n -> spec.serverDir().resolve("crash-reports").resolve(n)).toList();
    }

    public void kill() {
        handle.descendants().forEach(ProcessHandle::destroyForcibly);
        handle.destroyForcibly();
        try {
            handle.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }

    private synchronized Rcon connectRcon(Duration timeout) throws IOException {
        if (rcon == null) rcon = Rcon.connect("127.0.0.1", spec.rconPort(), spec.rconPassword(), timeout);
        return rcon;
    }

    private static Set<String> crashReports(Path serverDir) {
        Path d = serverDir.resolve("crash-reports");
        if (!Files.isDirectory(d)) return new HashSet<>();
        try (Stream<Path> s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString()).collect(Collectors.toCollection(HashSet::new));
        } catch (IOException e) {
            return new HashSet<>();
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Override public void close() {
        tail.close();
        synchronized (this) { if (rcon != null) { rcon.close(); rcon = null; } }
    }
}
