package handoff.test;

import handoff.server.ServerFiles;
import handoff.settings.ServerSettings;
import handoff.settings.SettingsPlan;
import handoff.sync.SyncedFolder;
import handoff.util.Props;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static handoff.test.Assert.check;
import static handoff.test.Assert.contains;
import static handoff.test.Assert.eq;

/** The Server settings folder (DESIGN.md §3.2): the three-way sync of nested files, the checks, the managed keys. */
public final class SettingsTests {
    private static final long MAX = 95L * 1024 * 1024;

    private static Path dir(String name) throws IOException {
        Path p = Fixture.toolRoot().resolve("tool").resolve("test-runs")
                .resolve(name + "-" + System.currentTimeMillis() + "-" + (System.nanoTime() % 100000));
        Files.createDirectories(p);
        return p;
    }

    private static void write(Path p, String text) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    private static String read(Path p) throws IOException { return Files.readString(p, StandardCharsets.UTF_8); }

    private static String kinds(List<SyncedFolder.Change> changes) {
        return changes.stream().map(c -> c.kind() + " " + c.file()).collect(Collectors.joining(", "));
    }

    private static final String BASE = "motd=Our shared world\ndifficulty=hard\nview-distance=10\nonline-mode=true\n";

    @Test public void settingsFolderMirrorsServerPropertiesAndModConfigs() throws Exception {
        Path root = dir("settings-sync");
        Path server = root.resolve("world/server"), folder = root.resolve("server-settings");
        write(server.resolve("server.base.properties"), BASE);
        write(server.resolve("config/c2me.toml"), "threads = 4\n");
        write(server.resolve("config/servercore/config.yml"), "a: 1\n");
        write(server.resolve("config/old/x.txt"), "x\n");
        write(server.resolve("config/.DS_Store"), "junk");
        ServerSettings st = new ServerSettings(folder, root.resolve("state/server-settings.synced"));

        st.ensureFolder(server);
        eq(BASE, read(folder.resolve("server.properties")), "server.base.properties shows as server.properties");
        eq("a: 1\n", read(folder.resolve("config/servercore/config.yml")), "nested mod configs copied");
        check(!Files.exists(folder.resolve("config/.DS_Store")), "system junk is never synced");
        check(Files.exists(folder.resolve(ServerSettings.README)), "explains itself");
        eq(List.of(), st.refresh(server), "nothing pending after the first sync");

        write(folder.resolve("server.properties"), BASE.replace("view-distance=10", "view-distance=12"));
        write(folder.resolve("config/new.json"), "{}");
        Files.delete(folder.resolve("config/servercore/config.yml"));
        write(folder.resolve("config/c2me.toml~"), "editor backup");
        write(server.resolve("config/c2me.toml"), "threads = 6\n");   // the server rewrote its config
        Files.delete(server.resolve("config/old/x.txt"));               // and dropped an old one
        List<SyncedFolder.Change> p = st.refresh(server);
        eq("ADD config/new.json, REMOVE config/servercore/config.yml, REPLACE server.properties", kinds(p),
                "the player's three changes are pending");
        eq("threads = 6\n", read(folder.resolve("config/c2me.toml")), "an untouched file follows the world");
        check(!Files.exists(folder.resolve("config/old")), "a folder the sync leaves empty is tidied up");
        check(Files.exists(folder.resolve("config/c2me.toml~")), "editor backups are left alone (and aren't changes)");

        Files.delete(folder.resolve("server.properties"));
        p = st.refresh(server);
        eq(BASE, read(folder.resolve("server.properties")), "a deleted server.properties comes back from the world");
        eq("ADD config/new.json, REMOVE config/servercore/config.yml", kinds(p), "and isn't a change");

        write(folder.resolve("server.properties"), BASE.replace("view-distance=10", "view-distance=12"));
        p = st.refresh(server);
        st.applyTo(p, List.of(), server);
        eq("12", Props.load(server.resolve("server.base.properties")).get("view-distance"),
                "server.properties goes into server.base.properties");
        check(Files.exists(server.resolve("config/new.json")), "new config added");
        check(!Files.exists(server.resolve("config/servercore/config.yml")), "deleted config removed");
        eq(List.of(), st.pendingAgainst(server, true), "nothing waits once the world has the changes");
        eq(3, st.pending().size(), "...without moving the snapshot mid-session");
        eq(List.of(), st.refresh(server), "the next sync agrees");
    }

    @Test public void settingsPlanRefusesManagedKeysAndBadValues() throws Exception {
        Path root = dir("settings-plan");
        Path server = root.resolve("world/server"), folder = root.resolve("server-settings");
        write(server.resolve("server.base.properties"), BASE + "server-port=25565\n");
        ServerSettings st = new ServerSettings(folder, root.resolve("state/server-settings.synced"));
        st.ensureFolder(server);

        write(folder.resolve("server.properties"), "motd=Hello there\ndifficulty=normal\nview-distance=12\n"
                + "online-mode=true\npvp=false\nlevel-seed=123\n");   // server-port line deleted: no effect
        SettingsPlan ok = SettingsPlan.build(server, folder, st.refresh(server), 25565, MAX);
        eq(List.of(), ok.problems, "nothing wrong");
        String lines = String.join("\n", ok.lines);
        contains(lines, "view-distance: 10 → 12", "a change shown as old → new");
        contains(lines, "motd: Our shared world → Hello there", "text values shown");
        contains(lines, "pvp = false (new)", "a new setting shown");
        check(!lines.contains("server-port"), "deleting a managed setting has no effect and isn't listed");
        contains(String.join("\n", ok.warnings), "level-seed only affects parts of the world nobody has visited", "world generation warning");
        contains(ok.summary(), "kept only if the server starts with them", "summary");

        write(folder.resolve("server.properties"), "motd=Hi\nonline-mode=false\nlevel-name=other\ndifficulty=impossible\n"
                + "view-distance=99\npvp=maybe\nmax-players=ten\nrcon.password=x\n");
        SettingsPlan bad = SettingsPlan.build(server, folder, st.refresh(server), 25565, MAX);
        String problems = String.join("\n", bad.problems);
        contains(problems, "online-mode can't be turned off", "online-mode refused (D-018)");
        contains(problems, "level-name is managed by the Play tool", "level-name refused (only server/world is saved)");
        contains(problems, "rcon.password is managed by the Play tool", "RCON refused");
        contains(problems, "difficulty must be one of easy, hard, normal, peaceful", "bad choice");
        contains(problems, "view-distance must be a whole number from 2 to 32", "out of range");
        contains(problems, "pvp must be true or false", "bad boolean");
        contains(problems, "max-players must be a whole number", "not a number");
        contains(bad.problemText(), "Nothing has been changed", "explains that nothing changed");

        write(folder.resolve("server.properties"), BASE + "# just a comment\n");
        write(folder.resolve("config/big.dat"), "x".repeat(2048));
        SettingsPlan p3 = SettingsPlan.build(server, folder, st.refresh(server), 25565, 1024);
        contains(String.join("\n", p3.lines), "nothing that changes the server", "comment-only edit");
        contains(String.join("\n", p3.lines), "Add: config/big.dat", "config file listed");
        contains(String.join("\n", p3.problems), "GitHub only takes files up to", "size limit");
    }

    @Test public void generatedServerPropertiesPinsTheManagedSettings() throws Exception {
        Path server = dir("settings-gen");
        write(server.resolve("server.base.properties"), BASE + "level-name=elsewhere\nonline-mode=false\nview-distance=12\n");
        ServerFiles.writeServerProperties(server, 25570, 25580, "pw");
        Props p = Props.load(server.resolve("server.properties"));
        eq("world", p.get("level-name"), "level-name pinned: only server/world is saved");
        eq("true", p.get("online-mode"), "online-mode pinned");
        eq("25570", p.get("server-port"), "port from the tool");
        eq("25580", p.get("rcon.port"), "rcon port");
        eq("12", p.get("view-distance"), "the shared settings are kept");
        eq("hard", p.get("difficulty"), "the shared settings are kept");
    }
}
