package handoff.app;

import java.util.List;

/**
 * What the Play controller needs from a user interface. Called from the controller's worker thread;
 * implementations must be thread-safe. {@link #choose} and {@link #confirmEula} block until answered.
 */
public interface Ui {
    enum Tone { NEUTRAL, GOOD, WARN, BAD }

    /** Live information while hosting. */
    record HostingView(List<String> players, String joinAddress, String countdown) {}

    /** Main status line + explanation. */
    void status(String headline, String detail);

    /** A line for the (collapsible) details pane. */
    void log(String line);

    /** Ask the player to pick one option. Returns the index, or -1 if the dialog was closed. */
    int choose(String title, String message, List<String> options, int defaultIndex);

    /** Show (text) or hide (null) a warning banner. */
    void banner(String text);

    /** Show the hosting panel (or hide it with null). */
    void hosting(HostingView view);

    /** Show / hide the "Leave anyway" button while an upload is failing. */
    void uploadPending(boolean pending);

    /** Final state; after this the window only offers "Close". */
    void finished(Tone tone, String headline, String detail);

    /** Ask the player to accept the Minecraft EULA (once per computer). */
    boolean confirmEula();

    /** The Server mods or Server settings folder was synced; a window may refresh what it shows about them. */
    default void serverModsChanged() { }

    /** The world's size on GitHub was measured again (state/world-size.properties); a window may show it. */
    default void worldSizeChanged() { }

    /** A line of the server's own output (for the server console). */
    default void serverLine(String line) { log("[server] " + line); }
}
