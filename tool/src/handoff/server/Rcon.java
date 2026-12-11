package handoff.server;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Minimal Source/Minecraft RCON client. One request at a time. */
public final class Rcon implements Closeable {
    public static final int TYPE_RESPONSE = 0;
    public static final int TYPE_COMMAND = 2;
    public static final int TYPE_LOGIN = 3;

    public static final class AuthException extends IOException {
        public AuthException() { super("RCON password rejected"); }
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int nextId = 1;

    private Rcon(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    public static Rcon connect(String host, int port, String password, Duration timeout) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
            s.setSoTimeout((int) Math.max(timeout.toMillis(), 5000));
            Rcon r = new Rcon(s);
            int id = r.send(TYPE_LOGIN, password);
            Packet p = r.read();
            // Some servers send an empty RESPONSE before the auth reply.
            if (p.type == TYPE_RESPONSE && p.id == id) p = r.read();
            if (p.id == -1) throw new AuthException();
            return r;
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    public synchronized String command(String cmd) throws IOException {
        int id = send(TYPE_COMMAND, cmd);
        Packet p = read();
        while (p.id != id) p = read();   // skip stray packets
        return p.body;
    }

    private int send(int type, String body) throws IOException {
        int id = nextId++;
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + 4 + b.length + 2).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(4 + 4 + b.length + 2).putInt(id).putInt(type).put(b).put((byte) 0).put((byte) 0);
        out.write(buf.array());
        out.flush();
        return id;
    }

    private record Packet(int id, int type, String body) {}

    private Packet read() throws IOException {
        int len = Integer.reverseBytes(in.readInt());
        if (len < 10 || len > 1 << 20) throw new IOException("bad RCON packet length " + len);
        byte[] rest = new byte[len];
        in.readFully(rest);
        ByteBuffer buf = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt();
        int type = buf.getInt();
        String body = new String(rest, 8, len - 10, StandardCharsets.UTF_8);
        return new Packet(id, type, body);
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
