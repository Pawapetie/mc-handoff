package handoff.app;

import handoff.core.Config;
import handoff.git.GitException;
import handoff.git.GitResult;
import handoff.git.WorldRepo;
import handoff.util.Json;
import handoff.util.Log;
import handoff.util.Props;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * One-time admin command: seed an EMPTY GitHub repo with the world skeleton (template files, pinned Fabric
 * server launcher, lock FREE). Usage: init-world [--players a,b] [--loader X] [--installer Y] [--no-download]
 */
public final class InitWorld {
    private InitWorld() {}

    public static void run(Config cfg, String[] args, Log log) throws Exception {
        String players = "", loader = "", installer = "";
        boolean download = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--players" -> players = args[++i];
                case "--loader" -> loader = args[++i];
                case "--installer" -> installer = args[++i];
                case "--no-download" -> download = false;
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (cfg.worldRepoUrl.isBlank()) throw new IllegalStateException("world_repo_url is not set");
        WorldRepo repo = new WorldRepo(cfg.gitExe, cfg.worldDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        if (repo.exists()) throw new IllegalStateException(cfg.worldDir + " already exists; init-world is only for a brand-new world");
        WorldRepo probe = new WorldRepo(cfg.gitExe, cfg.stateDir, cfg.stateDir, cfg.machineName, cfg.authorEmail());
        GitResult check = probe.git().run(Duration.ofSeconds(90), "ls-remote", cfg.worldRepoUrl, WorldRepo.MAIN);
        if (!check.ok()) throw new GitException("cannot reach the world repo", check);
        if (!check.out().isBlank())
            throw new IllegalStateException("the world repo already has a main branch; refusing to overwrite it");
        log.info("cloning empty world repo " + cfg.worldRepoUrl);
        repo.cloneFrom(cfg.worldRepoUrl);
        repo.git().ok(Duration.ofSeconds(30), "symbolic-ref", "HEAD", WorldRepo.MAIN);

        Path tpl = cfg.toolRoot.resolve("world-template");
        Path w = cfg.worldDir;
        copy(tpl.resolve("dot-gitattributes"), w.resolve(".gitattributes"));
        copy(tpl.resolve("dot-gitignore"), w.resolve(".gitignore"));
        copy(tpl.resolve("lock.properties"), w.resolve("lock.properties"));
        Files.createDirectories(w.resolve("server"));
        copy(tpl.resolve("server").resolve("server.base.properties"), w.resolve("server").resolve("server.base.properties"));
        Files.createDirectories(w.resolve("pack").resolve("mods"));
        Files.writeString(w.resolve("pack").resolve("README.txt"),
                "pack/mods holds the server's Fabric mods. Change them with the Server mods folder in the Play window,\n"
                        + "never by editing this repo.\n",
                StandardCharsets.UTF_8);

        Props pack = Props.parse(Files.readString(tpl.resolve("pack.properties"), StandardCharsets.UTF_8));
        pack.put("players", players);
        String mc = pack.get("mc_version", "26.3");
        if (download) {
            HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(20)).build();
            if (loader.isBlank()) loader = latestStable(http, "https://meta.fabricmc.net/v2/versions/loader/" + mc, true);
            if (installer.isBlank()) installer = latestStable(http, "https://meta.fabricmc.net/v2/versions/installer", false);
            String url = "https://meta.fabricmc.net/v2/versions/loader/" + mc + "/" + loader + "/" + installer + "/server/jar";
            log.info("downloading Fabric server launcher: " + url);
            HttpResponse<Path> resp = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(5)).build(),
                    HttpResponse.BodyHandlers.ofFile(w.resolve("server").resolve("fabric-server-launch.jar")));
            if (resp.statusCode() != 200) throw new IOException("download failed: HTTP " + resp.statusCode());
        }
        pack.put("fabric_loader", loader);
        pack.put("fabric_installer", installer);
        Files.writeString(w.resolve("pack.properties"), pack.serialize(), StandardCharsets.UTF_8);

        repo.addAll();
        String commit = repo.commitIndex(null, "Initialize shared world (Minecraft " + mc + ", Fabric " + loader + ")", Instant.now());
        GitResult r = repo.push(commit, null, Duration.ofMinutes(10));
        if (!r.ok()) throw new GitException("first push failed", r);
        repo.updateRef(WorldRepo.MAIN, commit);
        repo.fetch();
        log.info("world initialised: " + commit);
        System.out.println("OK: the shared world is set up (" + commit.substring(0, 10) + ").");
    }

    private static void copy(Path from, Path to) throws IOException {
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
    }

    /** First entry with stable=true (loader list nests it under "loader"). */
    private static String latestStable(HttpClient http, String url, boolean nested) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " from " + url);
        String first = null;
        for (Object o : Json.arr(Json.parse(r.body()))) {
            Map<String, Object> e = Json.obj(o);
            if (nested) e = Json.obj(e.get("loader"));
            String v = Json.str(e.get("version"));
            if (v == null) continue;
            if (first == null) first = v;
            if (Boolean.TRUE.equals(e.get("stable"))) return v;
        }
        if (first == null) throw new IOException("no versions listed at " + url);
        return first;
    }
}
