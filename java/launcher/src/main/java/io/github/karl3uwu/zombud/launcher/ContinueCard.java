package io.github.karl3uwu.zombud.launcher;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

import javax.swing.ButtonModel;
import javax.swing.JButton;

/**
 * The big "continue where you left off" button: an overline, the save's name, a muted line under it, a bar in the
 * save's status color on the left and a round Moss play button on the right.
 */
final class ContinueCard extends JButton {
    private String title = "", subtitle = "";
    private Color accent = Theme.FAINT;

    ContinueCard() {
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setRolloverEnabled(true);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setPreferredSize(new Dimension(400, 92));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 92));
    }

    void show(String title, String subtitle, Color accent, boolean enabled) {
        this.title = title;
        this.subtitle = subtitle;
        this.accent = accent;
        setEnabled(enabled);
        setToolTipText(enabled ? "Continue " + title : null);
        getAccessibleContext().setAccessibleName("Continue: " + title);
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.antialias(g2);
        int w = getWidth(), h = getHeight();
        float arc = 16;
        ButtonModel m = getModel();
        boolean on = isEnabled();
        Shape card = new RoundRectangle2D.Float(0, 0, w - 1, h - 1, arc, arc);
        g2.setColor(!on ? Theme.SURFACE : m.isPressed() ? Theme.PRESSED : m.isRollover() ? Theme.RAISED : Theme.SURFACE);
        g2.fill(card);
        g2.setColor(on && (isFocusOwner() || m.isRollover()) ? Theme.mix(Theme.INK, Theme.MOSS, 0.6) : Theme.LINE);
        g2.draw(card);
        Shape clip = g2.getClip();
        g2.clip(card);
        g2.setColor(on ? accent : Theme.LINE);
        g2.fillRect(0, 0, 5, h);
        g2.setClip(clip);

        int x = 24, right = w - 24;
        int playD = 46;
        if (on) {
            int px = right - playD, py = (h - playD) / 2;
            g2.setColor(m.isPressed() ? Theme.MOSS_PRESSED : m.isRollover() ? Theme.MOSS_HOVER : Theme.MOSS);
            g2.fillOval(px, py, playD, playD);
            Path2D tri = new Path2D.Float();
            float cx = px + playD / 2f + 2, cy = py + playD / 2f, s = playD * 0.20f;
            tri.moveTo(cx - s * 0.8f, cy - s);
            tri.lineTo(cx + s, cy);
            tri.lineTo(cx - s * 0.8f, cy + s);
            tri.closePath();
            g2.setColor(Theme.INK);
            g2.fill(tri);
            right = px - 16;
        }
        int textW = right - x;
        Font over = Theme.overline(this), big = Theme.font(this, Font.BOLD, 19f), small = Theme.font(this, Font.PLAIN, 12.5f);
        FontMetrics fo = g2.getFontMetrics(over), fb = g2.getFontMetrics(big), fs = g2.getFontMetrics(small);
        int block = fo.getHeight() + fb.getHeight() + fs.getHeight();
        int y = (h - block) / 2;
        g2.setFont(over);
        g2.setColor(on ? Theme.MOSS : Theme.FAINT);
        g2.drawString("CONTINUE", x, y + fo.getAscent());
        y += fo.getHeight();
        g2.setFont(big);
        g2.setColor(on ? Theme.BONE : Theme.MUTED);
        g2.drawString(ellipsize(title, fb, textW), x, y + fb.getAscent());
        y += fb.getHeight();
        g2.setFont(small);
        g2.setColor(Theme.MUTED);
        g2.drawString(ellipsize(subtitle, fs, textW), x, y + fs.getAscent());
        g2.dispose();
    }

    static String ellipsize(String s, FontMetrics fm, int width) {
        if (fm.stringWidth(s) <= width) return s;
        String dots = "...";
        int end = s.length();
        while (end > 0 && fm.stringWidth(s.substring(0, end) + dots) > width) end--;
        return s.substring(0, end) + dots;
    }
}
