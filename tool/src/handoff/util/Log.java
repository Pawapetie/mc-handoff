package handoff.util;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Minimal logger: appends to a file and forwards lines to listeners (e.g. the UI details pane). */
public final class Log {
    private final Writer out;
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

    public Log(Path file) {
        Writer w = null;
        if (file != null) {
            try {
                Files.createDirectories(file.toAbsolutePath().getParent());
                w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                System.err.println("cannot open log " + file + ": " + e);
            }
        }
        this.out = w;
    }

    public static Log console() { return new Log(null); }

    public void addListener(Consumer<String> l) { listeners.add(l); }

    public synchronized void info(String msg) { write("INFO", msg); }

    public synchronized void warn(String msg) { write("WARN", msg); }

    public synchronized void error(String msg, Throwable t) {
        write("ERROR", msg + (t == null ? "" : ": " + t));
        if (t != null && out != null) {
            try {
                for (StackTraceElement e : t.getStackTrace()) out.write("    at " + e + "\n");
                out.flush();
            } catch (IOException ignored) { }
        }
    }

    private void write(String level, String msg) {
        String line = Times.iso(Instant.now()) + " " + level + " " + msg;
        if (out != null) {
            try { out.write(line + "\n"); out.flush(); } catch (IOException ignored) { }
        } else {
            System.out.println(line);
        }
        for (Consumer<String> l : listeners) {
            try { l.accept(line); } catch (RuntimeException ignored) { }
        }
    }
}
