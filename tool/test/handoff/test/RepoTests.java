package handoff.test;

import handoff.git.DamagedWorldException;
import handoff.git.WorldRepo;
import handoff.lock.LockInfo;
import handoff.lock.LockProtocol;
import handoff.lock.PushOutcome;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static handoff.test.Assert.bytesEq;
import static handoff.test.Assert.check;
import static handoff.test.Assert.eq;

/** Repo hygiene and byte-exactness of the world across machines. */
public final class RepoTests {

    @Test public void worldBytesSurviveTheRoundTrip() throws Exception {
        Fixture fx = new Fixture("bytes");
        Fixture.Machine a = fx.machine("Alice"), b = fx.machine("Bob");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        LockProtocol la = a.lock(ra);
        String tip = ra.originMain();
        la.acquire(tip, LockInfo.parse(ra.readFile(tip, WorldRepo.LOCK_FILE)), false, "");

        byte[] binary = new byte[256 * 4];
        for (int i = 0; i < binary.length; i++) binary[i] = (byte) i;
        byte[] crlfText = "line1\r\nline2\nline3\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] unicode = "Ünïcödé ✓\r\n".getBytes(StandardCharsets.UTF_8);
        Path w = a.world("server/world");
        Files.createDirectories(w.resolve("region"));
        Files.write(w.resolve("level.dat"), binary);
        Files.write(w.resolve("notes.txt"), crlfText);
        Files.write(w.resolve("region").resolve("ünï.json"), unicode);
        Files.write(w.resolve("session.lock"), new byte[]{1, 2, 3});
        eq(PushOutcome.Kind.APPLIED, la.publish().kind(), "publish");

        WorldRepo rb = b.cloned();   // fresh clone on the other computer
        Path wb = b.world("server/world");
        bytesEq(binary, Files.readAllBytes(wb.resolve("level.dat")), "binary file identical");
        bytesEq(crlfText, Files.readAllBytes(wb.resolve("notes.txt")), "CRLF text not converted");
        bytesEq(unicode, Files.readAllBytes(wb.resolve("region").resolve("ünï.json")), "unicode name + content");
        check(!Files.exists(wb.resolve("session.lock")), "session.lock is ignored, never shared");
        check(!rb.hasLocalChanges(), "fresh clone is clean");
    }

    @Test public void serverFolderIsAnAllowlist() throws Exception {
        Fixture fx = new Fixture("allowlist");
        Fixture.Machine a = fx.machine("Alice");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        Path s = a.world("server");
        Files.createDirectories(s.resolve("logs"));
        Files.createDirectories(s.resolve("mods"));
        Files.createDirectories(s.resolve("libraries"));
        Files.writeString(s.resolve("logs").resolve("latest.log"), "x");
        Files.writeString(s.resolve("mods").resolve("a.jar"), "x");
        Files.writeString(s.resolve("libraries").resolve("big.jar"), "x");
        Files.writeString(s.resolve("server.properties"), "rcon.password=secret");
        Files.writeString(s.resolve("eula.txt"), "eula=true");
        check(!ra.hasLocalChanges(), "generated/downloaded server files are ignored");
        Files.writeString(s.resolve("whitelist.json"), "[]");
        Files.createDirectories(s.resolve("config"));
        Files.writeString(s.resolve("config").resolve("mod.toml"), "x=1");
        check(ra.hasLocalChanges(), "whitelist and mod configs are tracked");
    }

    @Test public void corruptIndexIsRebuilt() throws Exception {
        Fixture fx = new Fixture("index");
        Fixture.Machine a = fx.machine("Alice");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        Files.write(ra.dir().resolve(".git").resolve("index"), new byte[1024]);   // zero-filled after power cut
        check(ra.repairIndexIfCorrupt(), "corruption detected and repaired");
        check(!ra.hasLocalChanges(), "clean after repair");
        check(!ra.repairIndexIfCorrupt(), "healthy index left alone");
    }

    @Test public void staleGitLockFilesAreRemoved() throws Exception {
        Fixture fx = new Fixture("locks");
        Fixture.Machine a = fx.machine("Alice");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        Path g = ra.dir().resolve(".git");
        Files.writeString(g.resolve("index.lock"), "");
        Files.writeString(g.resolve("refs").resolve("heads").resolve("main.lock"), "");
        List<String> removed = ra.removeStaleLockFiles();
        eq(2, removed.size(), "both lock files removed: " + removed);
        check(!Files.exists(g.resolve("index.lock")), "index.lock gone");
    }

    @Test public void oversizedFilesAreReported() throws Exception {
        Fixture fx = new Fixture("bigfiles");
        Fixture.Machine a = fx.machine("Alice");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        Path w = a.world("server/world");
        Files.createDirectories(w);
        Files.write(w.resolve("huge.dat"), new byte[4096]);
        Files.createDirectories(a.world("server/logs"));
        Files.write(a.world("server/logs/huge.log"), new byte[4096]);   // ignored: not reported
        eq(List.of("server/world/huge.dat"), ra.filesLargerThan(2048), "only publishable big files");
    }

    @Test public void resetRefusesACommitThatIsNotAWorld() throws Exception {
        Fixture fx = new Fixture("damaged-reset");
        Fixture.Machine a = fx.machine("Alice");
        fx.initWorld(a);
        WorldRepo ra = a.cloned();
        String tip = ra.originMain();
        eq(List.of(), ra.missingEssentials(tip), "a real world has everything");
        // What a bad hand-made commit looks like: only pack.properties left (2026-12-12 incident).
        String bad = ra.commitWithFile(null, WorldRepo.PACK_FILE, ra.readFile(tip, WorldRepo.PACK_FILE), tip, "broken",
                java.time.Instant.now());
        eq(List.of(WorldRepo.LOCK_FILE), ra.missingEssentials(bad), "lock.properties reported missing");
        try {
            ra.resetHardClean(bad);
            throw new AssertionError("reset to a damaged commit was allowed");
        } catch (DamagedWorldException expected) {
            eq(bad, expected.commit(), "names the commit");
        }
        eq(tip, ra.head(), "HEAD unchanged");
        check(Files.exists(a.world(WorldRepo.LOCK_FILE)), "working tree untouched");
        check(Files.exists(a.world("server/server.base.properties")), "world files untouched");
    }

    @Test public void sameRepoUrlIgnoresSpellingButNotTheRepo() {
        check(WorldRepo.sameRepoUrl("git@github.com:Pawapetie/mc-world.git", "git@github.com:pawapetie/MC-world"), "case, .git");
        check(WorldRepo.sameRepoUrl(" C:\\x\\origin.git\\ ", "c:/x/origin.git"), "local paths: slashes, spaces");
        check(!WorldRepo.sameRepoUrl("git@github.com:Pawapetie/mc-world-test.git", "git@github.com:Pawapetie/mc-world.git"),
                "test world is not the real world");
        check(!WorldRepo.sameRepoUrl("", ""), "empty never matches");
    }
}
