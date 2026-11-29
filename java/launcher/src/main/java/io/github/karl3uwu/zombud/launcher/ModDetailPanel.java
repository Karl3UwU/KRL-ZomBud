package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModInfo;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * One mod, as the game's Mods panel shows it: icon, name, description, posters, then Status, Version, Author,
 * Homepage, Path, Mod ID, Workshop ID, Source and game version, its dependencies and what it's incompatible with.
 * Below that, what KRL knows: its Java part and the problems the resolver found for it in the current list.
 */
final class ModDetailPanel extends JPanel {
    private final Supplier<Set<String>> favorites;
    private final Consumer<String> openMod;
    private final JPanel content = new Widgets.ScrollablePanel(null);
    private final JScrollPane scroll;

    /** {@code favorites}: mods starred in the game's Mods screen; {@code openMod}: show another mod (a dependency). */
    ModDetailPanel(Supplier<Set<String>> favorites, Consumer<String> openMod) {
        super(new BorderLayout());
        this.favorites = favorites;
        this.openMod = openMod;
        setOpaque(true);
        setBackground(Theme.SURFACE);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(true);
        content.setBackground(Theme.SURFACE);
        content.setBorder(BorderFactory.createEmptyBorder(18, 20, 20, 20));
        scroll = new JScrollPane(content);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        add(scroll, BorderLayout.CENTER);
        show(null, null, Map.of());
    }

    /** {@code entry} is the mod's place in the current list (null in the library); {@code mod} null = not installed. */
    void show(String id, Resolver.Entry entry, Map<String, InstalledMod> installed) {
        content.removeAll();
        InstalledMod mod = id == null ? null : entry != null && entry.mod() != null ? entry.mod() : installed.get(id);
        if (id == null) {
            JLabel hint = new JLabel("Select a mod to see everything about it.");
            hint.setForeground(Theme.MUTED);
            content.add(hint);
        } else {
            build(id, mod, entry, installed);
        }
        for (Component c : content.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        content.revalidate();
        content.repaint();
        javax.swing.SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
    }

    private void build(String id, InstalledMod mod, Resolver.Entry entry, Map<String, InstalledMod> installed) {
        ModInfo info = mod != null ? mod.info() : null;
        String name = info != null ? info.displayName() : id;

        // header: icon, name, the muted line, chips
        JPanel head = new JPanel(new BorderLayout(16, 0));
        head.setOpaque(false);
        head.add(new JLabel(ModImages.icon(mod, name, 72, () -> content.repaint())), BorderLayout.WEST);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("<html>" + HomeWindow.esc(name) + "</html>");
        title.setFont(Theme.font(title, Font.BOLD, 20f));
        title.setForeground(Theme.BONE);
        titles.add(title);
        StringBuilder line = new StringBuilder();
        if (info != null && info.author() != null) line.append("by ").append(info.author());
        if (info != null && info.modVersion() != null) line.append(line.isEmpty() ? "" : "   ·   ").append("version ").append(info.modVersion());
        if (info != null && info.category() != null) line.append(line.isEmpty() ? "" : "   ·   ").append(info.category());
        if (!line.isEmpty()) {
            JLabel sub = Widgets.plain(line.toString());
            sub.setForeground(Theme.MUTED);
            titles.add(Box.createVerticalStrut(2));
            titles.add(sub);
        }
        JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        chips.setOpaque(false);
        Color status = statusColor(mod, entry);
        chips.add(new Theme.Chip(statusWord(mod, entry), status));
        if (favorites.get().contains(id)) {
            chips.add(Box.createHorizontalStrut(6));
            chips.add(new Theme.Chip("★ favorite in game", Theme.HAZARD));
        }
        if (info != null && !info.jars().isEmpty()) {
            chips.add(Box.createHorizontalStrut(6));
            chips.add(new Theme.Chip("Java mod", Theme.BONE));
        }
        titles.add(Box.createVerticalStrut(8));
        titles.add(chips);
        for (Component c : titles.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        head.add(titles, BorderLayout.CENTER);
        content.add(head);

        // problems first: they're why someone opens a mod
        if (entry != null && !entry.problems().isEmpty()) {
            content.add(Box.createVerticalStrut(14));
            for (Resolver.Problem p : entry.problems()) {
                Color c = p.severity() == Resolver.Severity.ERROR ? Theme.BLOOD : Theme.HAZARD;
                content.add(callout(c, p.message()));
                content.add(Box.createVerticalStrut(6));
            }
        }

        String desc = info != null ? descriptionHtml(info.description()) : null;
        if (desc != null && !desc.isBlank()) {
            content.add(Box.createVerticalStrut(18));
            content.add(overline("Description"));
            content.add(Box.createVerticalStrut(6));
            content.add(html(desc));
        }

        List<Path> posters = mod != null ? mod.posterFiles() : List.of();
        if (!posters.isEmpty()) {
            content.add(Box.createVerticalStrut(18));
            content.add(overline(posters.size() == 1 ? "Poster" : "Posters"));
            content.add(Box.createVerticalStrut(8));
            JPanel strip = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            strip.setOpaque(false);
            for (int i = 0; i < Math.min(posters.size(), 6); i++) {
                if (i > 0) strip.add(Box.createHorizontalStrut(10));
                int s = i == 0 ? 160 : 96;
                strip.add(new JLabel(ModImages.picture(posters.get(i), s, s, ModImages.Fit.CONTAIN, 10,
                    ModImages.placeholder(name, s), () -> content.repaint())));
            }
            content.add(strip);
        }

        // the game's parameter rows, in its order
        content.add(Box.createVerticalStrut(18));
        content.add(overline("Details"));
        content.add(Box.createVerticalStrut(6));
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        int row = 0;
        row = param(grid, row, "Status", text(statusWord(mod, entry) + (entry != null && entry.addedFor() != null
            ? " (added: required by " + entry.addedFor() + ")" : "")));
        row = param(grid, row, "Version", text(info != null && info.modVersion() != null ? info.modVersion() : "not given"));
        row = param(grid, row, "Author", text(info != null && info.author() != null ? info.author() : "not given"));
        if (info != null && info.url() != null) {
            String home = safeLink(info.url());
            row = param(grid, row, "Homepage", home != null ? Widgets.link(info.url(), () -> browse(home)) : text(info.url()));
        }
        if (mod != null) {
            row = param(grid, row, "Path", withLink(text(mod.dir().toString()), "Show folder", () -> open(mod.dir())));
        }
        row = param(grid, row, "Mod ID", text(id));
        if (mod != null && mod.workshopId() != null) {
            long wid = mod.workshopId();
            row = param(grid, row, "Workshop ID", withLink(text(String.valueOf(wid)), "Open in Steam",
                () -> browse("steam://url/CommunityFilePage/" + wid)));
        }
        if (mod != null) row = param(grid, row, "Source", text(source(mod)));
        if (info != null && (info.versionMin() != null || info.versionMax() != null)) {
            row = param(grid, row, "Game version", text((info.versionMin() != null ? info.versionMin() : "any") + "  to  "
                + (info.versionMax() != null ? info.versionMax() : "any")));
        }
        if (info != null && !info.jars().isEmpty()) {
            row = param(grid, row, "Java", lines(javaText(info, entry)));
        }
        content.add(grid);

        if (info != null) {
            relations("Dependencies", info.require(), installed, true);
            relations("Incompatible with", info.incompatible(), installed, false);
            relations("Loads after", info.loadModAfter(), installed, false);
            relations("Loads before", info.loadModBefore(), installed, false);
        }
    }

    /** A list of other mods by id: dot (Moss installed, Blood missing for dependencies), name, click to open it. */
    private void relations(String title, List<String> ids, Map<String, InstalledMod> installed, boolean required) {
        if (ids.isEmpty()) return;
        content.add(Box.createVerticalStrut(18));
        content.add(overline(title));
        content.add(Box.createVerticalStrut(6));
        for (String other : ids) {
            InstalledMod m = installed.get(other);
            Color dot = m != null ? (required ? Theme.MOSS : Theme.MUTED) : (required ? Theme.BLOOD : Theme.FAINT);
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
            row.setOpaque(false);
            JLabel d = new JLabel(Theme.dot(dot));
            row.add(d);
            row.add(Box.createHorizontalStrut(8));
            String label = m != null ? m.displayName() + "  (" + other + ")" : other;
            if (m != null && openMod != null) {
                row.add(Widgets.link(label, () -> openMod.accept(other)));
            } else {
                JLabel l = Widgets.plain(label + (m == null ? "   not installed" : ""));
                l.setForeground(m == null && required ? Theme.BLOOD : Theme.MUTED);
                row.add(l);
            }
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
            content.add(row);
        }
    }

    // ---- text ------------------------------------------------------------------------------------------------------

    private static final Pattern TAG = Pattern.compile("<\\s*([A-Za-z][^<>]{0,80})>");

    /**
     * mod.info description to HTML: text escaped, the game's line tags ({@code <LINE>}, {@code <BR>}) become line
     * breaks, its other tags (colors, sizes, images, centering) are dropped.
     */
    static String descriptionHtml(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder();
        Matcher m = TAG.matcher(raw);
        int last = 0;
        while (m.find()) {
            sb.append(HomeWindow.esc(raw.substring(last, m.start())));
            String tag = m.group(1).trim().toUpperCase(Locale.ROOT);
            if (tag.equals("LINE") || tag.startsWith("BR")) sb.append("<br>");
            last = m.end();
        }
        sb.append(HomeWindow.esc(raw.substring(last)));
        return sb.toString().replaceAll("(\\s*<br>\\s*){3,}", "<br><br>").replaceAll("^(\\s*<br>)+|(<br>\\s*)+$", "").trim();
    }

    private static String statusWord(InstalledMod mod, Resolver.Entry entry) {
        if (mod == null) return "not installed";
        if (entry == null) return "installed";
        Resolver.Severity w = entry.worst();
        return w == null ? "ready" : entry.problems().get(0).kind().label;
    }

    private static Color statusColor(InstalledMod mod, Resolver.Entry entry) {
        if (mod == null) return Theme.BLOOD;
        if (entry == null) return Theme.MOSS;
        Resolver.Severity w = entry.worst();
        return w == null ? Theme.MOSS : w == Resolver.Severity.ERROR ? Theme.BLOOD : Theme.HAZARD;
    }

    private static String source(InstalledMod m) {
        return switch (m.source()) {
            case WORKSHOP -> "Steam Workshop";
            case UPLOAD -> "Workshop upload folder (yours)";
            case LOCAL -> "Local mods folder";
        };
    }

    private static String javaText(ModInfo info, Resolver.Entry entry) {
        if (info.madeForZombieBuddy()) return "Made for ZombieBuddy: its Java part doesn't load in KRL ZomBud.";
        StringBuilder sb = new StringBuilder();
        for (ModInfo.JarEntry j : info.jars()) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append(j.path());
            if (j.krlMin() != null || j.krlMax() != null) {
                sb.append("  (KRL ").append(j.krlMin() != null ? j.krlMin() : "any").append(" to ")
                    .append(j.krlMax() != null ? j.krlMax() : "any").append(")");
            }
        }
        if (entry != null) {
            for (Resolver.Jar j : entry.jars()) {
                sb.append("\n").append(j.approved() == null ? "Needs your approval before it runs."
                    : j.approved() ? "Approved by you." : "Blocked by you.");
            }
        }
        return sb.toString();
    }

    // ---- small pieces ----------------------------------------------------------------------------------------------

    private static JLabel overline(String text) {
        JLabel l = new JLabel(text.toUpperCase(Locale.ROOT));
        l.setFont(Theme.overline(l));
        l.setForeground(Theme.MUTED);
        return l;
    }

    /**
     * An HTML pane that wraps to its parent's width and asks for the height that takes (a plain JEditorPane in a
     * box layout reports its one-line height and shows only the first line).
     */
    static final class WrapPane extends JEditorPane {
        WrapPane(String html) {
            super("text/html", html);
        }

        @Override
        public Dimension getPreferredSize() {
            java.awt.Container parent = getParent();
            if (parent != null && parent.getWidth() > 0) {
                Insets in = parent.getInsets();
                int w = Math.max(40, parent.getWidth() - in.left - in.right);
                setSize(w, Short.MAX_VALUE);
                return new Dimension(w, super.getPreferredSize().height);
            }
            return super.getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    /** Wrapping, selectable-looking body text (an HTML pane that takes the panel's width). */
    private static JEditorPane html(String body) {
        JEditorPane p = new WrapPane("<html><body>" + body + "</body></html>");
        p.setEditable(false);
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder());
        p.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
        p.setFont(Theme.font(null, Font.PLAIN, 13f));
        p.setForeground(Theme.BONE);
        return p;
    }

    /** A one-line value; longer than {@code MAX_VALUE} characters it's shortened from the left (full text in the tooltip). */
    private static JLabel text(String s) {
        String shown = s.length() > MAX_VALUE ? "..." + s.substring(s.length() - MAX_VALUE + 3) : s;
        JLabel l = Widgets.plain(shown);
        l.setForeground(Theme.BONE);
        l.setFont(Theme.font(null, Font.PLAIN, 13f));
        if (!shown.equals(s)) l.setToolTipText(s);
        return l;
    }

    static final int MAX_VALUE = 58;

    /** Several lines (the Java row): one label per line. */
    private static JComponent lines(String s) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        for (String line : s.split("\n")) p.add(text(line));
        return p;
    }

    /** Wrapping text for notes (an HTML pane that takes the panel's width). */
    private static JEditorPane wrapping(String s) {
        return html(HomeWindow.esc(s));
    }

    private static JComponent withLink(JComponent value, String linkText, Runnable action) {
        JPanel p = new JPanel(new BorderLayout(0, 2));
        p.setOpaque(false);
        p.add(value, BorderLayout.CENTER);
        JPanel l = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        l.setOpaque(false);
        l.add(Widgets.link(linkText, action));
        p.add(l, BorderLayout.SOUTH);
        return p;
    }

    private static int param(JPanel grid, int row, String label, JComponent value) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.anchor = GridBagConstraints.FIRST_LINE_START;
        c.insets = new Insets(5, 0, 5, 16);
        JLabel l = new JLabel(label);
        l.setForeground(Theme.MUTED);
        l.setPreferredSize(new Dimension(108, l.getPreferredSize().height));
        grid.add(l, c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(5, 0, 5, 0);
        grid.add(value, c);
        return row + 1;
    }

    /**
     * A note on the dark wash of a palette color with a bar of that color on its left. The text pane is the callout
     * itself (no wrapper panel), so it wraps against the detail panel's real width.
     */
    private static JComponent callout(Color color, String message) {
        JEditorPane text = wrapping(message);
        text.setOpaque(true);
        text.setBackground(Theme.tint(color));
        text.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 3, 0, 0, color),
            BorderFactory.createEmptyBorder(7, 10, 7, 10)));
        return text;
    }

    private static final Set<String> LINK_SCHEMES = Set.of("http", "https", "steam");

    /**
     * The link if it's one we open from mod-provided text: an absolute http, https or steam URI with something after
     * the scheme. Null otherwise (file:, javascript:, ms-settings:, relative or malformed): shown, not clickable.
     */
    static String safeLink(String uri) {
        if (uri == null || uri.isBlank()) return null;
        try {
            java.net.URI u = new java.net.URI(uri.trim());
            String scheme = u.getScheme();
            if (scheme == null || !LINK_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) return null;
            String rest = u.getRawSchemeSpecificPart();
            if (rest == null || rest.isEmpty()) return null;
            if (!scheme.equalsIgnoreCase("steam") && (u.getHost() == null || u.getHost().isEmpty())) return null;
            return u.toString();
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    static void browse(String uri) {
        String safe = safeLink(uri);
        if (safe == null) return;
        try {
            java.awt.Desktop.getDesktop().browse(java.net.URI.create(safe));
        } catch (Exception ignored) {
            // no browser / Steam: nothing to do
        }
    }

    static void open(Path dir) {
        try {
            java.awt.Desktop.getDesktop().open(dir.toFile());
        } catch (Exception ignored) {
            // no file manager
        }
    }
}
