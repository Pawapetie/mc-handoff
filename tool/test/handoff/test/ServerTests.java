package handoff.test;

import handoff.client.Net;
import handoff.server.ServerFiles;
import handoff.server.ServerProcess;
import handoff.util.Log;
import handoff.util.Os;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static handoff.test.Assert.check;
import static handoff.test.Assert.eq;

/** ServerProcess + RCON against the FakeServer (a separate JVM, like the real server). */
public final class ServerTests {

    private record Env(Path dir, ServerProcess.Spec spec, int port) {}

    private static Env env(String name, String... modes) throws Exception {
        Path dir = Fixture.toolRoot().resolve("tool").resolve("test-runs").resolve("server-" + name + "-" + System.nanoTime());
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("server.base.properties"), "motd=test\nserver-port=1\n");
        int port = Net.freePort(), rcon = Net.freePort();
        String pw = ServerFiles.randomPassword();
        ServerFiles.writeServerProperties(dir, port, rcon, pw);
        List<String> cmd = new ArrayList<>(List.of(Os.currentJava(), "-cp", System.getProperty("java.class.path"),
                FakeServer.class.getName()));
        cmd.addAll(List.of(modes));
        return new Env(dir, new ServerProcess.Spec(cmd, dir, dir.resolve("console.log"), rcon, pw), port);
    }

    @Test public void startPlayersStop() throws Exception {
        Env e = env("normal");
        try (ServerProcess sp = ServerProcess.start(e.spec, Log.console(), null)) {
            eq(ServerProcess.Ready.READY, sp.awaitReady(Duration.ofSeconds(30), () -> false), "ready via RCON");
            check(Net.tcpProbe("127.0.0.1:" + e.port, Duration.ofSeconds(2)), "game port answers");
            check(!Net.portFree(e.port), "port is busy while the server runs");
            eq(List.of(), sp.players().names(), "empty at start");
            sp.rcon("fake join Alice");
            sp.rcon("fake join Bob");
            eq(List.of("Alice", "Bob"), sp.players().names(), "players via RCON list");
            eq(ServerProcess.StopResult.CLEAN, sp.stop(Duration.ofSeconds(5), Duration.ofSeconds(30)), "clean stop");
            check(Files.exists(e.dir.resolve("world").resolve("level.dat")), "world saved");
            check(!sp.alive(), "process gone");
        }
    }

    @Test public void hangAfterSaveIsKilled() throws Exception {
        Env e = env("hang", "hang");
        try (ServerProcess sp = ServerProcess.start(e.spec, Log.console(), null)) {
            eq(ServerProcess.Ready.READY, sp.awaitReady(Duration.ofSeconds(30), () -> false), "ready");
            long t0 = System.nanoTime();
            eq(ServerProcess.StopResult.KILLED_AFTER_SAVE, sp.stop(Duration.ofSeconds(1), Duration.ofSeconds(30)),
                    "killed after the saved line");
            check((System.nanoTime() - t0) / 1e9 < 15, "did not wait for the long timeout");
            check(!sp.alive(), "process gone");
        }
    }

    @Test public void crashOnStartIsReported() throws Exception {
        Env e = env("crash", "crash");
        try (ServerProcess sp = ServerProcess.start(e.spec, Log.console(), null)) {
            eq(ServerProcess.Ready.EXITED, sp.awaitReady(Duration.ofSeconds(30), () -> false), "exited");
            check(sp.crashed(), "crash detected");
            eq(1, sp.newCrashReports().size(), "crash report found");
        }
    }

    @Test public void readinessCanBeCancelled() throws Exception {
        Env e = env("cancel", "slow");
        try (ServerProcess sp = ServerProcess.start(e.spec, Log.console(), null)) {
            eq(ServerProcess.Ready.CANCELLED, sp.awaitReady(Duration.ofSeconds(30), () -> true), "cancelled");
            sp.kill();
            check(!sp.alive(), "killed");
        }
    }
}
