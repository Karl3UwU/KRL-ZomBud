package io.github.karl3uwu.zombud.launcher;

import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.SwingUtilities;

import io.github.karl3uwu.zombud.core.InstalledMod;

/**
 * Mod icons, posters and save thumbnails for the launcher. Images load on two background threads, are scaled once
 * (at twice the size, so they stay sharp on scaled displays) and are cached by file and size. Until an image is
 * loaded, and for good when a mod has none or it can't be read, a lettered placeholder in palette colors stands in.
 * {@code repaint} runs on the event thread once a requested image is ready.
 */
final class ModImages {
    private ModImages() {}

    /** Bigger files are left alone (a broken or absurd poster shouldn't stall the launcher). */
    static final long MAX_BYTES = 16L * 1024 * 1024;

    static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "krl-images");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static final Map<String, BufferedImage> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
    /** Images being loaded, with every repaint asked for while they load (all run once it's done). */
    private static final Map<String, List<Runnable>> PENDING = new ConcurrentHashMap<>();

    /** How an image fills its box. */
    enum Fit { CONTAIN, COVER }

    /** The mod's icon (else its first poster) as a rounded square; a placeholder while loading or when there's none. */
    static Icon icon(InstalledMod mod, String name, int size, Runnable repaint) {
        Path file = mod != null ? mod.iconFile() : null;
        return image(file, size, size, Fit.COVER, size / 5f, placeholder(name, size), repaint);
    }

    /** A poster or save thumbnail scaled into w x h. */
    static Icon picture(Path file, int w, int h, Fit fit, float arc, Icon fallback, Runnable repaint) {
        return image(file, w, h, fit, arc, fallback, repaint);
    }

    /** Up to four mod icons in a 2x2 grid (a mod pack's card art), on a Surface tile. */
    static Icon collage(List<InstalledMod> mods, List<String> names, int w, int h, Runnable repaint) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.antialias(g2);
                g2.setColor(Theme.mix(Theme.INK, Theme.BONE, 0.03));
                g2.fillRect(x, y, w, h);
                int n = Math.min(4, names.size());
                if (n == 0) {
                    logoIcon(h / 2).paintIcon(c, g2, x + (w - h / 2) / 2, y + h / 4);
                } else {
                    int s = Math.min((w - 36) / 2, (h - 30) / 2), gap = 10;
                    int gx = x + (w - (2 * s + gap)) / 2, gy = y + (h - (2 * s + gap)) / 2;
                    for (int i = 0; i < n; i++) {
                        Icon ic = icon(mods.get(i), names.get(i), s, repaint);
                        ic.paintIcon(c, g2, gx + (i % 2) * (s + gap), gy + (i / 2) * (s + gap));
                    }
                }
                g2.dispose();
            }

            @Override public int getIconWidth() { return w; }
            @Override public int getIconHeight() { return h; }
        };
    }

    /** For the UI preview: waits until no image is loading (or the timeout passes). */
    static void awaitIdle(long timeoutMillis) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (!PENDING.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(20);
    }

    static Icon logoIcon(int size) {
        BufferedImage logo = Theme.logo(size * 2);
        return new Scaled(logo, size, size, 0);
    }

    private static Icon image(Path file, int w, int h, Fit fit, float arc, Icon fallback, Runnable repaint) {
        if (file == null) return fallback;
        String key = file + "|" + w + "x" + h + "|" + fit;
        BufferedImage img = CACHE.get(key);
        if (img != null) return new Scaled(img, w, h, arc);
        if (FAILED.contains(key)) return fallback;
        request(key, file, w, h, fit, repaint);
        // looks the image up again on every paint: a label holding it shows the real image once it's loaded
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                BufferedImage now = CACHE.get(key);
                if (now != null) new Scaled(now, w, h, arc).paintIcon(c, g, x, y);
                else fallback.paintIcon(c, g, x, y);
            }

            @Override public int getIconWidth() { return w; }
            @Override public int getIconHeight() { return h; }
        };
    }

    static void request(String key, Path file, int w, int h, Fit fit, Runnable repaint) {
        boolean[] first = {false};
        PENDING.compute(key, (k, waiters) -> {
            if (waiters == null) {
                waiters = new ArrayList<>();
                first[0] = true;
            }
            if (repaint != null) waiters.add(repaint);
            return waiters;
        });
        if (!first[0]) return;
        POOL.execute(() -> {
            try {
                BufferedImage loaded = load(file, w * 2, h * 2, fit);
                if (loaded != null) CACHE.put(key, loaded);
                else FAILED.add(key);
            } catch (Throwable t) {
                FAILED.add(key);
            } finally {
                List<Runnable> waiters = PENDING.remove(key);
                if (waiters != null) {
                    for (Runnable r : waiters) SwingUtilities.invokeLater(r);
                }
            }
        });
    }

    /** Decodes and scales to exactly w x h (COVER crops, CONTAIN letterboxes on transparent). Null if unreadable. */
    static BufferedImage load(Path file, int w, int h, Fit fit) throws java.io.IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES) return null;
        BufferedImage src = ImageIO.read(file.toFile());
        if (src == null) return null;
        double sx = (double) w / src.getWidth(), sy = (double) h / src.getHeight();
        double s = fit == Fit.COVER ? Math.max(sx, sy) : Math.min(sx, sy);
        int dw = Math.max(1, (int) Math.round(src.getWidth() * s)), dh = Math.max(1, (int) Math.round(src.getHeight() * s));
        BufferedImage scaled = downscale(src, dw, dh);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(scaled, (w - dw) / 2, (h - dh) / 2, null);
        g.dispose();
        return out;
    }

    /** Halving steps, then one bicubic step: smooth even for big posters shrunk to icons. */
    private static BufferedImage downscale(BufferedImage src, int w, int h) {
        BufferedImage cur = src;
        int cw = src.getWidth(), ch = src.getHeight();
        while (cw / 2 >= w && ch / 2 >= h) {
            cw /= 2;
            ch /= 2;
            cur = draw(cur, cw, ch);
        }
        return cw == w && ch == h && cur != src ? cur : draw(cur, w, h);
    }

    private static BufferedImage draw(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** A rounded tile with the mod name's first letter, in one of three palette colors picked from the name. */
    static Icon placeholder(String name, int size) {
        String n = name == null || name.isBlank() ? "?" : name.trim();
        int cp = n.codePoints().filter(Character::isLetterOrDigit).findFirst().orElse('?');
        String letter = new String(Character.toChars(Character.toUpperCase(cp)));
        Color[] colors = {Theme.MOSS, Theme.HAZARD, Theme.BONE};
        Color c = colors[Math.floorMod(n.toLowerCase(java.util.Locale.ROOT).hashCode(), colors.length)];
        return new Icon() {
            @Override
            public void paintIcon(Component comp, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.antialias(g2);
                Shape tile = new RoundRectangle2D.Float(x, y, size, size, size / 5f, size / 5f);
                g2.setColor(Theme.mix(Theme.INK, c, 0.18));
                g2.fill(tile);
                g2.setColor(Theme.mix(Theme.INK, c, 0.40));
                g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, size - 1, size - 1, size / 5f, size / 5f));
                g2.setColor(c);
                g2.setFont(Theme.font(comp, Font.BOLD, size * 0.48f));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(letter, x + (size - fm.stringWidth(letter)) / 2f, y + (size - fm.getHeight()) / 2f + fm.getAscent());
                g2.dispose();
            }

            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    /** A cached image painted at w x h, optionally clipped to a rounded rectangle. */
    private record Scaled(BufferedImage img, int w, int h, float arc) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.antialias(g2);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            if (arc > 0) g2.clip(new RoundRectangle2D.Float(x, y, w, h, arc, arc));
            g2.drawImage(img, x, y, w, h, null);
            g2.dispose();
        }

        @Override public int getIconWidth() { return w; }
        @Override public int getIconHeight() { return h; }
    }
}
