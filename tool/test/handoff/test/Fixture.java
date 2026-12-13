package handoff.test;

import handoff.app.InitWorld;
import handoff.client.Net;
import handoff.core.Config;
import handoff.git.Git;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.util.Clock;
import handoff.util.Log;
import handoff.util.Os;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * A fake "GitHub" (a local bare repo) plus any number of simulated computers, each with its own data
 * folder, clone and Config. Lives under tool/test-runs/ (git-ignored).
 */
public final class Fixture {
    public final Path root;
    public final Path bare;
    public final String url;

    public Fixture(String name) throws IOException {
        Path runs = toolRoot().resolve("tool").resolve("test-runs");
        root = runs.resolve(name + "-" + System.currentTimeMillis() + "-" + (System.nanoTime() % 100000));
        Files.createDirectories(root);
        bare = root.resolve("origin.git");
        url = bare.toAbsolutePath().toString().replace('\\', '/');
        GitResult r = new Git("git", root, root.resolve("empty-hooks")).run(Duration.ofSeconds(60),
                "init", "--bare", "--quiet", "-b", "main", url);
        if (!r.ok()) throw new IOException("git init --bare failed: " + r);
    }

    public static Path toolRoot() {
        String p = System.getProperty("handoff.toolRoot");
        if (p == null) throw new IllegalStateException("run with -Dhandoff.toolRoot=<repo root>");
        return Path.of(p);
    }

    /** A simulated computer. Short timings; FakeServer as the server; Prism not configured. */
    public Machine machine(String name, String... fakeServerModes) throws IOException {
        Path data = root.resolve(name);
        Path state = data.resolve("state");
        Files.createDirectories(state);
        Files.writeString(state.resolve("local.properties"),
                "machine_id=" + name.toLowerCase() + "-id\n"
                        + "machine_name=" + name + "\n"
                        + "world_repo_url=" + url + "\n"
                        + "eula_accepted=true\n", StandardCharsets.UTF_8);
        Config cfg = Config.load(toolRoot(), data);
        cfg.heartbeat = Duration.ofSeconds(1);
        cfg.playerPoll = Duration.ofMillis(200);
        cfg.firstJoinGrace = Duration.ofSeconds(3);
        cfg.autoStop = Duration.ofSeconds(2);
        cfg.killAfterSaved = Duration.ofSeconds(2);
        cfg.readyTimeout = Duration.ofSeconds(60);
        cfg.serverPort = Net.freePort();
        cfg.rconPort = Net.freePort();
        cfg.prismExe = "";
        cfg.prismInstance = "";
        java.util.ArrayList<String> cmd = new java.util.ArrayList<>(List.of(Os.currentJava(), "-cp",
                System.getProperty("java.class.path"), FakeServer.class.getName()));
        cmd.addAll(List.of(fakeServerModes));
        cfg.serverCommandOverride = cmd;
        return new Machine(name, cfg, new Log(state.resolve("logs").resolve("test.log")));
    }

    /** Seed the bare repo with a new world, from the given machine (it ends up with a clone). */
    public void initWorld(Machine m) throws Exception {
        InitWorld.run(m.cfg, new String[]{"--no-download", "--players", "Alice,Bob"}, m.log);
    }

    public static final class Machine {
        public final String name;
        public final Config cfg;
        public final Log log;

        Machine(String name, Config cfg, Log log) {
            this.name = name;
            this.cfg = cfg;
            this.log = log;
        }

        public WorldRepo repo() {
            return new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        }

        public LockProtocol lock(WorldRepo repo) {
            return new LockProtocol(repo, cfg.journalFile(), new LockProtocol.Identity(cfg.machineId, cfg.machineName),
                    Clock.SYSTEM);
        }

        /** Clone (if needed) and fetch; returns the repo. */
        public WorldRepo cloned() throws Exception {
            WorldRepo r = repo();
            if (!r.exists()) r.cloneFrom(cfg.worldRepoUrl);
            r.fetch();
            return r;
        }

        public Path world(String rel) { return cfg.worldDir.resolve(rel); }
    }

    /**
     * One whole session on {@code m} through the lock protocol (no server): acquire on the current tip, write the
     * given world files, publish. Returns the published commit.
     */
    public static String quickSession(Machine m, WorldRepo r, java.util.Map<String, byte[]> files) throws Exception {
        r.fetch();
        String tip = r.originMain();
        r.resetHardClean(tip);
        LockProtocol lp = m.lock(r);
        handoff.lock.PushOutcome a = lp.acquire(tip, LockInfo.parse(r.readFile(tip, WorldRepo.LOCK_FILE)), false, "");
        if (!a.applied()) throw new AssertionError(m.name + " couldn't acquire: " + a);
        for (var f : files.entrySet()) {
            Path p = m.world(f.getKey());
            Files.createDirectories(p.getParent());
            Files.write(p, f.getValue());
        }
        handoff.lock.PushOutcome p = lp.publish();
        if (!p.applied()) throw new AssertionError(m.name + " couldn't publish: " + p);
        return p.remote();
    }

    public static byte[] txt(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    // ------------------------------------------------------------------ helpers on the fake GitHub

    public Git bareGit() { return new Git("git", bare, root.resolve("empty-hooks")); }

    public String remoteMain() {
        GitResult r = bareGit().run(Duration.ofSeconds(30), "rev-parse", "--verify", "--quiet", "refs/heads/main");
        return r.ok() ? r.out().strip() : null;
    }

    public LockInfo remoteLock() {
        GitResult r = bareGit().run(Duration.ofSeconds(30), "cat-file", "blob", "refs/heads/main:" + WorldRepo.LOCK_FILE);
        if (!r.ok()) throw new AssertionError("no lock on remote: " + r);
        return LockInfo.parse(r.out());
    }

    /** File contents at remote main, or null if absent. */
    public String remoteFile(String path) {
        GitResult r = bareGit().run(Duration.ofSeconds(30), "cat-file", "blob", "refs/heads/main:" + path);
        return r.ok() ? r.out() : null;
    }

    public boolean remoteHas(String path) {
        return bareGit().run(Duration.ofSeconds(30), "cat-file", "-e", "refs/heads/main:" + path).ok();
    }
}
