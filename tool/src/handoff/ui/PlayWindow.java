package handoff.ui;

import handoff.app.PlayController;
import handoff.app.Ui;
import handoff.core.Config;
import handoff.mods.ServerMods;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * The small Play window (Swing). It opens on a start screen (Play, Server mods); Play runs a fresh
 * {@link PlayController}. All Ui methods are safe to call from any thread.
 */
public final class PlayWindow implements Ui {
    private static final Color GOOD = new Color(0x1E7B34);
    private static final Color WARN = new Color(0xB25E00);
    private static final Color BAD = new Color(0xB3261E);
    private static final Color MUTED = new Color(0x5F6368);

    private final JFrame frame = new JFrame("Play — shared Minecraft world");
    private final JLabel headline = new JLabel("Ready to play");
    private final JLabel detail = new JLabel(" ");
    private final JLabel modsInfo = new JLabel(" ");
    private final JLabel banner = new JLabel();
    private final JLabel players = new JLabel();
    private final JLabel address = new JLabel();
    private final JLabel countdown = new JLabel();
    private final JPanel hostingPanel = new JPanel();
    private final JButton playBtn = new JButton("Play");
    private final JButton modsBtn = new JButton("Server mods");
    private final JButton stopBtn = new JButton("Stop & save now");
    private final JButton keepBtn = new JButton("Keep running");
    private final JButton openBtn = new JButton("Open Minecraft");
    private final JButton leaveBtn = new JButton("Leave anyway");
    private final JButton closeBtn = new JButton("Close");
    private final JButton detailsBtn = new JButton("Details ▸");
    private final JTextArea logArea = new JTextArea();
    private final JScrollPane logScroll = new JScrollPane(logArea);
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicBoolean closeWhenFinished = new AtomicBoolean();

    private final Config cfg;
    private final ServerMods mods;
    /** Folder work (hashing, copying) runs here, never on the Swing thread. */
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "server-mods");
        t.setDaemon(true);
        return t;
    });
    private volatile String modsNote = "";
    private Supplier<PlayController> factory;
    private volatile PlayController controller;
    private volatile Thread runner;

    public PlayWindow(Config cfg) {
        this.cfg = cfg;
        this.mods = new ServerMods(cfg.serverModsDir(), cfg.serverModsSnapshot());
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
        onEdt(this::build);
        updateModsInfo();
    }

    /** How Play creates a controller for each press. */
    public void bind(Supplier<PlayController> factory) { this.factory = factory; }

    /** The controller of the current (or last) run, or null before the first Play. */
    public PlayController controller() { return controller; }

    private void build() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        banner.setOpaque(true);
        banner.setBackground(new Color(0xFFF4CE));
        banner.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        banner.setVisible(false);
        headline.setFont(headline.getFont().deriveFont(Font.BOLD, 20f));
        modsInfo.setForeground(MUTED);
        top.add(banner);
        top.add(Box.createVerticalStrut(8));
        top.add(headline);
        top.add(Box.createVerticalStrut(6));
        top.add(detail);
        top.add(Box.createVerticalStrut(8));
        top.add(modsInfo);
        for (JLabel l : List.of(banner, headline, detail, modsInfo)) l.setAlignmentX(0f);

        hostingPanel.setLayout(new BoxLayout(hostingPanel, BoxLayout.Y_AXIS));
        hostingPanel.setBorder(BorderFactory.createTitledBorder("Server"));
        hostingPanel.add(players);
        hostingPanel.add(address);
        hostingPanel.add(countdown);
        hostingPanel.setVisible(false);

        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.add(hostingPanel, BorderLayout.NORTH);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        logScroll.setPreferredSize(new Dimension(560, 180));
        logScroll.setVisible(false);
        center.add(logScroll, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(detailsBtn);
        buttons.add(modsBtn);
        buttons.add(openBtn);
        buttons.add(keepBtn);
        buttons.add(leaveBtn);
        buttons.add(stopBtn);
        buttons.add(playBtn);
        buttons.add(closeBtn);
        for (JButton b : List.of(openBtn, keepBtn, leaveBtn, stopBtn, closeBtn)) b.setVisible(false);
        modsBtn.setToolTipText("Open the folder with the server's mods. You can also drop .jar files onto this window.");

        detailsBtn.addActionListener(e -> {
            boolean show = !logScroll.isVisible();
            logScroll.setVisible(show);
            detailsBtn.setText(show ? "Details ▾" : "Details ▸");
            frame.pack();
        });
        playBtn.addActionListener(e -> startPlay());
        modsBtn.addActionListener(e -> openModsFolder());
        stopBtn.addActionListener(e -> {
            PlayController c = controller;
            if (c != null) c.requestStop();
            stopBtn.setEnabled(false);
            stopBtn.setText("Stopping…");
        });
        keepBtn.addActionListener(e -> { PlayController c = controller; if (c != null) c.keepRunning(); });
        openBtn.addActionListener(e -> { PlayController c = controller; if (c != null) c.openMinecraft(); });
        leaveBtn.addActionListener(e -> { PlayController c = controller; if (c != null) c.leaveAnyway(); });
        closeBtn.addActionListener(e -> System.exit(0));

        TransferHandler drop = new JarDrop();
        frame.setTransferHandler(drop);
        logArea.setTransferHandler(drop);

        root.add(top, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        frame.setContentPane(root);
        frame.getRootPane().setDefaultButton(playBtn);
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { onClose(); }
            @Override public void windowActivated(WindowEvent e) { updateModsInfo(); }   // e.g. back from the folder
        });
        showStartScreen();
        frame.setMinimumSize(new Dimension(560, 260));
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        playBtn.requestFocusInWindow();
    }

    private void showStartScreen() {
        headline.setText("Ready to play");
        String text = "Press Play to start. You host the world, or join your friend if they're already playing."
                + "\n\nTo add, update or remove server mods first, open Server mods (or drop .jar files onto this window).";
        if (Files.exists(cfg.journalFile()))
            text += "\n\nYour last session isn't finished yet (not uploaded, or interrupted). Press Play to finish it.";
        detail.setText(wrap(text));
    }

    // ------------------------------------------------------------------ start / close

    private void startPlay() {
        if (factory == null) return;
        Thread old = runner;
        if (old != null && old.isAlive()) {   // the last run is still tidying up
            detail.setText(wrap("Still finishing the last run… press Play again in a moment."));
            return;
        }
        PlayController c = factory.get();
        controller = c;
        finished.set(false);
        closeWhenFinished.set(false);
        modsNote = "";
        playBtn.setVisible(false);
        closeBtn.setVisible(false);
        stopBtn.setEnabled(true);
        stopBtn.setText("Stop & save now");
        banner.setVisible(false);
        headline.setForeground(UIManager.getColor("Label.foreground"));
        frame.getRootPane().setDefaultButton(null);
        frame.pack();
        Thread t = new Thread(c, "play-controller");
        runner = t;
        t.start();
    }

    private void onClose() {
        PlayController c = controller;
        if (finished.get() || c == null) { System.exit(0); return; }
        switch (c.stage()) {
            case STARTING, DECIDING, WAITING, DONE -> { c.cancel(); System.exit(0); }
            case ACQUIRING, PREPARING, HOSTING -> {
                int r = JOptionPane.showOptionDialog(frame,
                        wrap("Stop the server and save the world now? The window closes by itself when it's safe."),
                        "Stop and save?", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[]{"Stop & save", "Keep playing"}, "Stop & save");
                if (r == 0) {
                    c.requestStop();
                    closeWhenFinished.set(true);
                }
            }
            case STOPPING, PUBLISHING -> JOptionPane.showMessageDialog(frame,
                    wrap("The world is being saved and uploaded. Please wait until it says it's safe to leave."),
                    "Saving…", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    // ------------------------------------------------------------------ server mods folder

    private void openModsFolder() {
        background.execute(() -> {
            Path folder = mods.folder();
            try {
                mods.ensureFolder(canSeed() ? cfg.packModsDir() : null);
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                    Desktop.getDesktop().open(folder.toFile());
                else
                    info("Server mods", "Your Server mods folder is:\n" + folder);
            } catch (Exception e) {
                info("Server mods", "Couldn't open the Server mods folder (" + e.getMessage() + "). It is:\n" + folder);
            }
            refreshModsInfoNow();
        });
    }

    /** Fill a missing folder from this computer's copy of the world, but only while no session is running or unfinished. */
    private boolean canSeed() {
        Thread t = runner;
        return (t == null || !t.isAlive()) && !Files.exists(cfg.journalFile()) && Files.isDirectory(cfg.packModsDir());
    }

    private void importDropped(List<Path> files) {
        try {
            mods.ensureFolder(canSeed() ? cfg.packModsDir() : null);
            List<String> copied = mods.importJars(files);
            int skipped = files.size() - copied.size();
            modsNote = copied.isEmpty()
                    ? "Only .jar mod files can be added (nothing was copied)."
                    : "Added to Server mods: " + String.join(", ", copied) + ". They're checked and added the next time you host."
                    + (skipped > 0 ? " (" + skipped + " other file" + (skipped == 1 ? " was" : "s were") + " skipped.)" : "");
        } catch (Exception e) {
            modsNote = "Couldn't copy into the Server mods folder: " + e.getMessage();
        }
        refreshModsInfoNow();
    }

    private void updateModsInfo() { background.execute(this::refreshModsInfoNow); }

    private void refreshModsInfoNow() {
        String text;
        try {
            List<ServerMods.Change> pending = mods.pending();
            int n = mods.jarCount();
            if (!Files.isDirectory(mods.folder())) text = "Server mods: press Server mods to see them.";
            else if (pending == null) text = "Server mods: " + n + " in your folder.";
            else text = "Server mods: " + n + (pending.isEmpty() ? "."
                    : ". " + pending.size() + (pending.size() == 1 ? " change is" : " changes are")
                    + " waiting to be added the next time you host.");
        } catch (Exception e) {
            text = "Server mods: couldn't read the folder (" + e.getMessage() + ").";
        }
        String note = modsNote;
        String full = note.isBlank() ? text : text + "\n" + note;
        onEdt(() -> { modsInfo.setText(wrap(full)); frame.pack(); });
    }

    /** Accepts .jar files dropped anywhere on the window and copies them into the Server mods folder. */
    private final class JarDrop extends TransferHandler {
        @Override public boolean canImport(TransferSupport s) {
            if (!s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false;
            if (s.isDrop()) {
                if ((s.getSourceDropActions() & COPY) == 0) return false;
                s.setDropAction(COPY);   // never MOVE: the original file stays where it was
            }
            return true;
        }

        @Override public boolean importData(TransferSupport s) {
            if (!canImport(s)) return false;
            try {
                @SuppressWarnings("unchecked")
                List<File> files = (List<File>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                List<Path> paths = files.stream().map(File::toPath).toList();
                background.execute(() -> importDropped(paths));
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    // ------------------------------------------------------------------ Ui

    @Override public void status(String h, String d) {
        onEdt(() -> {
            headline.setForeground(UIManager.getColor("Label.foreground"));
            headline.setText(h);
            detail.setText(wrap(d));
            frame.pack();
        });
    }

    @Override public void log(String line) {
        onEdt(() -> {
            logArea.append(line + "\n");
            if (logArea.getLineCount() > 3000) {
                try { logArea.replaceRange("", 0, logArea.getLineEndOffset(500)); } catch (Exception ignored) { }
            }
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    @Override public int choose(String title, String message, List<String> options, int defaultIndex) {
        AtomicInteger result = new AtomicInteger(-1);
        Runnable r = () -> {
            frame.toFront();
            Object[] opts = options.toArray();
            result.set(JOptionPane.showOptionDialog(frame, wrap(message), title, JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, opts, opts[Math.max(0, Math.min(defaultIndex, opts.length - 1))]));
        };
        try {
            if (SwingUtilities.isEventDispatchThread()) r.run();
            else SwingUtilities.invokeAndWait(r);
        } catch (Exception e) {
            return -1;
        }
        return result.get();
    }

    @Override public void banner(String text) {
        onEdt(() -> {
            banner.setVisible(text != null && !text.isBlank());
            banner.setText(text == null ? "" : wrap(text));
            frame.pack();
        });
    }

    @Override public void hosting(HostingView v) {
        onEdt(() -> {
            boolean on = v != null;
            hostingPanel.setVisible(on);
            stopBtn.setVisible(on);
            openBtn.setVisible(on);
            if (on) {
                players.setText("Playing now: " + (v.players().isEmpty() ? "nobody" : String.join(", ", v.players())));
                address.setText(v.joinAddress().isBlank()
                        ? "Your friend can't join (Tailscale is off)."
                        : "Your friend joins at:  " + v.joinAddress());
                countdown.setText(v.countdown());
                keepBtn.setVisible(!v.countdown().isBlank());
            } else {
                keepBtn.setVisible(false);
            }
            frame.pack();
        });
    }

    @Override public void uploadPending(boolean pending) {
        onEdt(() -> { leaveBtn.setVisible(pending); frame.pack(); });
    }

    @Override public void finished(Tone tone, String h, String d) {
        finished.set(true);
        onEdt(() -> {
            headline.setText(h);
            headline.setForeground(switch (tone) {
                case GOOD -> GOOD;
                case WARN -> WARN;
                case BAD -> BAD;
                case NEUTRAL -> UIManager.getColor("Label.foreground");
            });
            detail.setText(wrap(d));
            hostingPanel.setVisible(false);
            for (JButton b : List.of(openBtn, keepBtn, leaveBtn, stopBtn)) b.setVisible(false);
            playBtn.setText("Play again");
            playBtn.setVisible(true);
            closeBtn.setVisible(true);
            frame.pack();
            frame.toFront();
            if (closeWhenFinished.get() && tone == Tone.GOOD) {
                javax.swing.Timer t = new javax.swing.Timer(4000, e -> System.exit(0));
                t.setRepeats(false);
                t.start();
            }
        });
        updateModsInfo();
    }

    @Override public boolean confirmEula() {
        int c = choose("Minecraft EULA",
                "To run a Minecraft server you must agree to the Minecraft End User License Agreement "
                        + "(https://aka.ms/MinecraftEULA). This is asked once per computer.",
                List.of("I agree", "Cancel"), 0);
        return c == 0;
    }

    @Override public void serverModsChanged() { updateModsInfo(); }

    // ------------------------------------------------------------------ helpers

    private void info(String title, String message) {
        onEdt(() -> JOptionPane.showMessageDialog(frame, wrap(message), title, JOptionPane.INFORMATION_MESSAGE));
    }

    private static String wrap(String s) {
        if (s == null || s.isEmpty()) return " ";
        String esc = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
        return "<html><div style='width:420px'>" + esc + "</div></html>";
    }

    private static void onEdt(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) r.run();
        else SwingUtilities.invokeLater(r);
    }
}
