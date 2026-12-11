package handoff.server;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Patterns for the dedicated server's console output (exact 26.3 lines to be confirmed in M5). */
public final class ServerLog {
    private ServerLog() {}

    /** "Done (12.345s)! For help, type "help"" — either decimal separator. */
    public static final Pattern DONE = Pattern.compile("Done \\(\\d+[.,]\\d+s\\)!");

    /** Printed once all worlds are flushed during shutdown. */
    public static final Pattern SAVED = Pattern.compile("All (dimensions|chunks) are saved");

    public static final Pattern BIND_FAILED = Pattern.compile("FAILED TO BIND TO PORT|\\*\\*\\*\\* FAILED TO BIND");

    /** RCON "list": "There are 1 of a max of 8 players online: Steve". */
    private static final Pattern LIST = Pattern.compile("There are (\\d+) of a max of (\\d+) players online:?(.*)", Pattern.DOTALL);

    public record Players(int online, int max, List<String> names) {}

    public static Players parseList(String rconReply) {
        if (rconReply == null) return null;
        Matcher m = LIST.matcher(rconReply.strip());
        if (!m.find()) return null;
        List<String> names = new ArrayList<>();
        for (String n : m.group(3).split(",")) {
            String t = n.strip();
            if (!t.isEmpty()) names.add(t);
        }
        return new Players(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), names);
    }
}
