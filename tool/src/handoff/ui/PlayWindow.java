package handoff.ui;

import handoff.app.PlayController;
import handoff.app.Ui;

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
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** The small Play window (Swing). All Ui methods are safe to call from any thread. */
public final class PlayWindow implements Ui {
    private static final Color GOOD = new Color(0x1E7B34);
    private static final Color WARN = new Color(0xB25E00);
    private static final Color BAD = new Color(0xB3261E);

    private final JFrame frame = new JFrame("Play — shared Minecraft world");
    private final JLabel headline = new JLabel("Getting ready…");
    private final JLabel detail = new JLabel(" ");
    private final JLabel banner = new JLabel();
    private final JLabel players = new JLabel();
    private final JLabel address = new JLabel();
    private final JLabel countdown = new JLabel();
    private final JPanel hostingPanel = new JPanel();
    private final JButton stopBtn = new JButton("Stop & save now");
    private final JButton keepBtn = new JButton("Keep running");
    private final JButton openBtn = new JButton("Open Minecraft");
    private final JButton leaveBtn = new JButton("Leave anyway");
    private final JButton closeBtn = new JButton("Close");
    private final JButton detailsBtn = new JButton("Details ▸");
    private final JTextArea logArea = new JTextArea();
    private final JScrollPane logScroll = new JScrollPane(logArea);
    private final AtomicBoolean finished = new AtomicBoolean();
    private PlayController controller;

    public PlayWindow() {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
        onEdt(this::build);
    }

    public void bind(PlayController c) { this.controller = c; }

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
        top.add(banner);
        top.add(Box.createVerticalStrut(8));
        top.add(headline);
        top.add(Box.createVerticalStrut(6));
        top.add(detail);
        for (JLabel l : List.of(banner, headline, detail)) l.setAlignmentX(0f);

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
        buttons.add(openBtn);
        buttons.add(keepBtn);
        buttons.add(leaveBtn);
        buttons.add(stopBtn);
        buttons.add(closeBtn);
        for (JButton b : List.of(openBtn, keepBtn, leaveBtn, stopBtn, closeBtn)) b.setVisible(false);

        detailsBtn.addActionListener(e -> {
            boolean show = !logScroll.isVisible();
            logScroll.setVisible(show);
            detailsBtn.setText(show ? "Details ▾" : "Details ▸");
            frame.pack();
        });
        stopBtn.addActionListener(e -> {
            if (controller != null) controller.requestStop();
            stopBtn.setEnabled(false);
            stopBtn.setText("Stopping…");
        });
        keepBtn.addActionListener(e -> { if (controller != null) controller.keepRunning(); });
        openBtn.addActionListener(e -> { if (controller != null) controller.openMinecraft(); });
        leaveBtn.addActionListener(e -> { if (controller != null) controller.leaveAnyway(); });
        closeBtn.addActionListener(e -> System.exit(0));

        root.add(top, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        frame.setContentPane(root);
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { onClose(); }
        });
        frame.setMinimumSize(new Dimension(560, 260));
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private void onClose() {
        if (finished.get() || controller == null) { System.exit(0); return; }
        switch (controller.stage()) {
            case STARTING, DECIDING, WAITING, DONE -> { controller.cancel(); System.exit(0); }
            case ACQUIRING, PREPARING, HOSTING -> {
                int c = JOptionPane.showOptionDialog(frame,
                        wrap("Stop the server and save the world now? The window closes by itself when it's safe."),
                        "Stop and save?", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[]{"Stop & save", "Keep playing"}, "Stop & save");
                if (c == 0) {
                    controller.requestStop();
                    closeWhenFinished.set(true);
                }
            }
            case STOPPING, PUBLISHING -> JOptionPane.showMessageDialog(frame,
                    wrap("The world is being saved and uploaded. Please wait until it says it's safe to leave."),
                    "Saving…", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private final AtomicBoolean closeWhenFinished = new AtomicBoolean();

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
            closeBtn.setVisible(true);
            frame.pack();
            frame.toFront();
            if (closeWhenFinished.get() && tone == Tone.GOOD) {
                javax.swing.Timer t = new javax.swing.Timer(4000, e -> System.exit(0));
                t.setRepeats(false);
                t.start();
            }
        });
    }

    @Override public boolean confirmEula() {
        int c = choose("Minecraft EULA",
                "To run a Minecraft server you must agree to the Minecraft End User License Agreement "
                        + "(https://aka.ms/MinecraftEULA). This is asked once per computer.",
                List.of("I agree", "Cancel"), 0);
        return c == 0;
    }

    // ------------------------------------------------------------------ helpers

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
