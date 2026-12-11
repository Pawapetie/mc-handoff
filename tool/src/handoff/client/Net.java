package handoff.client;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Collections;
import java.util.Locale;
import java.util.Optional;

/** Network helpers: our Tailscale address, port probes. */
public final class Net {
    private Net() {}

    /** This machine's Tailscale IPv4 (100.64.0.0/10), preferring an interface named like Tailscale. */
    public static Optional<String> tailscaleIPv4() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp()) continue;
                String name = (ni.getName() + " " + ni.getDisplayName()).toLowerCase(Locale.ROOT);
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !inCgnatRange(a)) continue;
                    if (name.contains("tailscale") || name.contains("utun")) return Optional.of(a.getHostAddress());
                    if (fallback == null) fallback = a.getHostAddress();
                }
            }
        } catch (IOException ignored) { }
        return Optional.ofNullable(fallback);
    }

    static boolean inCgnatRange(InetAddress a) {
        byte[] b = a.getAddress();
        return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;   // 100.64.0.0/10
    }

    /** Can we open a TCP connection to "host:port"? */
    public static boolean tcpProbe(String hostPort, Duration timeout) {
        if (hostPort == null || hostPort.isBlank()) return false;
        int colon = hostPort.lastIndexOf(':');
        String host = colon > 0 ? hostPort.substring(0, colon) : hostPort;
        int port = 25565;
        if (colon > 0) {
            try { port = Integer.parseInt(hostPort.substring(colon + 1)); } catch (NumberFormatException e) { return false; }
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * True if nothing is listening on this TCP port locally. Uses a connect probe plus a loopback-only bind,
     * so it never listens on a real network interface (which would trigger a Windows Firewall prompt).
     */
    public static boolean portFree(int port) {
        if (tcpProbe("127.0.0.1:" + port, Duration.ofMillis(500))) return false;
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(false);
            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** A currently free local port (loopback bind only). */
    public static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { return s.getLocalPort(); }
    }
}
