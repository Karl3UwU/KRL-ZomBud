package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.io.IOException;
import java.nio.file.Path;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

import io.github.karl3uwu.zombud.core.LoaderConfig;

/**
 * The Settings page body. Settings that the loader (agent) reads live in its {@code ~/.krl_zombud/config.json}
 * ({@link LoaderConfig}); a change is written at once and applies from the next game start.
 */
final class SettingsPage extends Widgets.ScrollablePanel {
    static final String BLOCK_INVALID_LABEL = "Hard-block mods with an invalid signature";
    static final String BLOCK_INVALID_HELP = "For people who worry about accepting one by mistake: a Java mod whose "
        + "signature does not match is always blocked, with no \"Load anyway as unsigned\" choice in the game.";

    private final Path configFile;
    private final JCheckBox blockInvalid = new JCheckBox(BLOCK_INVALID_LABEL);
    private final JLabel status = new JLabel(" ");

    SettingsPage(Path configFile) {
        super(null);
        this.configFile = configFile;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setOpaque(false);

        add(Widgets.section("Java mod security", null));
        add(Box.createVerticalStrut(10));
        add(row(blockInvalid, BLOCK_INVALID_HELP));
        add(Box.createVerticalStrut(10));
        status.setFont(Theme.font(status, Font.PLAIN, 12f));
        status.setForeground(Theme.MUTED);
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        add(status);
        add(Box.createVerticalGlue());

        blockInvalid.setName("block-invalid-signatures");
        blockInvalid.setOpaque(false);
        blockInvalid.setForeground(Theme.BONE);
        blockInvalid.setFont(Theme.font(blockInvalid, Font.BOLD, 14f));
        reload();
        blockInvalid.addActionListener(e -> save(blockInvalid.isSelected()));
    }

    /** A setting: the control, and a line under it saying what it does. */
    private static JPanel row(JCheckBox control, String help) {
        JPanel p = Theme.fill(new JPanel(new BorderLayout(0, 4)), Theme.SURFACE);
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE),
            BorderFactory.createEmptyBorder(12, 14, 12, 14)));
        p.add(control, BorderLayout.NORTH);
        JLabel h = new JLabel("<html><div style='width:620px'>" + help.replace("&", "&amp;").replace("<", "&lt;") + "</div></html>");
        h.setForeground(Theme.MUTED);
        h.setFont(Theme.font(h, Font.PLAIN, 12.5f));
        h.setBorder(BorderFactory.createEmptyBorder(0, 26, 0, 0)); // under the label, past the box
        p.add(h, BorderLayout.CENTER);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return p;
    }

    /** Reads the file again; an unreadable file turns the control off (it is never overwritten). */
    void reload() {
        try {
            blockInvalid.setSelected(LoaderConfig.load(configFile).blockInvalidSignatures());
            blockInvalid.setEnabled(true);
            showStatus("Saved in " + configFile + ". Applies from the next game start.", false);
        } catch (IOException e) {
            blockInvalid.setEnabled(false);
            showStatus("Can't change settings: " + e.getMessage(), true);
        }
    }

    private void save(boolean value) {
        try {
            LoaderConfig c = LoaderConfig.load(configFile);
            c.setBlockInvalidSignatures(value);
            c.save();
            showStatus((value ? "Mods with an invalid signature are now always blocked."
                : "Mods with an invalid signature are now shown in the approval dialog, denied by default.")
                + " Saved in " + configFile + ".", false);
        } catch (IOException e) {
            blockInvalid.setSelected(!value);
            showStatus("Could not save: " + e.getMessage(), true);
        }
    }

    private void showStatus(String text, boolean problem) {
        status.setText(text);
        status.setForeground(problem ? Theme.BLOOD : Theme.MUTED);
    }

    JCheckBox blockInvalidCheckBox() {
        return blockInvalid;
    }

    String statusText() {
        return status.getText();
    }
}
