package handoff.test;

import handoff.mods.ModJar;
import handoff.mods.ModPlan;
import handoff.mods.ServerMods;
import handoff.mods.Versions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;

/** The Server mods folder (DESIGN.md §3.1): jar reading, version checks, the three-way sync and the plan. */
public final class ModsTests {
    private static final long MAX = 95L * 1024 * 1024;

    private static Path dir(String name) throws IOException {
        Path p = Fixture.toolRoot().resolve("tool").resolve("test-runs")
                .resolve(name + "-" + System.currentTimeMillis() + "-" + (System.nanoTime() % 100000));
        Files.createDirectories(p);
        return p;
    }

    private static Set<String> jars(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(ServerMods::isJar).collect(Collectors.toSet());
        }
    }

    private static String kinds(List<ServerMods.Change> changes) {
        return changes.stream().map(c -> c.kind() + " " + c.file()).collect(Collectors.joining(", "));
    }

    private static void deleteTree(Path p) throws IOException {
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(x);
        }
    }

    // ------------------------------------------------------------------ version predicates

    private static void yes(String v, Object pred) { eq(Boolean.TRUE, Versions.satisfies(v, pred), v + " satisfies " + pred); }

    private static void no(String v, Object pred) { eq(Boolean.FALSE, Versions.satisfies(v, pred), v + " fails " + pred); }

    private static void unsure(String v, Object pred) { eq(null, Versions.satisfies(v, pred), v + " vs " + pred + " can't be judged"); }

    @Test public void versionPredicatesFollowFabric() {
        for (Object p : List.of("*", "26.3", "26.3.0", "=26.3", ">=26.3", ">26.2", "<=26.3", "<27", "~26.3", "^26.0",
                "26.3.x", "26.x", "26.*", ">=26.0 <27", List.of("1.21.4", "26.3")))
            yes("26.3", p);
        for (Object p : List.of("1.21.4", ">=1.21 <1.22", "~1.21", "<26.3", ">26.3", "26.4.x", "~26.2", "^25.0",
                List.of("1.21.4", ">=27"), "foo"))
            no("26.3", p);
        yes("0.20.1", ">=0.16.0");
        no("0.15.0", ">=0.16.0");
        yes("1.2.0-beta.2", ">=1.2.0-beta.1");
        no("1.2.0-beta.2", ">=1.2.0");
        no("2.0.0-alpha", "^1.0");   // pre-releases of the next major are outside ^
        yes("1.2.3+build.7", "1.2.3");
        unsure("26.3", ">=26.x");
        unsure("26.3", List.of());
        unsure("26.3", 5L);
        unsure("26.3", "~foo");
        unsure("", ">=1");
        eq("1.21.4 or 26.3", Versions.describe(List.of("1.21.4", "26.3")), "describe a list");
    }

    // ------------------------------------------------------------------ reading jars

    @Test public void modJarsSayWhatTheyAre() throws Exception {
        Path d = dir("modjar");
        ModJar g = ModJar.read(TestJars.fabric(d, "gadgets.jar", "gadgets", "1.0",
                "\"provides\":[\"gadgets-compat\"],\"depends\":{\"minecraft\":\">=26.3\",\"lib\":\"*\"}"));
        eq(ModJar.Kind.FABRIC, g.kind(), "fabric kind");
        eq("gadgets", g.id(), "id");
        eq("Gadgets 1.0", g.label(), "label");
        eq("*", g.environment(), "environment defaults to both sides");
        eq(Set.of("minecraft", "lib"), g.depends().keySet(), "depends");
        eq(Set.of("gadgets", "gadgets-compat"), g.provides(), "id + provides");
        check(g.problem() == null, "no problem");

        ModJar api = ModJar.read(TestJars.fabricBundle(d, "fabric-api.jar", "fabric-api", "0.130.0",
                "\"provides\":[\"fabric\"]", "fabric-api-base", "fabric-networking-api-v1"));
        eq(Set.of("fabric-api", "fabric", "fabric-api-base", "fabric-networking-api-v1"), api.provides(),
                "bundled modules count as provided");

        check(ModJar.read(TestJars.fabric(d, "map.jar", "map", "2", "\"environment\":\"client\"")).clientOnly(), "client-only");
        eq(ModJar.Kind.FORGE, ModJar.read(TestJars.withEntry(d, "f.jar", "META-INF/mods.toml", "modLoader=\"javafml\"")).kind(), "forge");
        eq(ModJar.Kind.FORGE, ModJar.read(TestJars.withEntry(d, "n.jar", "META-INF/neoforge.mods.toml", "x")).kind(), "neoforge");
        eq(ModJar.Kind.QUILT, ModJar.read(TestJars.withEntry(d, "q.jar", "quilt.mod.json", "{}")).kind(), "quilt");
        eq(ModJar.Kind.NOT_A_MOD, ModJar.read(TestJars.withEntry(d, "lib.jar", "a/B.class", "x")).kind(), "plain jar");
        eq(ModJar.Kind.UNREADABLE, ModJar.read(TestJars.garbage(d, "half.jar")).kind(), "not a zip");
        ModJar broken = ModJar.read(TestJars.withEntry(d, "broken.jar", "fabric.mod.json", "{\"id\": oops}"));
        eq(ModJar.Kind.FABRIC, broken.kind(), "broken info is still a Fabric jar");
        check(broken.problem() != null, "but says it couldn't be read");
    }

    // ------------------------------------------------------------------ the folder

    @Test public void folderSyncKeepsThePlayersChangesAndFollowsTheRest() throws Exception {
        Path root = dir("folder-sync");
        Path shared = root.resolve("shared"), folder = root.resolve("server-mods"), snap = root.resolve("state/synced");
        ServerMods sm = new ServerMods(folder, snap);
        TestJars.fabric(shared, "a.jar", "a", "1", "");
        TestJars.fabric(shared, "b.jar", "b", "1", "");

        eq("", kinds(sm.refresh(shared)), "first sync: nothing pending");
        eq(Set.of("a.jar", "b.jar"), jars(folder), "folder filled from the shared list");
        check(Files.exists(folder.resolve(ServerMods.README)), "explains itself");
        eq("", kinds(sm.pending()), "pending without the world");

        // The player adds c and deletes a; meanwhile the friend added d.
        TestJars.fabric(folder, "c.jar", "c", "1", "");
        Files.delete(folder.resolve("a.jar"));
        eq("REMOVE a.jar, ADD c.jar", kinds(sm.pending()), "seen before syncing");
        TestJars.fabric(shared, "d.jar", "d", "1", "");
        eq("REMOVE a.jar, ADD c.jar", kinds(sm.refresh(shared)), "the player's changes survive a sync");
        eq(Set.of("b.jar", "c.jar", "d.jar"), jars(folder), "the friend's addition arrives");

        // A session publishes them.
        Files.delete(shared.resolve("a.jar"));
        Files.copy(folder.resolve("c.jar"), shared.resolve("c.jar"));
        eq("", kinds(sm.refresh(shared)), "published: nothing pending");

        // The friend removes b and updates d in place; the player touched neither.
        Files.delete(shared.resolve("b.jar"));
        TestJars.fabric(shared, "d.jar", "d", "2", "");
        eq("", kinds(sm.refresh(shared)), "untouched files just follow");
        eq(Set.of("c.jar", "d.jar"), jars(folder), "b gone");
        eq(Files.readAllBytes(shared.resolve("d.jar")).length, Files.readAllBytes(folder.resolve("d.jar")).length, "d updated");
        check(java.util.Arrays.equals(Files.readAllBytes(shared.resolve("d.jar")), Files.readAllBytes(folder.resolve("d.jar"))),
                "d is the friend's new file");

        // The player replaces c with different content.
        TestJars.fabric(folder, "c.jar", "c", "2", "");
        eq("REPLACE c.jar", kinds(sm.refresh(shared)), "a replaced file is pending");

        // A deleted folder is refilled, never read as "remove every mod".
        deleteTree(folder);
        eq("", kinds(sm.refresh(shared)), "no removals");
        eq(Set.of("c.jar", "d.jar"), jars(folder), "refilled");

        // Never synced (snapshot lost), with an extra file: only additions.
        Files.delete(snap);
        TestJars.fabric(folder, "e.jar", "e", "1", "");
        Files.delete(folder.resolve("d.jar"));
        eq("ADD e.jar", kinds(sm.refresh(shared)), "without a snapshot nothing counts as deleted");
        eq(Set.of("c.jar", "d.jar", "e.jar"), jars(folder), "missing shared files come back");
    }

    @Test public void applyCopiesExactlyWhatWasCheckedAndImportTakesOnlyJars() throws Exception {
        Path root = dir("folder-apply");
        Path shared = root.resolve("shared"), folder = root.resolve("server-mods"), dst = root.resolve("pack-mods");
        ServerMods sm = new ServerMods(folder, root.resolve("state/synced"));
        TestJars.fabric(shared, "old.jar", "old", "1", "");
        sm.refresh(shared);

        Path dropped = root.resolve("downloads");
        TestJars.fabric(dropped, "new.jar", "new", "1", "");
        TestJars.garbage(dropped, "notes.txt");
        eq(List.of("new.jar"), sm.importJars(List.of(dropped.resolve("new.jar"), dropped.resolve("notes.txt"))), "only jars imported");
        check(Files.exists(dropped.resolve("new.jar")), "the original stays where it was");
        Files.delete(folder.resolve("old.jar"));

        List<ServerMods.Change> pending = sm.refresh(shared);
        eq("ADD new.jar, REMOVE old.jar", kinds(pending), "pending");
        Files.createDirectories(dst);
        Files.copy(shared.resolve("old.jar"), dst.resolve("old.jar"));
        sm.applyTo(pending, List.of(), dst);
        eq(Set.of("new.jar"), jars(dst), "applied");

        TestJars.fabric(folder, "new.jar", "new", "2", "");   // changed after it was checked
        try {
            sm.applyTo(pending, List.of(), dst);
            throw new AssertionError("applied a file that changed after the check");
        } catch (ServerMods.ChangedMeanwhileException expected) {
            eq("new.jar", expected.getMessage(), "names the file");
        }
    }

    // ------------------------------------------------------------------ the plan

    @Test public void planShowsUpdatesRemovalsAndWhatCantRun() throws Exception {
        Path root = dir("plan");
        Path shared = root.resolve("shared"), folder = root.resolve("server-mods");
        ServerMods sm = new ServerMods(folder, root.resolve("state/synced"));
        String needsLib = "\"depends\":{\"lib\":\"*\",\"minecraft\":\">=26.3\"}";
        TestJars.fabric(shared, "lib-1.jar", "lib", "1", "");
        TestJars.fabric(shared, "gadgets-1.0.jar", "gadgets", "1.0", needsLib);
        sm.refresh(shared);

        TestJars.fabric(folder, "gadgets-2.0.jar", "gadgets", "2.0", needsLib);   // update: old file goes by itself
        Files.delete(folder.resolve("lib-1.jar"));                               // gadgets still needs it
        TestJars.fabric(folder, "minimap.jar", "minimap", "3", "\"environment\":\"client\"");
        TestJars.withEntry(folder, "forgemod.jar", "META-INF/mods.toml", "x");
        TestJars.fabric(folder, "oldmc.jar", "oldmc", "1", "\"depends\":{\"minecraft\":\"~1.21.4\"}");

        ModPlan p = ModPlan.build(shared, folder, sm.refresh(shared), "26.3", "0.20.1", MAX);
        eq(List.of("gadgets-1.0.jar"), p.autoRemoved, "the old version is replaced");
        String lines = String.join("\n", p.lines);
        contains(lines, "Update: Gadgets 1.0 → 2.0", "update shown");
        contains(lines, "Remove: Lib 1", "removal shown");
        check(p.removes, "removal flagged");
        eq(2, p.problems.size(), "two files can't go on the server: " + p.problems);
        contains(p.problemText(), "client-only", "client-only explained");
        contains(p.problemText(), "Forge", "Forge explained");
        String warnings = String.join("\n", p.warnings);
        contains(warnings, "needs Minecraft ~1.21.4", "wrong Minecraft version");
        contains(warnings, "Gadgets 2.0 needs the mod \"lib\", which you're removing (Lib 1)", "lost dependency");
        contains(p.summary(), "deletes its blocks", "removal warning in the summary");
    }

    @Test public void planAcceptsBundledDependenciesAndRefusesDuplicates() throws Exception {
        Path root = dir("plan2");
        Path shared = root.resolve("shared"), folder = root.resolve("server-mods");
        ServerMods sm = new ServerMods(folder, root.resolve("state/synced"));
        TestJars.fabricBundle(shared, "fabric-api.jar", "fabric-api", "0.130.0", "\"provides\":[\"fabric\"]",
                "fabric-networking-api-v1");
        sm.refresh(shared);

        TestJars.fabric(folder, "cool.jar", "cool", "1", "\"depends\":{\"fabric\":\"*\",\"fabric-networking-api-v1\":\"*\","
                + "\"fabricloader\":\">=0.16\",\"java\":\">=21\",\"mixinextras\":\">=0.5.0\",\"minecraft\":[\"1.21.4\",\"26.3\"]}");
        ModPlan ok = ModPlan.build(shared, folder, sm.refresh(shared), "26.3", "0.20.1", MAX);
        eq(List.of(), ok.problems, "no problems");
        eq(List.of(), ok.warnings, "bundled modules and the loader's own mixinextras satisfy dependencies");
        eq(List.of("Add: Cool 1"), ok.lines, "one addition");

        TestJars.fabric(folder, "needy.jar", "needy", "1", "\"depends\":{\"missing-lib\":\"*\"}");
        TestJars.fabric(folder, "cool-2.jar", "cool", "2", "");
        ModPlan bad = ModPlan.build(shared, folder, sm.refresh(shared), "26.3", "0.20.1", 100);
        contains(String.join("\n", bad.problems), "cool-2.jar and cool.jar are versions of the same mod", "duplicate ids refused");
        contains(String.join("\n", bad.problems), "GitHub only takes files up to", "size limit");
        contains(String.join("\n", bad.warnings), "needs the mod \"missing-lib\", which isn't in the Server mods folder",
                "missing dependency");
    }
}
