package handoff.app;

import handoff.git.WorldRepo;
import handoff.util.Props;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** pack.properties from the world repo: versions, requirements, mod excludes, players. */
public record Pack(String mcVersion, String fabricLoader, String toolMinVersion,
                   Set<String> serverExclude, Set<String> clientExclude, List<String> players) {

    public static Pack read(WorldRepo repo, String commit) {
        return parse(repo.readFile(commit, WorldRepo.PACK_FILE));
    }

    public static Pack parse(String text) {
        Props p = Props.parse(text);
        return new Pack(p.get("mc_version", ""), p.get("fabric_loader", ""), p.get("tool_min_version", "0"),
                csv(p.get("server_exclude", "")), csv(p.get("client_exclude", "")),
                List.copyOf(csv(p.get("players", ""))));
    }

    private static Set<String> csv(String s) {
        Set<String> out = new LinkedHashSet<>();
        Arrays.stream(s.split(",")).map(String::strip).filter(x -> !x.isEmpty()).forEach(out::add);
        return out;
    }
}
