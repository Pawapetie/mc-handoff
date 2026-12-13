package handoff.test;

import handoff.core.Decider;
import handoff.core.Journal;
import handoff.core.Recovery;
import handoff.core.Version;
import handoff.core.WorldSize;
import handoff.lock.HistoryTrim;
import handoff.lock.LockInfo;
import handoff.lock.Staleness;
import handoff.server.ServerLog;
import handoff.util.Props;
import handoff.util.Times;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static handoff.test.Assert.check;
import static handoff.test.Assert.eq;

/** Pure logic: journal, decide table, recovery analysis, parsers. */
public final class UnitTests {
    private static final Instant NOW = Instant.parse("2026-12-11T12:00:00Z");
    private static final Staleness.Thresholds TH = Staleness.Thresholds.defaults();
    private static final String ME = "me-id";

    private static Path tmp(String name) throws Exception {
        Path d = Fixture.toolRoot().resolve("tool").resolve("test-runs").resolve("unit-" + System.nanoTime());
        Files.createDirectories(d);
        return d.resolve(name);
    }

    // ------------------------------------------------------------------ journal

    private static Journal sampleJournal() {
        Journal j = new Journal();
        j.phase = Journal.Phase.HOSTING;
        j.sessionId = "s-1";
        j.base = "b".repeat(40);
        j.lastPushed = "c".repeat(40);
        j.inflight.add("d".repeat(40));
        j.inflight.add("e".repeat(40));
        j.seq = 7;
        j.rconPort = 25575;
        j.rconPassword = "pw";
        j.serverPid = 1234;
        j.startedAt = NOW;
        return j;
    }

    @Test public void journalRoundTrip() throws Exception {
        Path f = tmp("session.journal");
        sampleJournal().save(f);
        Journal.Loaded l = Journal.load(f);
        eq(Journal.Status.VALID, l.status(), "status");
        eq(sampleJournal().serialize(), l.journal().serialize(), "round trip");
        eq(List.of("d".repeat(40), "e".repeat(40)), List.copyOf(l.journal().inflight), "inflight order");
        check(!Files.readString(f).contains("\r"), "journal uses \\n only");
    }

    @Test public void journalMissingIsNone() throws Exception {
        eq(Journal.Status.NONE, Journal.load(tmp("nope.journal")).status(), "missing journal");
    }

    @Test public void journalZeroFilledIsInvalid() throws Exception {
        Path f = tmp("session.journal");
        Files.write(f, new byte[512]);   // what NTFS can leave after a power cut
        eq(Journal.Status.INVALID, Journal.load(f).status(), "zero-filled journal");
    }

    @Test public void journalTruncatedIsInvalid() throws Exception {
        Path f = tmp("session.journal");
        String full = sampleJournal().serialize();
        Files.writeString(f, full.substring(0, full.indexOf("end=")), StandardCharsets.UTF_8);
        eq(Journal.Status.INVALID, Journal.load(f).status(), "journal without end sentinel");
        Files.writeString(f, full.replace("base=" + "b".repeat(40), "base="), StandardCharsets.UTF_8);
        eq(Journal.Status.INVALID, Journal.load(f).status(), "journal without base");
    }

    // ------------------------------------------------------------------ decide table

    private static LockInfo lock(LockInfo.State s, String holder, Duration age, String addr) {
        LockInfo l = new LockInfo();
        l.state = s;
        l.holderId = holder;
        l.holderName = holder;
        l.heartbeat = age == null ? null : NOW.minus(age);
        l.since = l.heartbeat;
        l.joinAddress = addr;
        return l;
    }

    private static Decider.Kind decide(LockInfo l, boolean probe) {
        return Decider.decide(l, ME, NOW, TH, 1, "0.1.0", "0.1.0", () -> probe).kind();
    }

    @Test public void decideTable() {
        eq(Decider.Kind.HOST, decide(lock(LockInfo.State.FREE, "", null, ""), false), "FREE");
        eq(Decider.Kind.RECOVER_SELF, decide(lock(LockInfo.State.HOSTING, ME, Duration.ofSeconds(5), "x:1"), true), "mine");
        eq(Decider.Kind.RECOVER_SELF, decide(lock(LockInfo.State.SAVING, ME, Duration.ofHours(5), "x:1"), true), "mine saving");
        eq(Decider.Kind.JOIN, decide(lock(LockInfo.State.HOSTING, "friend", Duration.ofSeconds(30), "x:1"), true), "online+reachable");
        eq(Decider.Kind.PROBE_FAILED, decide(lock(LockInfo.State.HOSTING, "friend", Duration.ofSeconds(30), "x:1"), false), "online, port closed");
        eq(Decider.Kind.TAKEOVER, decide(lock(LockInfo.State.HOSTING, "friend", Duration.ofMinutes(5), "x:1"), true), "not responding");
        eq(Decider.Kind.TAKEOVER, decide(lock(LockInfo.State.HOSTING, "friend", Duration.ofMinutes(20), "x:1"), true), "offline");
        eq(Decider.Kind.WAIT_SAVING, decide(lock(LockInfo.State.SAVING, "friend", Duration.ofMinutes(5), ""), false), "saving");
        eq(Decider.Kind.TAKEOVER, decide(lock(LockInfo.State.SAVING, "friend", Duration.ofMinutes(20), ""), false), "saving, offline");
    }

    @Test public void decideNeverProbesWithoutAddress() {
        AtomicBoolean probed = new AtomicBoolean();
        LockInfo l = lock(LockInfo.State.HOSTING, "friend", Duration.ofSeconds(10), "");
        Decider.Kind k = Decider.decide(l, ME, NOW, TH, 1, "0.1.0", "0.1.0", () -> { probed.set(true); return true; }).kind();
        eq(Decider.Kind.PROBE_FAILED, k, "no join address");
        check(!probed.get(), "must not probe an empty address");
    }

    @Test public void decideRequiresToolUpdate() {
        LockInfo l = lock(LockInfo.State.FREE, "", null, "");
        l.protocol = 2;
        eq(Decider.Kind.UPDATE_TOOL, decide(l, false), "newer protocol");
        LockInfo f = lock(LockInfo.State.FREE, "", null, "");
        eq(Decider.Kind.UPDATE_TOOL, Decider.decide(f, ME, NOW, TH, 1, "0.1.0", "0.2.0", () -> false).kind(), "tool too old");
    }

    @Test public void decideClockSkewCountsAsFresh() {
        LockInfo l = lock(LockInfo.State.HOSTING, "friend", Duration.ofMinutes(-10), "x:1");   // heartbeat "in the future"
        eq(Decider.Kind.JOIN, decide(l, true), "future heartbeat is online, not stale");
    }

    // ------------------------------------------------------------------ recovery analysis

    private static Journal j(Journal.Phase phase, String base, String last, String fin, String... inflight) {
        Journal j = new Journal();
        j.phase = phase;
        j.sessionId = "s";
        j.base = base;
        j.lastPushed = last;
        j.finalSha = fin;
        j.inflight.addAll(List.of(inflight));
        return j;
    }

    private static Recovery.Case rec(Journal.Status st, Journal j, String tip, LockInfo l, boolean alive, boolean dirty) {
        return Recovery.analyze(st, j, tip, l, ME, alive, dirty);
    }

    @Test public void recoveryCases() {
        LockInfo mine = lock(LockInfo.State.HOSTING, ME, Duration.ofHours(2), "");
        LockInfo other = lock(LockInfo.State.HOSTING, "friend", Duration.ofSeconds(5), "");
        LockInfo free = lock(LockInfo.State.FREE, "", null, "");
        Journal.Status V = Journal.Status.VALID;

        eq(Recovery.Case.NONE, rec(Journal.Status.NONE, null, "t", free, false, false), "nothing");
        eq(Recovery.Case.DIRTY_WITHOUT_SESSION, rec(Journal.Status.NONE, null, "t", free, false, true), "dirty, no session");
        eq(Recovery.Case.DISCARD_INVALID_JOURNAL, rec(Journal.Status.INVALID, null, "t", free, false, false), "invalid journal");
        eq(Recovery.Case.ORPHAN_REMOTE_MINE, rec(Journal.Status.INVALID, null, "t", mine, false, true), "invalid journal, remote mine");
        eq(Recovery.Case.ORPHAN_REMOTE_MINE, rec(Journal.Status.NONE, null, "t", mine, false, false), "no journal, remote mine");

        eq(Recovery.Case.ACQUIRE_NEVER_LANDED, rec(V, j(Journal.Phase.ACQUIRING, "T", "T", ""), "T", free, false, false), "acquire not landed");
        eq(Recovery.Case.ACQUIRE_NEVER_LANDED, rec(V, j(Journal.Phase.ACQUIRING, "T", "T", ""), "X", other, false, false), "acquire superseded, clean");
        eq(Recovery.Case.LOST_TO_OTHER, rec(V, j(Journal.Phase.ACQUIRING, "T", "T", ""), "X", other, false, true), "acquire superseded, dirty");
        eq(Recovery.Case.MINE_SERVER_DEAD, rec(V, j(Journal.Phase.ACQUIRING, "T", "S", ""), "S", mine, false, false), "acquire landed");

        eq(Recovery.Case.MINE_SERVER_ALIVE, rec(V, j(Journal.Phase.HOSTING, "T", "S", ""), "S", mine, true, true), "alive");
        eq(Recovery.Case.MINE_SERVER_DEAD, rec(V, j(Journal.Phase.HOSTING, "T", "S", ""), "S", mine, false, true), "power cut");
        eq(Recovery.Case.MINE_SERVER_DEAD, rec(V, j(Journal.Phase.HOSTING, "T", "S", "", "S2"), "S2", mine, false, true), "heartbeat landed unseen");
        eq(Recovery.Case.LOST_TO_OTHER, rec(V, j(Journal.Phase.HOSTING, "T", "S", ""), "K", other, false, true), "taken over");
        eq(Recovery.Case.LOST_TO_OTHER, rec(V, j(Journal.Phase.HOSTING, "T", "S", ""), null, null, false, true), "remote main deleted");

        eq(Recovery.Case.MINE_PUBLISH_PENDING, rec(V, j(Journal.Phase.PUBLISHING, "T", "S", "F", "F"), "S", mine, false, true), "publish pending");
        eq(Recovery.Case.PUBLISH_DONE, rec(V, j(Journal.Phase.PUBLISHING, "T", "S", "F", "F"), "F", free, false, false), "publish landed");
        eq(Recovery.Case.LOST_TO_OTHER, rec(V, j(Journal.Phase.PUBLISHING, "T", "S", "F"), "K", other, false, false), "lost while publishing");
    }

    // ------------------------------------------------------------------ parsers

    @Test public void serverLogParsing() {
        ServerLog.Players p = ServerLog.parseList("There are 0 of a max of 8 players online: ");
        eq(0, p.online(), "online");
        eq(List.of(), p.names(), "no names");
        p = ServerLog.parseList("There are 2 of a max of 8 players online: Alice, Bob_2");
        eq(List.of("Alice", "Bob_2"), p.names(), "names");
        eq(8, p.max(), "max");
        eq(null, ServerLog.parseList("Unknown command"), "garbage");
        check(ServerLog.DONE.matcher("[12:00:00] [Server thread/INFO]: Done (12.345s)! For help, type \"help\"").find(), "Done .");
        check(ServerLog.DONE.matcher("[Server thread/INFO]: Done (3,5s)! For help").find(), "Done ,");
        check(ServerLog.SAVED.matcher("ThreadedAnvilChunkStorage: All dimensions are saved").find(), "saved (dimensions)");
        check(ServerLog.SAVED.matcher("All chunks are saved").find(), "saved (chunks)");
        check(ServerLog.SAVED.matcher("[00:43:34] [Server thread/INFO]: Thread RCON Listener stopped").find(), "saved (26.3)");
        check(!ServerLog.SAVED.matcher("[Server thread/INFO]: Saving chunks for level 'ServerLevel[world]'/minecraft:overworld").find(),
                "per-dimension save lines are not the end of saving");
        check(ServerLog.DONE.matcher("[00:40:32] [Server thread/INFO]: Done (3.980s)! For help, type \"help\"").find(), "Done (26.3)");
        check(ServerLog.BIND_FAILED.matcher("**** FAILED TO BIND TO PORT!").find(), "bind failed");
    }

    @Test public void propsParsing() {
        Props p = Props.parse("# comment\r\na=1\r\nb = x=y \n\nc=\n");
        eq("1", p.get("a"), "CRLF tolerated");
        eq("x=y", p.get("b"), "= in value");
        eq("dflt", p.get("c", "dflt"), "empty uses default");
        eq("a=1\nb=x=y\nc=\n", p.serialize(), "serialize with \\n");
        try {
            p.put("k", "two\nlines");
            throw new AssertionError("newline must be rejected");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void lockInfoRoundTrip() {
        LockInfo l = lock(LockInfo.State.SAVING, "friend", Duration.ofSeconds(1), "100.64.1.2:25565");
        l.sessionId = "abc";
        l.seq = 42;
        LockInfo r = LockInfo.parse(l.serialize());
        eq(l.serialize(), r.serialize(), "round trip");
        eq(LockInfo.State.FREE, LockInfo.parse("state=BOGUS\n").state, "unknown state reads as FREE");
        check(!LockInfo.parse("state=FREE\nholder_id=me-id\n").heldBy(ME), "FREE is held by nobody");
    }

    @Test public void whitelistNamesAreReadCaseInsensitively() throws Exception {
        Path dir = tmp("x").getParent();
        eq(java.util.Set.of(), handoff.server.ServerFiles.whitelistedNames(dir), "missing file");
        Files.writeString(dir.resolve("whitelist.json"),
                "[{\"uuid\":\"1\",\"name\":\"Pawapetie\"},{\"uuid\":\"2\",\"name\":\"Friend_1\"}]");
        eq(java.util.Set.of("pawapetie", "friend_1"), handoff.server.ServerFiles.whitelistedNames(dir), "names");
        Files.writeString(dir.resolve("whitelist.json"), "not json");
        eq(java.util.Set.of(), handoff.server.ServerFiles.whitelistedNames(dir), "garbage is empty");
    }

    // ------------------------------------------------------------------ history trim (DESIGN.md §4.6)

    @Test public void savePointsAreRunsOfTheSameWorld() {
        // newest first: a heartbeat on top of the last session, an add-player (same world), a released session.
        List<String> fps = List.of("w6", "w6", "w5", "w5", "w4", "w3", "w3", "w2", "w1");
        eq(6, HistoryTrim.savePoints(fps), "six distinct world states");
        eq(9, HistoryTrim.keepCount(fps, 6), "six kept: nothing to drop");
        eq(9, HistoryTrim.keepCount(fps, 10), "fewer save points than kept");
        eq(8, HistoryTrim.keepCount(fps, 5), "five kept: only w1 goes");
        eq(5, HistoryTrim.keepCount(fps, 3), "three kept: the whole w3 run goes too");
        eq(2, HistoryTrim.keepCount(fps, 1), "one kept: the session and its heartbeat");
        eq(9, HistoryTrim.keepCount(fps, 0), "0 switches trimming off");
        eq(0, HistoryTrim.savePoints(List.of()), "empty");
        eq(0, HistoryTrim.keepCount(List.of(), 5), "empty chain keeps nothing");
        eq(1, HistoryTrim.keepCount(List.of("a"), 5), "a single commit is kept");
    }

    @Test public void rebuiltCommitsChangeOnlyTheirParent() {
        String body = "author A <a@x> 1765600000 +0000\ncommitter A <a@x> 1765600000 +0000\n\nSession by Laptop: Sun 13 Dec, 14:25 → 19:59\n";
        String raw = "tree t1\nparent p1\n" + body;
        eq("tree t1\nparent n1\n" + body, HistoryTrim.withParent(raw, "n1"), "parent replaced");
        eq("tree t1\n" + body, HistoryTrim.withParent(raw, null), "root: parent removed");
        eq("tree t1\nparent n1\n" + body, HistoryTrim.withParent("tree t1\n" + body, "n1"), "a root gets a parent");
        String signed = "tree t1\nparent p1\nauthor A <a@x> 1 +0000\ncommitter A <a@x> 1 +0000\ngpgsig -----BEGIN-----\n abc\n -----END-----\n\nmsg\n";
        eq("tree t1\nparent n1\nauthor A <a@x> 1 +0000\ncommitter A <a@x> 1 +0000\n\nmsg\n",
                HistoryTrim.withParent(signed, "n1"), "a signature that would no longer match is dropped");
        eq("tree t1\nauthor A <a@x> 1 +0000\ncommitter A <a@x> 1 +0000\n\nfirst\n\nsecond paragraph\nparent x\n",
                HistoryTrim.withParent("tree t1\nparent p\nauthor A <a@x> 1 +0000\ncommitter A <a@x> 1 +0000\n\nfirst\n\nsecond paragraph\nparent x\n", null),
                "the message is never touched, even a line that looks like a header");
        try {
            HistoryTrim.withParent("not a commit", null);
            throw new AssertionError("accepted garbage");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void worldSizeLineAndFile() throws Exception {
        long gb = 1024L * 1024 * 1024;
        WorldSize.Line none = WorldSize.describe(null, gb);
        check(!none.over(), "nothing measured is not a warning");
        check(none.text().contains("not measured yet"), none.text());
        WorldSize small = new WorldSize(201_000_000L, 5, NOW);
        WorldSize.Line ok = WorldSize.describe(small, gb);
        check(!ok.over(), "192 MB is fine");
        check(ok.text().contains("about 192 MB of 1 GB") && ok.text().contains("5 save points"), ok.text());
        WorldSize.Line big = WorldSize.describe(new WorldSize(gb + gb / 10, 5, NOW), gb);
        check(big.over(), "over the limit");
        check(big.text().contains("about 1.1 GB") && big.text().contains("Everything still works"), big.text());
        check(WorldSize.describe(new WorldSize(gb, 1, NOW), gb).over(), "warns at the limit itself");
        eq("12 GB", WorldSize.size(12 * gb), "big sizes in whole GB");

        Path f = tmp("world-size.properties");
        eq(null, WorldSize.load(f), "missing file");
        small.save(f);
        eq(small, WorldSize.load(f), "round trip");
        String text = Files.readString(f);
        check(!text.contains("\r") && text.contains("checked_at=2026-12-11T12:00:00Z"), "\\n and UTC: " + text);
        Files.writeString(f, "garbage");
        eq(null, WorldSize.load(f), "garbage reads as not measured");
    }

    @Test public void versionsAndTimes() {
        check(Version.compare("0.1.0", "0.2.0") < 0, "0.1.0 < 0.2.0");
        check(Version.compare("0.10.0", "0.9.0") > 0, "numeric compare");
        eq(0, Version.compare("1", "1.0.0"), "missing parts are 0");
        eq(Staleness.OFFLINE, Staleness.of(Staleness.age(null, NOW), TH), "no heartbeat = offline");
        eq("2 h 5 min", Times.human(Duration.ofMinutes(125)), "human");
        eq("2026-12-11T12:00:00Z", Times.iso(NOW.plusMillis(900)), "iso truncates to seconds, UTC");
    }
}
