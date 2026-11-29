package io.github.karl3uwu.zombud.launcher;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.TextAttribute;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.InsetsUIResource;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;

/**
 * The launcher's look. Five colors, the "Quarantine" palette: {@link #INK}, {@link #BONE}, {@link #MOSS},
 * {@link #HAZARD} and {@link #BLOOD}. Every other color on screen is a blend of two of them ({@link #mix}), so nothing
 * falls outside the palette. FlatLaf (dark) draws the components and {@link #install} points its colors at the
 * palette; if FlatLaf can't be set up the launcher keeps the system look (fail open, like everything else here).
 */
final class Theme {
    private Theme() {}

    // ---- the palette -----------------------------------------------------------------------------------------------

    /** Black: backgrounds. Panels, borders and hover states are lighter shades of it. */
    static final Color INK = new Color(0x0C0F0C);
    /** Warm off-white, the complement of Ink: text. */
    static final Color BONE = new Color(0xECE6D6);
    /** Green: primary actions, selection, focus, "ready", the logo. */
    static final Color MOSS = new Color(0x7DC352);
    /** Yellow: warnings, section headers, the hazard stripe. */
    static final Color HAZARD = new Color(0xF2C230);
    /** Red, the complement of Moss: errors, crashes, destructive actions. */
    static final Color BLOOD = new Color(0xEE5A5F);

    static final List<Color> PALETTE = List.of(INK, BONE, MOSS, HAZARD, BLOOD);

    // ---- blends of the palette -------------------------------------------------------------------------------------

    /** Panels and cards. */
    static final Color SURFACE = mix(INK, BONE, 0.05);
    /** Inputs, secondary buttons, hover. */
    static final Color RAISED = mix(INK, BONE, 0.09);
    /** Pressed secondary buttons. */
    static final Color PRESSED = mix(INK, BONE, 0.14);
    /** Borders and separators. */
    static final Color LINE = mix(INK, BONE, 0.17);
    /** Secondary text. */
    static final Color MUTED = mix(BONE, INK, 0.38);
    /** Disabled text, placeholders, the dot of a save without mods. */
    static final Color FAINT = mix(BONE, INK, 0.56);
    /** Selected rows and text. */
    static final Color SELECTION = mix(INK, MOSS, 0.26);
    static final Color MOSS_HOVER = mix(MOSS, BONE, 0.18);
    static final Color MOSS_PRESSED = mix(MOSS, INK, 0.22);

    /** A dark wash of a palette color, for chip and banner backgrounds. */
    static Color tint(Color c) {
        return mix(INK, c, 0.16);
    }

    /** {@code a} moved toward {@code b} by {@code t} (0 = a, 1 = b). */
    static Color mix(Color a, Color b, double t) {
        return new Color(
            (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
            (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
            (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    static String hex(Color c) {
        return String.format("#%06X", c.getRGB() & 0xFFFFFF);
    }

    // ---- installing the look ---------------------------------------------------------------------------------------

    /** Sets FlatLaf with the palette. Returns false (system look) when that fails. */
    static boolean install() {
        try {
            FlatLaf.setGlobalExtraDefaults(variables());
            if (!FlatDarkLaf.setup()) throw new IllegalStateException("FlatDarkLaf.setup() returned false");
            overrides().forEach(UIManager::put);
            return true;
        } catch (Throwable t) {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // default look and feel
            }
            return false;
        }
    }

    /** FlatLaf's base variables: everything FlatLaf derives on its own starts from the palette too. */
    static Map<String, String> variables() {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("@background", hex(INK));
        v.put("@foreground", hex(BONE));
        v.put("@accentColor", hex(MOSS));
        v.put("@selectionBackground", hex(SELECTION));
        v.put("@selectionForeground", hex(BONE));
        v.put("@disabledForeground", hex(FAINT));
        return v;
    }

    /** Component colors and shapes, set after FlatLaf so nothing is left to its own derivations. */
    static Map<String, Object> overrides() {
        Map<String, Object> o = new LinkedHashMap<>();
        // window, panels, text
        c(o, "RootPane.background", INK);
        c(o, "Panel.background", INK);
        c(o, "Label.foreground", BONE);
        c(o, "Label.disabledForeground", FAINT);
        c(o, "TitlePane.background", INK);
        c(o, "TitlePane.inactiveBackground", INK);
        c(o, "TitlePane.foreground", BONE);
        c(o, "TitlePane.inactiveForeground", MUTED);
        c(o, "Separator.foreground", LINE);
        c(o, "ToolTip.background", RAISED);
        c(o, "ToolTip.foreground", BONE);
        // shapes
        o.put("Component.arc", 10);
        o.put("Button.arc", 10);
        o.put("TextComponent.arc", 8);
        o.put("Component.focusWidth", 1);
        c(o, "Component.borderColor", LINE);
        c(o, "Component.disabledBorderColor", SURFACE);
        c(o, "Component.focusedBorderColor", MOSS);
        c(o, "Component.focusColor", mix(INK, MOSS, 0.55));
        // buttons: secondary by default, the default button (Enter) and primary() in Moss
        c(o, "Button.background", RAISED);
        c(o, "Button.foreground", BONE);
        c(o, "Button.borderColor", LINE);
        c(o, "Button.hoverBackground", PRESSED);
        c(o, "Button.pressedBackground", LINE);
        c(o, "Button.focusedBorderColor", MOSS);
        c(o, "Button.disabledText", FAINT);
        c(o, "Button.disabledBackground", SURFACE);
        c(o, "Button.default.background", MOSS);
        c(o, "Button.default.foreground", INK);
        c(o, "Button.default.borderColor", MOSS);
        c(o, "Button.default.hoverBackground", MOSS_HOVER);
        c(o, "Button.default.pressedBackground", MOSS_PRESSED);
        c(o, "Button.default.focusedBorderColor", BONE);
        o.put("Button.default.boldText", true);
        // text input
        c(o, "TextField.background", SURFACE);
        c(o, "TextField.foreground", BONE);
        c(o, "TextField.caretForeground", MOSS);
        c(o, "TextField.selectionBackground", SELECTION);
        c(o, "TextField.selectionForeground", BONE);
        c(o, "TextField.placeholderForeground", FAINT);
        c(o, "TextArea.background", SURFACE);
        c(o, "TextArea.foreground", BONE);
        c(o, "TextArea.selectionBackground", SELECTION);
        c(o, "EditorPane.background", SURFACE);
        c(o, "EditorPane.foreground", BONE);
        // lists, tables
        c(o, "List.background", SURFACE);
        c(o, "List.foreground", BONE);
        c(o, "List.selectionBackground", SELECTION);
        c(o, "List.selectionForeground", BONE);
        c(o, "List.selectionInactiveBackground", mix(INK, MOSS, 0.16));
        c(o, "List.selectionInactiveForeground", BONE);
        c(o, "Table.background", SURFACE);
        c(o, "Table.foreground", BONE);
        c(o, "Table.selectionBackground", SELECTION);
        c(o, "Table.selectionForeground", BONE);
        c(o, "Table.selectionInactiveBackground", mix(INK, MOSS, 0.16));
        c(o, "Table.selectionInactiveForeground", BONE);
        c(o, "Table.gridColor", LINE);
        c(o, "TableHeader.background", INK);
        c(o, "TableHeader.foreground", MUTED);
        c(o, "TableHeader.separatorColor", LINE);
        c(o, "TableHeader.bottomSeparatorColor", LINE);
        c(o, "Viewport.background", SURFACE);
        c(o, "ScrollPane.background", SURFACE);
        c(o, "ScrollBar.track", SURFACE);
        c(o, "ScrollBar.thumb", LINE);
        c(o, "ScrollBar.hoverThumbColor", mix(INK, BONE, 0.28));
        c(o, "ScrollBar.pressedThumbColor", MUTED);
        o.put("ScrollBar.thumbArc", 999);
        o.put("ScrollBar.thumbInsets", new InsetsUIResource(2, 2, 2, 2));
        o.put("ScrollBar.width", 10);
        c(o, "SplitPane.background", INK);
        c(o, "SplitPaneDivider.draggingColor", MOSS);
        // check boxes (the mod picker), combo boxes (mod sets)
        c(o, "CheckBox.icon.background", SURFACE);
        c(o, "CheckBox.icon.borderColor", LINE);
        c(o, "CheckBox.icon.hoverBorderColor", MUTED);
        c(o, "CheckBox.icon.focusedBorderColor", MOSS);
        c(o, "CheckBox.icon.selectedBackground", MOSS);
        c(o, "CheckBox.icon.selectedBorderColor", MOSS);
        c(o, "CheckBox.icon.checkmarkColor", INK);
        c(o, "ComboBox.background", RAISED);
        c(o, "ComboBox.foreground", BONE);
        c(o, "ComboBox.buttonBackground", RAISED);
        c(o, "ComboBox.buttonArrowColor", MUTED);
        c(o, "ComboBox.buttonHoverArrowColor", BONE);
        c(o, "ComboBox.selectionBackground", SELECTION);
        c(o, "ComboBox.selectionForeground", BONE);
        c(o, "ComboBox.popupBackground", SURFACE);
        c(o, "PopupMenu.background", SURFACE);
        // the game's prompts (JOptionPane): approvals, errors, the join address
        c(o, "OptionPane.background", INK);
        c(o, "OptionPane.messageForeground", BONE);
        c(o, "OptionPane.icon.errorColor", BLOOD);
        c(o, "OptionPane.icon.warningColor", HAZARD);
        c(o, "OptionPane.icon.informationColor", MOSS);
        c(o, "OptionPane.icon.questionColor", MOSS);
        c(o, "OptionPane.icon.foreground", INK);
        return o;
    }

    /**
     * Keys {@link #overrides} sets although FlatLaf has no default for them: optional keys its UI classes read when
     * present (the option pane icons fall back to FlatLaf's own reds/yellows/blues otherwise). Checked by ThemeTest.
     */
    static final List<String> NEW_KEYS = List.of("ComboBox.popupBackground", "OptionPane.messageForeground",
        "OptionPane.icon.errorColor", "OptionPane.icon.warningColor", "OptionPane.icon.informationColor",
        "OptionPane.icon.questionColor", "OptionPane.icon.foreground");

    private static void c(Map<String, Object> o, String key, Color color) {
        // a UIResource: FlatLaf treats plain Colors as "set by the app" and then skips hover/pressed colors
        o.put(key, new ColorUIResource(color));
    }

    // ---- button roles ----------------------------------------------------------------------------------------------

    /** The main action of a screen: Moss, bold. */
    static <B extends AbstractButton> B primary(B b) {
        b.putClientProperty(FlatClientProperties.STYLE, "background: " + hex(MOSS) + "; foreground: " + hex(INK)
            + "; hoverBackground: " + hex(MOSS_HOVER) + "; pressedBackground: " + hex(MOSS_PRESSED)
            + "; borderColor: " + hex(MOSS) + "; focusedBorderColor: " + hex(BONE) + "; font: bold; margin: 6,16,6,16");
        return b;
    }

    /** Everything else; also keeps a default button (Enter) from looking primary. */
    static <B extends AbstractButton> B secondary(B b) {
        b.putClientProperty(FlatClientProperties.STYLE, "background: " + hex(RAISED) + "; foreground: " + hex(BONE)
            + "; hoverBackground: " + hex(PRESSED) + "; pressedBackground: " + hex(LINE)
            + "; borderColor: " + hex(LINE) + "; focusedBorderColor: " + hex(MOSS) + "; font: plain; margin: 6,14,6,14");
        return b;
    }

    /** Destructive actions (removing a mod from a save): Blood text on the secondary look. */
    static <B extends AbstractButton> B danger(B b) {
        b.putClientProperty(FlatClientProperties.STYLE, "background: " + hex(RAISED) + "; foreground: " + hex(BLOOD)
            + "; hoverBackground: " + hex(tint(BLOOD)) + "; pressedBackground: " + hex(mix(INK, BLOOD, 0.26))
            + "; borderColor: " + hex(mix(INK, BLOOD, 0.45)) + "; focusedBorderColor: " + hex(BLOOD) + "; margin: 6,14,6,14");
        return b;
    }

    // ---- type --------------------------------------------------------------------------------------------------------

    static Font font(Component c, int style, float size) {
        Font base = c != null && c.getFont() != null ? c.getFont() : UIManager.getFont("Label.font");
        if (base == null) base = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
        return base.deriveFont(style, size);
    }

    /** Small caps-like section headers: upper case, bold, a little letter spacing. */
    static Font overline(Component c) {
        return font(c, Font.BOLD, 11f).deriveFont(Map.of(TextAttribute.TRACKING, 0.08f));
    }

    static void antialias(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    // ---- small painted pieces --------------------------------------------------------------------------------------

    /** A filled status dot. */
    static Icon dot(Color c) {
        return new Icon() {
            @Override
            public void paintIcon(Component comp, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                antialias(g2);
                g2.setColor(c);
                g2.fillOval(x + 1, y + 1, 10, 10);
                g2.dispose();
            }

            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
        };
    }

    /** A pill-shaped label: a palette color's text on its dark wash. */
    static final class Chip extends JLabel {
        private Color color;

        Chip(String text, Color color) {
            super(text);
            setColor(color);
            setFont(font(this, Font.BOLD, 11.5f));
            setBorder(javax.swing.BorderFactory.createEmptyBorder(3, 10, 3, 10));
            setOpaque(false);
        }

        void setColor(Color color) {
            this.color = color;
            setForeground(color);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            antialias(g2);
            g2.setColor(tint(color));
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
            g2.setColor(mix(INK, color, 0.40));
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, getHeight(), getHeight());
            g2.dispose();
            super.paintComponent(g);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }
    }

    /** Hazard tape: diagonal Hazard and Ink stripes, the launcher's signature under the header. */
    static final class HazardStripe extends JComponent {
        private final int height;

        HazardStripe(int height) {
            this.height = height;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(10, height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            antialias(g2);
            g2.setColor(INK);
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.setColor(HAZARD);
            int h = getHeight(), step = h * 3;
            for (int x = -h; x < getWidth() + h; x += step) {
                Path2D p = new Path2D.Float();
                p.moveTo(x, h);
                p.lineTo(x + h, 0);
                p.lineTo(x + h + step / 2f, 0);
                p.lineTo(x + step / 2f, h);
                p.closePath();
                g2.fill(p);
            }
            g2.dispose();
        }
    }

    // ---- the logo --------------------------------------------------------------------------------------------------

    /**
     * Placeholder mark until Karl3's own logo replaces it: a Moss "K" on Ink, hazard tape across the bottom, in a
     * rounded square with a thin Moss rim. Drawn from shapes (no font), so it looks the same at every size.
     */
    static void paintLogo(Graphics2D g, int s) {
        antialias(g);
        Shape square = new RoundRectangle2D.Float(0, 0, s, s, s * 0.26f, s * 0.26f);
        g.setColor(INK);
        g.fill(square);

        Shape oldClip = g.getClip();
        g.clip(square);
        // hazard tape band
        float bandTop = s * 0.76f;
        g.setColor(HAZARD);
        g.fill(new java.awt.geom.Rectangle2D.Float(0, bandTop, s, s - bandTop));
        g.setColor(INK);
        float stripe = s * 0.11f;
        for (float x = -s; x < s * 2; x += stripe * 2) {
            Path2D p = new Path2D.Float();
            p.moveTo(x, s);
            p.lineTo(x + (s - bandTop), bandTop);
            p.lineTo(x + (s - bandTop) + stripe, bandTop);
            p.lineTo(x + stripe, s);
            p.closePath();
            g.fill(p);
        }
        g.setClip(oldClip);

        // the K: a stem and two arms of the same weight, cut flat at the top and the bottom
        g.setColor(MOSS);
        float top = s * 0.13f, bottom = s * 0.66f, weight = s * 0.15f, stemX = s * 0.22f;
        g.fill(new java.awt.geom.Rectangle2D.Float(stemX, top, weight, bottom - top));
        Shape beforeK = g.getClip();
        g.clip(new java.awt.geom.Rectangle2D.Float(stemX, top, s, bottom - top));
        g.setStroke(new BasicStroke(weight, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        float hubX = stemX + weight * 0.5f, hubY = top + (bottom - top) * 0.62f;
        float upperX = s * 0.80f, upperY = top - weight;
        g.draw(new java.awt.geom.Line2D.Float(hubX, hubY, upperX, upperY));
        // the lower arm leaves the upper one a third of the way up
        float t = 0.30f, fromX = hubX + (upperX - hubX) * t, fromY = hubY + (upperY - hubY) * t;
        g.draw(new java.awt.geom.Line2D.Float(fromX, fromY, s * 0.84f, bottom + weight));
        g.setClip(beforeK);

        // rim
        float w = Math.max(1f, s / 32f);
        g.setStroke(new BasicStroke(w));
        g.setColor(mix(INK, MOSS, 0.65));
        g.draw(new RoundRectangle2D.Float(w / 2, w / 2, s - w, s - w, s * 0.26f, s * 0.26f));
    }

    static BufferedImage logo(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        paintLogo(g, size);
        g.dispose();
        return img;
    }

    /** Window icons in the sizes Windows asks for (title bar, taskbar, Alt+Tab). */
    static List<Image> icons() {
        return List.of(logo(16), logo(20), logo(24), logo(32), logo(40), logo(48), logo(64), logo(128), logo(256));
    }

    /** Background of a component (or a whole panel tree) set to a palette color, opaque. */
    static <C extends JComponent> C fill(C c, Color bg) {
        c.setOpaque(true);
        c.setBackground(bg);
        return c;
    }
}
