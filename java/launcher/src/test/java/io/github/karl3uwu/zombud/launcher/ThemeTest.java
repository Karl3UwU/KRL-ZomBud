package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import javax.swing.UIDefaults;
import javax.swing.UIManager;

import org.junit.jupiter.api.Test;

import com.formdev.flatlaf.FlatDarkLaf;

class ThemeTest {
    @Test
    void everyOverriddenKeyExistsInFlatLaf() throws Exception {
        // a misspelt key does nothing at all, so check each one against FlatLaf's own defaults
        UIManager.setLookAndFeel(new FlatDarkLaf());
        UIDefaults defaults = UIManager.getLookAndFeelDefaults();
        List<String> unknown = new ArrayList<>();
        for (String key : Theme.overrides().keySet()) {
            if (defaults.get(key) == null && !Theme.NEW_KEYS.contains(key)) unknown.add(key);
        }
        assertEquals(List.of(), unknown, "keys FlatLaf doesn't know (typo, or add them to Theme.NEW_KEYS)");
    }

    @Test
    void installUsesThePalette() {
        assertTrue(Theme.install());
        assertEquals(Theme.INK, UIManager.getColor("Panel.background"));
        assertEquals(Theme.BONE, UIManager.getColor("Label.foreground"));
        assertEquals(Theme.MOSS, UIManager.getColor("Button.default.background"));
    }

    @Test
    void paletteHasFiveColorsAndTextIsReadable() {
        assertEquals(5, Theme.PALETTE.size());
        // WCAG AA: 4.5 for body text, 3 for large text and UI marks
        assertTrue(contrast(Theme.BONE, Theme.INK) >= 7, "text on background");
        assertTrue(contrast(Theme.BONE, Theme.SURFACE) >= 7, "text on panels");
        assertTrue(contrast(Theme.MUTED, Theme.SURFACE) >= 4.5, "secondary text on panels");
        assertTrue(contrast(Theme.INK, Theme.MOSS) >= 4.5, "primary button text");
        assertTrue(contrast(Theme.HAZARD, Theme.SURFACE) >= 4.5, "warnings, headers");
        assertTrue(contrast(Theme.BLOOD, Theme.SURFACE) >= 4.5, "errors");
        assertTrue(contrast(Theme.BONE, Theme.SELECTION) >= 4.5, "selected rows");
        assertTrue(contrast(Theme.FAINT, Theme.SURFACE) >= 3, "disabled text, placeholders");
    }

    @Test
    void logoRendersAtEveryIconSize() {
        for (var img : Theme.icons()) {
            BufferedImage b = (BufferedImage) img;
            int s = b.getWidth();
            // the K's stem sits left of the middle, in Moss
            assertEquals(Theme.MOSS.getRGB(), b.getRGB(Math.round(s * 0.31f), Math.round(s * 0.40f)), "size " + s);
            // corners stay (mostly: antialiasing) transparent: a rounded square
            assertTrue((b.getRGB(0, 0) >>> 24) < 128, "size " + s);
        }
    }

    static double contrast(Color a, Color b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    static double luminance(Color c) {
        double[] v = {c.getRed() / 255.0, c.getGreen() / 255.0, c.getBlue() / 255.0};
        for (int i = 0; i < 3; i++) v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }
}
