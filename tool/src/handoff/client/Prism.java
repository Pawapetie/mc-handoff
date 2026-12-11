package handoff.client;

import handoff.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Prism Launcher integration: instance checks and "launch + join server". */
public final class Prism {
    private final Path exe;
    private final Path dataDir;
    private final String instanceId;

    public Prism(String exe, String dataDir, String instanceId) {
        this.exe = exe == null || exe.isBlank() ? null : Path.of(exe);
        this.dataDir = dataDir == null || dataDir.isBlank() ? null : Path.of(dataDir);
        this.instanceId = instanceId == null ? "" : instanceId;
    }

    public boolean configured() {
        return exe != null && Files.isRegularFile(exe) && instanceDir() != null && Files.isDirectory(instanceDir());
    }

    public String whatIsMissing() {
        if (exe == null) return "Prism Launcher's location isn't set (prism_exe in local.properties).";
        if (!Files.isRegularFile(exe)) return "Prism Launcher not found at " + exe;
        if (instanceId.isBlank()) return "No Prism instance chosen (prism_instance in local.properties).";
        if (instanceDir() == null || !Files.isDirectory(instanceDir())) return "Prism instance not found: " + instanceDir();
        return null;
    }

    public Path instanceDir() { return dataDir == null || instanceId.isBlank() ? null : dataDir.resolve("instances").resolve(instanceId); }

    /** The instance's game directory: newer Prism uses "minecraft", older ".minecraft". */
    public Path gameDir() {
        Path i = instanceDir();
        if (Files.isDirectory(i.resolve("minecraft"))) return i.resolve("minecraft");
        if (Files.isDirectory(i.resolve(".minecraft"))) return i.resolve(".minecraft");
        return i.resolve("minecraft");
    }

    public Path modsDir() { return gameDir().resolve("mods"); }

    /** Problems if the instance's Minecraft / Fabric Loader versions don't match the pack (empty = OK). */
    public List<String> versionProblems(String mcVersion, String loaderVersion) {
        List<String> problems = new ArrayList<>();
        Path pack = instanceDir().resolve("mmc-pack.json");
        try {
            Map<String, Object> root = Json.obj(Json.parse(Files.readString(pack, StandardCharsets.UTF_8)));
            String mc = null, loader = null;
            for (Object c : Json.arr(root.get("components"))) {
                Map<String, Object> m = Json.obj(c);
                String uid = Json.str(m.get("uid"));
                if ("net.minecraft".equals(uid)) mc = Json.str(m.get("version"));
                if ("net.fabricmc.fabric-loader".equals(uid)) loader = Json.str(m.get("version"));
            }
            if (mcVersion != null && !mcVersion.isBlank() && !mcVersion.equals(mc))
                problems.add("Your Prism instance uses Minecraft " + mc + " but the world needs " + mcVersion + ".");
            if (loader == null)
                problems.add("Your Prism instance doesn't have Fabric Loader installed.");
            else if (loaderVersion != null && !loaderVersion.isBlank() && !loaderVersion.equals(loader))
                problems.add("Your Prism instance uses Fabric Loader " + loader + " but the world uses " + loaderVersion + ".");
        } catch (IOException | RuntimeException e) {
            problems.add("Couldn't read the Prism instance settings (" + pack + ").");
        }
        return problems;
    }

    /** Start Minecraft via Prism and auto-join {@code server} ("host:port"). Returns immediately. */
    public void launch(String server) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(exe.toString(), "--launch", instanceId));
        if (server != null && !server.isBlank()) { cmd.add("--server"); cmd.add(server); }
        new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }
}
