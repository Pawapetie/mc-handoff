package handoff.core;

import handoff.util.AtomicFile;
import handoff.util.Props;
import handoff.util.Times;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * How big the world is on GitHub, as last measured on this computer (DESIGN.md §5.2 step 8, D-033). The Play
 * controller writes it ({@code state/world-size.properties}) after it fetches and after a history trim; the start
 * screen only reads the file, so it never runs git while a session might.
 *
 * @param bytes      what a fresh download of {@code main} would weigh (git's {@code --disk-usage} of the objects
 *                   reachable from {@code origin/main}; a little high while loose objects are around)
 * @param savePoints save points in {@code main}'s history
 * @param checkedAt  when it was measured
 */
public record WorldSize(long bytes, int savePoints, Instant checkedAt) {

    private static final DateTimeFormatter DAY_HM =
            DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault());

    /** The last measurement, or null if there is none (or it can't be read). */
    public static WorldSize load(Path file) {
        try {
            Props p = Props.load(file);
            long bytes = p.getLong("bytes", -1);
            Instant at = Times.parse(p.get("checked_at", ""));
            if (bytes < 0 || at == null) return null;
            return new WorldSize(bytes, p.getInt("save_points", 0), at);
        } catch (IOException e) {
            return null;
        }
    }

    public void save(Path file) throws IOException {
        Props p = new Props()
                .put("bytes", bytes)
                .put("save_points", savePoints)
                .put("checked_at", Times.iso(checkedAt));
        AtomicFile.write(file, "# Size of the world on GitHub, as last measured by the Play tool\n" + p.serialize());
    }

    /** What the start screen shows: one line, and whether it's over the limit (shown as a warning). */
    public record Line(String text, boolean over) {}

    public static Line describe(WorldSize s, long warnBytes) {
        if (s == null) return new Line("World on GitHub: size not measured yet (it is after the next Play).", false);
        boolean over = s.bytes >= warnBytes;
        String points = s.savePoints + (s.savePoints == 1 ? " save point" : " save points");
        if (over)
            return new Line("⚠ The world on GitHub is about " + size(s.bytes) + ", over the " + size(warnBytes)
                    + " limit we aim for (" + points + "). Everything still works; time to look at it with Claude "
                    + "(see docs/STATUS.md).", true);
        return new Line("World on GitHub: about " + size(s.bytes) + " of " + size(warnBytes) + " · " + points
                + " · checked " + DAY_HM.format(s.checkedAt) + ".", false);
    }

    /** "192 MB", "1.1 GB" (binary units, as git reports them). */
    public static String size(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb < 1024) return Math.round(mb) + " MB";
        double gb = mb / 1024.0;
        String oneDecimal = String.format(java.util.Locale.ROOT, "%.1f", gb);
        if (gb >= 10 || oneDecimal.endsWith(".0")) return Math.round(gb) + " GB";
        return oneDecimal + " GB";
    }
}
