package handoff.mods;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * What applying the Server mods folder's pending changes would do (DESIGN.md §3.1), checked before anything is
 * changed:
 * <ul>
 *   <li><b>problems</b> stop the changes (files that can't work on the server, or can't be uploaded);</li>
 *   <li><b>warnings</b> are shown and the player decides (our version checks only advise: if a mod really can't
 *       load, the server doesn't start and the world is released unchanged).</li>
 * </ul>
 * A new file with the same mod id as an untouched shared file is an update: the old file goes.
 */
public final class ModPlan {
    /** Dependencies every server has (or that aren't mods). Fabric Loader 0.15+ itself provides "mixinextras". */
    private static final Set<String> BUILT_IN = Set.of("minecraft", "java", "fabricloader", "fabric-loader", "mixinextras");

    public final List<ServerMods.Change> changes;
    /** Shared files to delete because a new version of the same mod replaces them. */
    public final List<String> autoRemoved = new ArrayList<>();
    public final List<String> lines = new ArrayList<>();
    public final List<String> problems = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();
    /** Labels of the mods being added or updated (for "the server didn't start" messages). */
    public final List<String> incomingLabels = new ArrayList<>();
    public boolean removes;

    private ModPlan(List<ServerMods.Change> changes) { this.changes = List.copyOf(changes); }

    public boolean hasProblems() { return !problems.isEmpty(); }

    /**
     * @param shared   pack/mods in the world copy (the shared list now)
     * @param folder   the Server mods folder
     * @param changes  its pending changes against {@code shared}
     */
    public static ModPlan build(Path shared, Path folder, List<ServerMods.Change> changes, String mcVersion,
                                String loaderVersion, long maxBytes) throws IOException {
        ModPlan plan = new ModPlan(changes);
        Map<String, ModJar> current = readAll(shared);
        Set<String> touched = new HashSet<>();
        Map<String, ModJar> incoming = new LinkedHashMap<>();
        for (ServerMods.Change c : changes) {
            touched.add(c.file());
            if (c.kind() != ServerMods.Kind.REMOVE) incoming.put(c.file(), ModJar.read(folder.resolve(c.file())));
        }

        // Files that can't go on the server at all.
        for (var e : incoming.entrySet()) {
            String file = e.getKey();
            ModJar m = e.getValue();
            long size = Files.size(folder.resolve(file));
            if (size > maxBytes)
                plan.problems.add(file + " is " + (size >> 20) + " MB, but GitHub only takes files up to " + (maxBytes >> 20) + " MB.");
            switch (m.kind()) {
                case UNREADABLE -> plan.problems.add(file + " can't be opened as a mod file. Is it still downloading?");
                case NOT_A_MOD -> plan.problems.add(file + " isn't a Minecraft mod.");
                case FORGE -> plan.problems.add(file + " is a Forge or NeoForge mod, but this world runs Fabric. "
                        + "Download the Fabric version of the mod instead.");
                case QUILT -> plan.problems.add(file + " is a Quilt mod, but this world runs Fabric. "
                        + "Download the Fabric version of the mod instead.");
                case FABRIC -> {
                    if (m.clientOnly())
                        plan.problems.add(m.label() + " (" + file + ") is a client-only mod: it does nothing on a server. "
                                + "Put it in your own Minecraft's mods instead, and delete it from the Server mods folder.");
                    else if (m.problem() != null)
                        plan.warnings.add("Couldn't check " + file + ": " + m.problem() + ".");
                }
            }
        }

        // The resulting shared list; a new version of a mod replaces the old one.
        Map<String, ModJar> result = new TreeMap<>(current);
        for (ServerMods.Change c : changes) result.remove(c.file());
        result.putAll(incoming);
        Map<String, ModJar> updates = new LinkedHashMap<>();   // new file → the old version it replaces
        Map<String, List<String>> newById = new LinkedHashMap<>();
        for (var e : incoming.entrySet())
            if (e.getValue().kind() == ModJar.Kind.FABRIC && e.getValue().id() != null)
                newById.computeIfAbsent(e.getValue().id(), k -> new ArrayList<>()).add(e.getKey());
        Set<String> reportedIds = new HashSet<>();
        for (var e : newById.entrySet()) {
            if (e.getValue().size() > 1) {
                plan.problems.add(String.join(" and ", e.getValue()) + " are versions of the same mod ("
                        + incoming.get(e.getValue().getFirst()).label() + "). Delete the one you don't want.");
                reportedIds.add(e.getKey());
                continue;
            }
            String newFile = e.getValue().getFirst();
            for (var c : current.entrySet()) {
                if (touched.contains(c.getKey()) || !e.getKey().equals(c.getValue().id())) continue;
                plan.autoRemoved.add(c.getKey());
                updates.put(newFile, c.getValue());
                result.remove(c.getKey());
            }
        }
        Map<String, List<String>> byId = new LinkedHashMap<>();
        for (var e : result.entrySet())
            if (e.getValue().id() != null) byId.computeIfAbsent(e.getValue().id(), k -> new ArrayList<>()).add(e.getKey());
        for (var e : byId.entrySet())
            if (e.getValue().size() > 1 && reportedIds.add(e.getKey()))
                plan.problems.add(String.join(" and ", e.getValue()) + " are versions of the same mod ("
                        + result.get(e.getValue().getFirst()).label() + "). Delete the one you don't want.");

        // Advice: versions and dependencies. Only for new files, or for mods that lose something they need.
        for (var e : incoming.entrySet()) {
            ModJar m = e.getValue();
            if (m.kind() != ModJar.Kind.FABRIC || m.clientOnly()) continue;
            Object mc = m.depends().get("minecraft");
            if (mc != null && Boolean.FALSE.equals(Versions.satisfies(mcVersion, mc)))
                plan.warnings.add(m.label() + " says it needs Minecraft " + Versions.describe(mc) + ", but the world runs "
                        + mcVersion + ". The server will most likely refuse to start.");
            Object fl = m.depends().get("fabricloader");
            if (fl != null && Boolean.FALSE.equals(Versions.satisfies(loaderVersion, fl)))
                plan.warnings.add(m.label() + " says it needs Fabric Loader " + Versions.describe(fl)
                        + ", but the world has " + loaderVersion + ". The server will most likely refuse to start.");
        }
        Set<String> providedAfter = provided(result.values());
        Set<String> providedBefore = provided(current.values());
        for (var e : result.entrySet()) {
            boolean isNew = incoming.containsKey(e.getKey());
            for (String dep : e.getValue().depends().keySet()) {
                if (BUILT_IN.contains(dep) || providedAfter.contains(dep)) continue;
                if (!isNew && !providedBefore.contains(dep)) continue;   // was already missing: not this change's doing
                String gone = providers(current, dep);
                plan.warnings.add(e.getValue().label() + " needs the mod \"" + dep + "\", "
                        + (gone.isEmpty() ? "which isn't in the Server mods folder. Add it too, or the server won't start."
                        : "which you're removing (" + gone + "). The server won't start without it."));
            }
        }

        // What the player is asked to confirm.
        for (ServerMods.Change c : changes) {
            switch (c.kind()) {
                case ADD -> {
                    ModJar n = incoming.get(c.file());
                    ModJar old = updates.get(c.file());
                    plan.lines.add(old == null ? "Add: " + n.label() : "Update: " + old.label() + " → " + versionOrFile(n));
                    plan.incomingLabels.add(n.label());
                }
                case REPLACE -> {
                    ModJar n = incoming.get(c.file()), old = current.get(c.file());
                    boolean sameVersion = old != null && n.version() != null && n.version().equals(old.version());
                    plan.lines.add(old == null || sameVersion ? "Replace: " + n.label() + " (" + c.file() + " changed)"
                            : "Update: " + old.label() + " → " + versionOrFile(n));
                    plan.incomingLabels.add(n.label());
                }
                case REMOVE -> {
                    ModJar old = current.get(c.file());
                    plan.lines.add("Remove: " + (old == null ? c.file() : old.label()));
                    plan.removes = true;
                }
            }
        }
        return plan;
    }

    /** The confirmation text. */
    public String summary() {
        StringBuilder sb = new StringBuilder("These changes in your Server mods folder will go into the shared world:\n\n");
        for (String l : lines) sb.append("• ").append(l).append('\n');
        if (removes || !warnings.isEmpty()) sb.append('\n');
        if (removes)
            sb.append("⚠ Removing a mod deletes its blocks, items and creatures from the world. Only an older save brings them back.\n");
        for (String w : warnings) sb.append("⚠ ").append(w).append('\n');
        sb.append("\nThe changes are kept only if the server starts with them, and from then on every host uses them.");
        if (!incomingLabels.isEmpty())
            sb.append(" Mods that add blocks, items or creatures must also be in each player's own Minecraft.");
        return sb.toString();
    }

    /** Why the changes can't be applied, and what to do. */
    public String problemText() {
        StringBuilder sb = new StringBuilder("Some files in your Server mods folder can't go on the server:\n\n");
        for (String p : problems) sb.append("• ").append(p).append('\n');
        sb.append("\nNothing has been changed. Fix the Server mods folder and press Play again, or play now with the "
                + "mods the server already has (your changes stay in the folder).");
        return sb.toString();
    }

    private static String versionOrFile(ModJar m) {
        return m.version() != null && !m.version().isBlank() && !m.version().startsWith("$") ? m.version() : m.file();
    }

    private static Map<String, ModJar> readAll(Path dir) throws IOException {
        Map<String, ModJar> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String n = p.getFileName().toString();
                if (ServerMods.isJar(n)) out.put(n, ModJar.read(p));
            }
        }
        return out;
    }

    private static Set<String> provided(Iterable<ModJar> mods) {
        Set<String> s = new HashSet<>();
        for (ModJar m : mods) s.addAll(m.provides());
        return s;
    }

    private static String providers(Map<String, ModJar> mods, String id) {
        Set<String> names = new LinkedHashSet<>();
        for (ModJar m : mods.values()) if (m.provides().contains(id)) names.add(m.label());
        return String.join(", ", names);
    }
}
