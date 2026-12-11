package handoff.server;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/** Follows a growing log file from a given offset (the server's stdout is redirected into it). */
public final class LogTail implements AutoCloseable {
    private final Path file;
    private final Consumer<String> onLine;
    private final Deque<String> recent = new ArrayDeque<>();
    private final Thread thread;
    private volatile boolean running = true;
    private long pos;

    public volatile boolean doneSeen;
    public volatile boolean savedSeen;
    public volatile boolean bindFailed;

    public LogTail(Path file, long startOffset, Consumer<String> onLine) {
        this.file = file;
        this.onLine = onLine;
        this.pos = startOffset;
        this.thread = new Thread(this::loop, "server-log-tail");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    private void loop() {
        java.io.ByteArrayOutputStream partial = new java.io.ByteArrayOutputStream();
        while (running) {
            try {
                if (Files.exists(file)) {
                    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                        long len = raf.length();
                        if (len < pos) { pos = 0; partial.reset(); }   // file was replaced
                        if (len > pos) {
                            raf.seek(pos);
                            byte[] buf = new byte[(int) Math.min(len - pos, 1 << 20)];
                            raf.readFully(buf);
                            pos += buf.length;
                            // Split on '\n' bytes before decoding, so a multi-byte character is never cut in half.
                            for (byte b : buf) {
                                if (b == '\n') {
                                    handle(partial.toString(StandardCharsets.UTF_8).replace("\r", ""));
                                    partial.reset();
                                } else {
                                    partial.write(b);
                                }
                            }
                        }
                    }
                }
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return;
            } catch (IOException ignored) {
                // retry next round
            }
        }
    }

    private void handle(String line) {
        if (ServerLog.DONE.matcher(line).find()) doneSeen = true;
        if (ServerLog.SAVED.matcher(line).find()) savedSeen = true;
        if (ServerLog.BIND_FAILED.matcher(line).find()) bindFailed = true;
        synchronized (recent) {
            recent.addLast(line);
            while (recent.size() > 200) recent.removeFirst();
        }
        if (onLine != null) onLine.accept(line);
    }

    public List<String> recentLines() {
        synchronized (recent) { return new ArrayList<>(recent); }
    }

    @Override public void close() {
        running = false;
        thread.interrupt();
    }
}
