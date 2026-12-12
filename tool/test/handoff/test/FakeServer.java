package handoff.test;

import handoff.util.Props;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Stands in for the Minecraft dedicated server in tests. Run in the server directory:
 * reads server.properties, listens on the game port and RCON (loopback only), prints the "Done" line,
 * and on "stop" writes world files, prints the "saved" line and exits.
 * <p>
 * Modes (arguments): {@code crash} (exit 1 at start with a crash report), {@code hang} (never exit after
 * saving), {@code slow} (3 s before Done), {@code oddlist} ("list" replies in an unknown format).
 * A mod whose file name contains "crashes-server" in {@code mods/}, or a {@code motd} containing it, also crashes it at
 * start, like a broken mod or setting. Each successful start appends the settings it read to
 * {@code world/data/starts.txt}; on stop it records the mods it ran with in {@code world/data/mods.txt}.
 * RCON commands: list, stop, whitelist add NAME, op NAME, time set day, say TEXT, fake join NAME, fake leave NAME.
 */
public final class FakeServer {
    private static final List<String> players = new CopyOnWriteArrayList<>();
    private static final AtomicBoolean stopping = new AtomicBoolean();
    private static Set<String> modes;

    public static void main(String[] args) throws Exception {
        modes = Set.of(args);
        Path dir = Path.of("").toAbsolutePath();
        Props p = Props.load(dir.resolve("server.properties"));
        int port = p.getInt("server-port", 25565);
        int rconPort = p.getInt("rcon.port", 25575);
        String pw = p.get("rcon.password", "");
        say("Starting minecraft server version 26.3 (fake)");
        if (modes.contains("crash") || mods().stream().anyMatch(m -> m.contains("crashes-server"))
                || p.get("motd", "").contains("crashes-server")) {
            Files.createDirectories(dir.resolve("crash-reports"));
            Files.writeString(dir.resolve("crash-reports").resolve("crash-" + System.nanoTime() + "-server.txt"),
                    "---- Minecraft Crash Report ----\n// fake crash\n", StandardCharsets.UTF_8);
            say("Encountered an unexpected exception (fake crash)");
            System.exit(1);
        }
        InetAddress lo = InetAddress.getLoopbackAddress();
        ServerSocket game;
        try {
            game = new ServerSocket(port, 50, lo);
        } catch (IOException e) {
            say("**** FAILED TO BIND TO PORT!");
            System.exit(1);
            return;
        }
        ServerSocket rcon = new ServerSocket(rconPort, 50, lo);
        daemon(() -> { while (true) { try (Socket s = game.accept()) { /* probe */ } catch (IOException e) { return; } } });
        daemon(() -> { while (true) { try { Socket s = rcon.accept(); daemon(() -> serve(s, pw)); } catch (IOException e) { return; } } });
        daemon(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) if (line.strip().equals("stop")) stop();
            } catch (IOException ignored) { }
        });
        if (modes.contains("slow")) Thread.sleep(3000);
        Files.createDirectories(dir.resolve("world").resolve("data"));
        Files.writeString(dir.resolve("world").resolve("data").resolve("starts.txt"),
                "view-distance=" + p.get("view-distance", "") + " level-name=" + p.get("level-name", "")
                        + " online-mode=" + p.get("online-mode", "") + " mods=" + String.join(",", mods()) + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        say("Done (0.123s)! For help, type \"help\"");
        while (true) Thread.sleep(1000);
    }

    private static void serve(Socket s, String pw) {
        try (s) {
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            boolean authed = false;
            while (true) {
                int len = Integer.reverseBytes(in.readInt());
                byte[] rest = new byte[len];
                in.readFully(rest);
                ByteBuffer b = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN);
                int id = b.getInt();
                int type = b.getInt();
                String body = new String(rest, 8, len - 10, StandardCharsets.UTF_8);
                if (type == 3) {
                    authed = body.equals(pw);
                    send(out, authed ? id : -1, 2, "");
                } else if (type == 2 && authed) {
                    send(out, id, 0, command(body));
                } else {
                    send(out, -1, 2, "");
                }
            }
        } catch (IOException ignored) {
            // client closed
        }
    }

    private static String command(String cmd) {
        String c = cmd.strip();
        if (c.equals("list") && modes.contains("oddlist")) return "Online players (" + players.size() + "): ???";
        if (c.equals("list"))
            return "There are " + players.size() + " of a max of 8 players online: " + String.join(", ", players);
        if (c.startsWith("fake join ")) { players.add(c.substring(10)); return "joined"; }
        if (c.startsWith("fake leave ")) { players.remove(c.substring(11)); return "left"; }
        if (c.startsWith("whitelist add ")) {
            String name = c.substring(14);
            return addTo("whitelist.json", name) ? "Added " + name + " to the whitelist" : "error";
        }
        if (c.startsWith("op ")) {
            String name = c.substring(3);
            return addTo("ops.json", name) ? "Made \u00A7e" + name + "\u00A7r a server operator" : "error";
        }
        if (c.equals("time set day")) return "Set the time to 1000";
        if (c.startsWith("say ")) return "";
        if (c.equals("stop")) { daemon(FakeServer::stop); return "Stopping the server"; }
        return "Unknown command";
    }

    /** Append {"name":NAME} to a JSON list file like whitelist.json / ops.json. */
    private static boolean addTo(String file, String name) {
        try {
            Path w = Path.of(file);
            String prev = Files.exists(w) ? Files.readString(w).strip() : "[]";
            String entry = "{\"name\":\"" + name + "\"}";
            String next = prev.equals("[]") ? "[" + entry + "]" : prev.substring(0, prev.length() - 1) + "," + entry + "]";
            Files.writeString(w, next);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void stop() {
        if (!stopping.compareAndSet(false, true)) return;
        try {
            say("Stopping server");
            say("Saving worlds");
            Path world = Path.of("world");
            Files.createDirectories(world.resolve("region"));
            Files.createDirectories(world.resolve("data"));
            // Binary content with CR/LF/NUL bytes: must survive git byte-for-byte.
            byte[] level = new byte[4096];
            for (int i = 0; i < level.length; i++) level[i] = (byte) (i * 31 + 7);
            level[0] = '\r'; level[1] = '\n'; level[2] = 0;
            Files.write(world.resolve("level.dat"), level);
            Files.write(world.resolve("region").resolve("r.0.0.mca"), ("region " + Instant.now()).getBytes(StandardCharsets.UTF_8));
            Files.writeString(world.resolve("data").resolve("sessions.txt"), "session " + ProcessHandle.current().pid() + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            Files.writeString(world.resolve("data").resolve("mods.txt"), String.join("\n", mods()) + "\n", StandardCharsets.UTF_8);
            Files.writeString(world.resolve("session.lock"), "lock");   // must be ignored by git
            say("ThreadedAnvilChunkStorage: All dimensions are saved");
        } catch (IOException e) {
            say("save failed: " + e);
            System.exit(2);
        }
        if (modes.contains("hang")) return;   // like a Fabric server that never exits after saving
        System.out.flush();
        System.exit(0);
    }

    /** Jar names in ./mods, sorted. */
    private static List<String> mods() {
        Path dir = Path.of("mods");
        if (!Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".jar")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static void send(OutputStream out, int id, int type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + 4 + b.length + 2).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(4 + 4 + b.length + 2).putInt(id).putInt(type).put(b).put((byte) 0).put((byte) 0);
        synchronized (out) {
            out.write(buf.array());
            out.flush();
        }
    }

    private static void say(String msg) {
        System.out.println("[" + java.time.LocalTime.now().withNano(0) + "] [Server thread/INFO]: " + msg);
        System.out.flush();
    }

    private static void daemon(Runnable r) {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.start();
    }
}
