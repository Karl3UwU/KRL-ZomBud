package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * After a modded session that didn't end cleanly: what happened, the likely cause, and Disable and retry / Retry /
 * Start in Safe Mode / Copy report / Close. Safe Mode is preselected after two crashes before the main menu.
 */
public final class CrashDialog implements Launcher.CrashHandler {
    private final String userName;
    private final Path home;

    public CrashDialog(String userName, Path home) {
        this.userName = userName;
        this.home = home;
    }

    @Override
    public Launcher.Plan onCrash(CrashAnalyzer.Outcome o, SessionWriter.Info s, boolean suggestSafeMode) throws Exception {
        AtomicReference<Launcher.Plan> choice = new AtomicReference<>(Launcher.Plan.CANCEL);
        Runnable show = () -> show(o, s, suggestSafeMode, choice);
        if (SwingUtilities.isEventDispatchThread()) show.run();
        else SwingUtilities.invokeAndWait(show);
        return choice.get();
    }

    private void show(CrashAnalyzer.Outcome o, SessionWriter.Info s, boolean suggestSafe, AtomicReference<Launcher.Plan> choice) {
        JDialog d = new JDialog((java.awt.Frame) null, "KRL ZomBud: the game closed unexpectedly", true);
        d.setIconImages(Theme.icons());
        d.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        View v = view(o, s, suggestSafe, plan -> { choice.set(plan); d.dispose(); }, d::dispose);
        d.setContentPane(v.root());
        d.getRootPane().setDefaultButton(v.defaultButton());
        d.pack();
        d.setSize(Math.min(Math.max(d.getWidth(), 620), 900), d.getHeight());
        d.setLocationRelativeTo(null);
        d.setVisible(true);
    }

    /** The dialog's content and its preselected button; separate so the UI preview can paint it without a window. */
    record View(JComponent root, JButton defaultButton) {}

    /** {@code choose} receives the player's plan; {@code close} closes without one. */
    View view(CrashAnalyzer.Outcome o, SessionWriter.Info s, boolean suggestSafe, Consumer<Launcher.Plan> choose, Runnable close) {
        LaunchRequest req = s.request();
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

        body.add(label("THE GAME CLOSED UNEXPECTEDLY", Theme.BLOOD, Theme.overline(null)));
        body.add(Box.createVerticalStrut(4));
        String when = CrashAnalyzer.describeStage(o.stage());
        body.add(label(when.substring(0, 1).toUpperCase(Locale.ROOT) + when.substring(1), Theme.BONE, Theme.font(null, Font.BOLD, 19f)));
        StringBuilder facts = new StringBuilder();
        if (o.exitCode() >= 0) facts.append("Exit code ").append(o.exitCode()).append(".   ");
        if (o.hsErr() != null) facts.append("The Java runtime wrote a crash log (").append(o.hsErr().getFileName()).append(").");
        if (!facts.isEmpty()) {
            body.add(Box.createVerticalStrut(4));
            body.add(label(facts.toString().trim(), Theme.MUTED, null));
        }
        body.add(Box.createVerticalStrut(14));

        boolean canDisable = o.likelyModId() != null && req.ids().contains(o.likelyModId());
        if (o.likelyModId() != null) {
            body.add(callout(Theme.HAZARD, "<span style='color:" + Theme.hex(Theme.HAZARD) + "'><b>LIKELY CAUSE</b></span><br>"
                + "<b>" + HomeWindow.esc(o.likelyModId()) + "</b>&nbsp;&nbsp;<span style='color:" + Theme.hex(Theme.MUTED) + "'>"
                + HomeWindow.esc(o.likelyWhy()) + "</span>"));
        } else {
            body.add(label("No mod could be singled out.", Theme.MUTED, null));
        }
        for (String e : o.stageErrors()) {
            body.add(Box.createVerticalStrut(6));
            body.add(label("<html><div style='width:560px'>Loader: " + HomeWindow.esc(e) + "</div></html>", Theme.BLOOD, null));
        }
        if (suggestSafe) {
            body.add(Box.createVerticalStrut(10));
            body.add(callout(Theme.MOSS, "It crashed before the main menu twice in a row with these mods. "
                + "<b>Safe Mode</b> loads your Lua mods but no Java mods."));
        }
        if (!o.trace().isEmpty()) {
            body.add(Box.createVerticalStrut(12));
            JLabel trace = label("<html><div style='width:560px'>" + HomeWindow.esc(o.trace().get(0)) + "</div></html>", Theme.MUTED,
                new Font(Font.MONOSPACED, Font.PLAIN, 12));
            JPanel box = Theme.fill(new JPanel(new BorderLayout()), Theme.SURFACE);
            box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
            box.add(trace);
            body.add(box);
        }
        for (Component c : body.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);

        JButton disable = new JButton(canDisable ? "Disable " + o.likelyModId() + " and retry" : "Disable and retry");
        disable.setEnabled(canDisable);
        disable.addActionListener(e -> choose.accept(Launcher.Plan.modded(req.without(o.likelyModId()))));
        JButton retry = new JButton("Retry");
        retry.addActionListener(e -> choose.accept(Launcher.Plan.modded(req)));
        JButton safe = new JButton("Start in Safe Mode");
        safe.addActionListener(e -> choose.accept(Launcher.Plan.modded(req.withSafeMode(true))));
        JButton copy = Theme.secondary(new JButton("Copy report"));
        copy.setToolTipText("Copies an anonymized report (your user name and home folder are left out)");
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(CrashAnalyzer.report(o, s, userName, home)), null);
            copy.setText("Copied");
        });
        JButton closeButton = Theme.secondary(new JButton("Close"));
        closeButton.addActionListener(e -> close.run());
        JButton preselected = suggestSafe ? safe : canDisable ? disable : retry;
        for (JButton b : new JButton[] {disable, retry, safe}) {
            if (b == preselected) Theme.primary(b);
            else Theme.secondary(b);
        }

        JPanel buttons = new JPanel();
        buttons.setOpaque(false);
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.X_AXIS));
        buttons.add(copy);
        buttons.add(Box.createHorizontalGlue());
        buttons.add(closeButton);
        for (JButton b : new JButton[] {retry, safe, disable}) {
            buttons.add(Box.createHorizontalStrut(8));
            buttons.add(b);
        }

        JPanel content = new JPanel(new BorderLayout(0, 18));
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(18, 22, 16, 22));
        content.add(body, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        JPanel root = Theme.fill(new JPanel(new BorderLayout()), Theme.INK);
        JPanel bar = Theme.fill(new JPanel(), Theme.BLOOD);
        bar.setPreferredSize(new java.awt.Dimension(10, 4));
        root.add(bar, BorderLayout.NORTH);
        root.add(content, BorderLayout.CENTER);
        return new View(root, preselected);
    }

    private static JLabel label(String text, Color color, Font font) {
        JLabel l = new JLabel(text);
        l.setForeground(color);
        if (font != null) l.setFont(font);
        return l;
    }

    /** A note on the dark wash of a palette color, with a bar of that color on its left. */
    private static JComponent callout(Color color, String html) {
        JLabel text = new JLabel("<html><div style='width:540px'>" + html + "</div></html>");
        text.setForeground(Theme.BONE);
        JPanel p = Theme.fill(new JPanel(new BorderLayout()), Theme.tint(color));
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 4, 0, 0, color),
            BorderFactory.createEmptyBorder(9, 12, 9, 12)));
        p.add(text);
        p.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return p;
    }
}
