package handoff.test;

import handoff.app.Ui;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A Ui for tests: records everything, answers dialogs from a script (title substring → option label). */
public final class ScriptedUi implements Ui {
    public final List<String> events = Collections.synchronizedList(new ArrayList<>());
    public final List<String> asked = Collections.synchronizedList(new ArrayList<>());
    /** Dialog title → its message (last one shown with that title). */
    public final Map<String, String> messages = Collections.synchronizedMap(new LinkedHashMap<>());
    public volatile int serverModsChanged;
    private final Map<String, String> answers = new LinkedHashMap<>();
    private final CountDownLatch done = new CountDownLatch(1);
    public volatile Tone tone;
    public volatile String headline;
    public volatile String detail;
    public volatile boolean hostingShown;

    /** When a dialog title contains {@code titlePart}, pick the option labelled {@code option}. */
    public ScriptedUi answer(String titlePart, String option) {
        answers.put(titlePart, option);
        return this;
    }

    @Override public void status(String h, String d) { events.add("status: " + h + " | " + d); }

    @Override public void log(String line) { }

    @Override public int choose(String title, String message, List<String> options, int defaultIndex) {
        asked.add(title);
        messages.put(title, message);
        events.add("choose: " + title + " " + options);
        for (var e : answers.entrySet()) {
            if (title.contains(e.getKey())) {
                int i = options.indexOf(e.getValue());
                if (i < 0) throw new AssertionError("dialog '" + title + "' has no option '" + e.getValue() + "': " + options);
                return i;
            }
        }
        return defaultIndex;
    }

    @Override public void banner(String text) { if (text != null) events.add("banner: " + text); }

    @Override public void hosting(HostingView view) { if (view != null) hostingShown = true; }

    @Override public void uploadPending(boolean pending) { if (pending) events.add("upload pending"); }

    @Override public void finished(Tone t, String h, String d) {
        tone = t;
        headline = h;
        detail = d;
        events.add("finished: " + t + " " + h);
        done.countDown();
    }

    @Override public boolean confirmEula() { return true; }

    @Override public void serverModsChanged() { serverModsChanged++; }

    /** The message of the dialog whose title contains {@code titlePart}. */
    public String message(String titlePart) {
        synchronized (messages) {
            for (var e : messages.entrySet()) if (e.getKey().contains(titlePart)) return e.getValue();
        }
        throw new AssertionError("no dialog titled '" + titlePart + "'; asked: " + asked);
    }

    public void await(Duration timeout) throws InterruptedException {
        if (!done.await(timeout.toMillis(), TimeUnit.MILLISECONDS))
            throw new AssertionError("controller did not finish in " + timeout + "; events:\n" + String.join("\n", events));
    }

    public String dump() { return String.join("\n", events); }
}
