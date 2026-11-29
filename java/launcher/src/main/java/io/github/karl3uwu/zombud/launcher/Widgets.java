package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.Objects;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;

/**
 * The launcher's interactive pieces, all reacting to the mouse: hover rows for lists and tables, sidebar items, cards
 * (mod packs, saves, servers) and links. Colors come from {@link Theme}.
 */
final class Widgets {
    private Widgets() {}

    // ---- hover rows ------------------------------------------------------------------------------------------------

    private static final String HOVER_ROW = "krl.hoverRow";

    /** Tracks the row under the mouse of a JList or JTable; renderers ask {@link #hovered} and paint Raised. */
    static <C extends JComponent> C hoverRows(C c) {
        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                set(c, rowAt(c, e.getPoint()));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                set(c, -1);
            }
        };
        c.addMouseMotionListener(m);
        c.addMouseListener(m);
        return c;
    }

    static boolean hovered(JComponent c, int row) {
        return c.getClientProperty(HOVER_ROW) instanceof Integer i && i == row && row >= 0;
    }

    /** For the UI preview: show a row as hovered without a mouse. */
    static void setHoveredRow(JComponent c, int row) {
        set(c, row);
    }

    private static void set(JComponent c, int row) {
        if (!Objects.equals(c.getClientProperty(HOVER_ROW), row)) {
            c.putClientProperty(HOVER_ROW, row);
            c.repaint();
        }
    }

    private static int rowAt(JComponent c, Point p) {
        if (c instanceof JList<?> l) {
            int i = l.locationToIndex(p);
            Rectangle r = i >= 0 ? l.getCellBounds(i, i) : null;
            return r != null && r.contains(p) ? i : -1;
        }
        if (c instanceof JTable t) return t.rowAtPoint(p);
        return -1;
    }

    /** Background of a list or table row: Selection when selected, Raised under the mouse, else the list's own. */
    static Color rowBackground(JComponent list, int row, boolean selected) {
        if (selected) return Theme.SELECTION;
        if (hovered(list, row)) return Theme.RAISED;
        return Theme.SURFACE;
    }

    // ---- hover panels and cards ------------------------------------------------------------------------------------

    /** A panel that knows when the mouse is over it or any of its children, and repaints. */
    static class HoverPanel extends JPanel {
        private boolean hover;
        private boolean forced;

        HoverPanel(LayoutManager layout) {
            super(layout);
            setOpaque(false);
        }

        boolean isHover() {
            return hover || forced;
        }

        /** For the UI preview. */
        void forceHover(boolean on) {
            forced = on;
            repaint();
        }

        /** Listens on this panel and everything inside it (call after the children are added). */
        void watchMouse(Runnable onClick) {
            MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    update();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    update();
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (onClick != null && e.getButton() == MouseEvent.BUTTON1) onClick.run();
                }
            };
            listen(this, m, onClick != null);
        }

        private void listen(Component c, MouseAdapter m, boolean clickable) {
            if (c instanceof JButton) return; // buttons keep their own clicks (and hover look)
            c.addMouseListener(m);
            if (clickable) c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            if (c instanceof Container k) for (Component child : k.getComponents()) listen(child, m, clickable);
        }

        private void update() {
            Point p = getMousePosition(true);
            boolean now = p != null;
            if (now != hover) {
                hover = now;
                repaint();
            }
        }
    }

    /**
     * A CurseForge-style card: art on top, a title, a muted line, a status dot and word, and a round Moss play button.
     * Hovering lifts it (Raised background, Moss rim); clicking the card opens it, the button plays it.
     */
    static final class Card extends HoverPanel {
        static final int WIDTH = 216, ART_HEIGHT = 128;
        final JButton play;

        Card(Icon art, String title, String subtitle, Color status, String statusWord, String playTip,
             Runnable onOpen, Runnable onPlay) {
            super(new BorderLayout());
            setBorder(BorderFactory.createEmptyBorder(1, 1, 12, 1));
            JLabel artLabel = new JLabel(art);
            artLabel.setBorder(BorderFactory.createEmptyBorder());
            add(artLabel, BorderLayout.NORTH);

            JPanel text = new JPanel();
            text.setOpaque(false);
            text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
            text.setBorder(BorderFactory.createEmptyBorder(10, 14, 0, 14));
            JLabel t = plain(title);
            t.setFont(Theme.font(t, Font.BOLD, 14.5f));
            t.setForeground(Theme.BONE);
            JLabel s = plain(subtitle);
            s.setFont(Theme.font(s, Font.PLAIN, 12f));
            s.setForeground(Theme.MUTED);
            text.add(t);
            text.add(Box.createVerticalStrut(2));
            text.add(s);
            add(text, BorderLayout.CENTER);

            JPanel foot = new JPanel(new BorderLayout());
            foot.setOpaque(false);
            foot.setBorder(BorderFactory.createEmptyBorder(10, 14, 0, 12));
            JLabel st = plain(statusWord);
            st.setIcon(Theme.dot(status));
            st.setHorizontalAlignment(SwingConstants.LEFT);
            st.setIconTextGap(7);
            st.setFont(Theme.font(st, Font.PLAIN, 12f));
            st.setForeground(Theme.MUTED);
            foot.add(st, BorderLayout.CENTER);
            play = new PlayButton(32);
            play.setToolTipText(playTip);
            play.setEnabled(onPlay != null);
            if (onPlay != null) play.addActionListener(e -> onPlay.run());
            foot.add(play, BorderLayout.EAST);
            add(foot, BorderLayout.SOUTH);
            watchMouse(onOpen);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(WIDTH, super.getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.antialias(g2);
            int w = getWidth(), h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0, 0, w - 1, h - 1, 14, 14);
            g2.setColor(isHover() ? Theme.RAISED : Theme.SURFACE);
            g2.fill(shape);
            g2.setColor(isHover() ? Theme.mix(Theme.INK, Theme.MOSS, 0.65) : Theme.LINE);
            g2.draw(shape);
            g2.dispose();
        }

        @Override
        protected void paintChildren(Graphics g) {
            // the art's top corners follow the card's rounding
            Graphics2D g2 = (Graphics2D) g.create();
            g2.clip(new RoundRectangle2D.Float(1, 1, getWidth() - 2, getHeight() - 2, 13, 13));
            super.paintChildren(g2);
            g2.dispose();
        }
    }

    /** A round Moss button with a play triangle; brighter on hover, darker when pressed, Line when disabled. */
    static final class PlayButton extends JButton {
        private final int size;

        PlayButton(int size) {
            this.size = size;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            getAccessibleContext().setAccessibleName("Play");
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(size, size);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.antialias(g2);
            ButtonModel m = getModel();
            int d = Math.min(getWidth(), getHeight()) - 1, x = (getWidth() - d) / 2, y = (getHeight() - d) / 2;
            g2.setColor(!isEnabled() ? Theme.LINE : m.isPressed() ? Theme.MOSS_PRESSED : m.isRollover() ? Theme.MOSS_HOVER : Theme.MOSS);
            g2.fillOval(x, y, d, d);
            if (isFocusOwner()) {
                g2.setColor(Theme.BONE);
                g2.drawOval(x, y, d, d);
            }
            java.awt.geom.Path2D tri = new java.awt.geom.Path2D.Float();
            float cx = x + d / 2f + d * 0.04f, cy = y + d / 2f, s = d * 0.21f;
            tri.moveTo(cx - s * 0.8f, cy - s);
            tri.lineTo(cx + s, cy);
            tri.lineTo(cx - s * 0.8f, cy + s);
            tri.closePath();
            g2.setColor(isEnabled() ? Theme.INK : Theme.FAINT);
            g2.fill(tri);
            g2.dispose();
        }
    }

    // ---- sidebar ---------------------------------------------------------------------------------------------------

    /** A sidebar entry: Muted text, Raised under the mouse, Bone on a Selection wash with a Moss bar when current. */
    static final class NavItem extends JButton {
        private boolean current;

        NavItem(String text) {
            super(text);
            setHorizontalAlignment(SwingConstants.LEFT);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(Theme.font(this, Font.PLAIN, 14f));
            setBorder(BorderFactory.createEmptyBorder(9, 16, 9, 12));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setCurrent(false);
            getModel().addChangeListener(e -> {
                if (!current) setForeground(getModel().isRollover() ? Theme.BONE : Theme.MUTED);
            });
        }

        void setCurrent(boolean on) {
            current = on;
            setForeground(on ? Theme.BONE : Theme.MUTED);
            setFont(Theme.font(this, on ? Font.BOLD : Font.PLAIN, 14f));
            repaint();
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.antialias(g2);
            int w = getWidth(), h = getHeight();
            if (current || getModel().isRollover()) {
                g2.setColor(current ? Theme.mix(Theme.INK, Theme.MOSS, 0.14) : Theme.RAISED);
                g2.fillRoundRect(0, 0, w, h, 10, 10);
            }
            if (current) {
                g2.setColor(Theme.MOSS);
                g2.fillRoundRect(0, 7, 4, h - 14, 4, 4);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    // ---- links -----------------------------------------------------------------------------------------------------

    /**
     * A label that shows its text as is, never as HTML: for text from mods, saves and other files ({@code <html>} at
     * its start would otherwise be rendered, images and all). The property is set before the text, as Swing reads it
     * when the text is set.
     */
    static JLabel plain(String text) {
        JLabel l = new JLabel();
        l.putClientProperty("html.disable", Boolean.TRUE);
        l.setText(text);
        return l;
    }

    /** A text link in Moss, underlined under the mouse (plain text, see {@link #plain}). */
    static JLabel link(String text, Runnable action) {
        JLabel l = plain(text);
        l.setForeground(Theme.MOSS);
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        Font plain = Theme.font(l, Font.PLAIN, 12.5f);
        l.setFont(plain);
        l.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                l.setFont(plain.deriveFont(java.util.Map.of(java.awt.font.TextAttribute.UNDERLINE, java.awt.font.TextAttribute.UNDERLINE_ON)));
                l.setForeground(Theme.MOSS_HOVER);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                l.setFont(plain);
                l.setForeground(Theme.MOSS);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                action.run();
            }
        });
        return l;
    }

    // ---- layout ----------------------------------------------------------------------------------------------------

    /** A panel inside a scroll pane that takes the viewport's width (so grids wrap and text wraps). */
    static class ScrollablePanel extends JPanel implements Scrollable {
        ScrollablePanel(LayoutManager layout) {
            super(layout);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(24, r.height - 48); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Equal-width cells, as many per row as fit; rows as tall as their tallest cell. */
    static final class Grid implements LayoutManager {
        private final int cellW, gap;

        Grid(int cellW, int gap) {
            this.cellW = cellW;
            this.gap = gap;
        }

        private int columns(Container p) {
            Insets in = p.getInsets();
            int w = p.getWidth() > 0 ? p.getWidth() : 4 * cellW + 3 * gap + in.left + in.right;
            return Math.max(1, (w - in.left - in.right + gap) / (cellW + gap));
        }

        @Override
        public Dimension preferredLayoutSize(Container p) {
            Insets in = p.getInsets();
            int cols = columns(p), n = p.getComponentCount(), h = 0;
            for (int r = 0; r * cols < n; r++) {
                int rowH = 0;
                for (int i = r * cols; i < Math.min(n, (r + 1) * cols); i++) rowH = Math.max(rowH, p.getComponent(i).getPreferredSize().height);
                h += rowH + (r > 0 ? gap : 0);
            }
            return new Dimension(cols * cellW + (cols - 1) * gap + in.left + in.right, h + in.top + in.bottom);
        }

        @Override
        public Dimension minimumLayoutSize(Container p) {
            return new Dimension(cellW, 0);
        }

        @Override
        public void layoutContainer(Container p) {
            Insets in = p.getInsets();
            int cols = columns(p), n = p.getComponentCount(), y = in.top;
            for (int r = 0; r * cols < n; r++) {
                int rowH = 0;
                for (int i = r * cols; i < Math.min(n, (r + 1) * cols); i++) rowH = Math.max(rowH, p.getComponent(i).getPreferredSize().height);
                for (int i = r * cols; i < Math.min(n, (r + 1) * cols); i++) {
                    p.getComponent(i).setBounds(in.left + (i - r * cols) * (cellW + gap), y, cellW, rowH);
                }
                y += rowH + gap;
            }
        }

        @Override public void addLayoutComponent(String name, Component comp) {}
        @Override public void removeLayoutComponent(Component comp) {}
    }

    /** A section title (Hazard overline) with an optional link on the right. */
    static JComponent section(String title, JComponent right) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        JLabel l = new JLabel(title.toUpperCase(java.util.Locale.ROOT));
        l.setFont(Theme.overline(l));
        l.setForeground(Theme.HAZARD);
        p.add(l, BorderLayout.WEST);
        if (right != null) p.add(right, BorderLayout.EAST);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return p;
    }
}
