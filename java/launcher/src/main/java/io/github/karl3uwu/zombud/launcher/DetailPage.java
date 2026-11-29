package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingWorker;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * The detail page of one pack, save or server: back link, art, overline, title, a muted line, the status chip, notes
 * and actions, with its mods below in a {@link ModBrowser}.
 */
final class DetailPage {
    private final HomeModel model;
    private final LaunchFlow flow;
    private final boolean moddedAvailable;
    private final Function<List<String>, Icon> collage;
    private final Runnable repaint;
    private final Consumer<String> showPage;
    private final Supplier<String> backPage;

    private final JPanel header = new JPanel(new BorderLayout());
    private final ModBrowser browser;
    private final JPanel root = new JPanel(new BorderLayout(0, 16));
    /** Shows the current detail again (after the data changed); null when none was opened. */
    private Runnable reopen;
    /** Key of what's shown, so a resolution finished in the background only reopens the page it belongs to. */
    private String shownKey;

    DetailPage(HomeModel model, LaunchFlow flow, boolean moddedAvailable, Function<List<String>, Icon> collage,
               Runnable repaint, Consumer<String> showPage, Supplier<String> backPage) {
        this.model = model;
        this.flow = flow;
        this.moddedAvailable = moddedAvailable;
        this.collage = collage;
        this.repaint = repaint;
        this.showPage = showPage;
        this.backPage = backPage;
        browser = new ModBrowser(model::favorites, false);
        header.setOpaque(false);
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(20, 24, 18, 24));
        root.add(header, BorderLayout.NORTH);
        root.add(browser, BorderLayout.CENTER);
    }

    JComponent component() {
        return root;
    }

    ModBrowser browser() {
        return browser;
    }

    /** Shows the current detail again, if one was opened. */
    void reopen() {
        if (reopen != null) reopen.run();
    }

    /** After a save changed: show it again (null = it's gone, nothing to reopen). */
    void reopenSave(Discovery.Save fresh) {
        reopen = fresh != null ? () -> openSave(fresh) : null;
    }

    void openPack(HomeModel.Pack p) {
        Resolver.Resolution r = model.resolution(p.key());
        if (r == null && model.catalog() != null) resolveInBackground(p);
        ModCatalog catalog = model.catalog();
        JButton play = Theme.primary(new JButton("Play"));
        play.setToolTipText("Start a new game with this pack");
        play.setEnabled(moddedAvailable && catalog != null && (r == null || r.launchable()));
        play.addActionListener(e -> flow.launchPack(p));
        JButton edit = Theme.secondary(new JButton("Change mods..."));
        edit.setToolTipText("Open the mod picker with this pack's mods, then launch");
        edit.setEnabled(moddedAvailable && catalog != null);
        edit.addActionListener(e -> flow.playModdedNew(null, p.mods(), "Mods for a new game: " + p.name()));
        show(p.key(), collage.apply(p.mods()), p.source(), p.name(), HomeModel.count(p.mods().size()), r, true, List.of(),
            List.of(edit, play), p.mods(), () -> openPack(p));
    }

    /** A pack the catalog hasn't resolved yet (resolving may hash jars): resolve off the EDT, then show it again. */
    private void resolveInBackground(HomeModel.Pack p) {
        new SwingWorker<Resolver.Resolution, Void>() {
            @Override
            protected Resolver.Resolution doInBackground() {
                return model.resolvePack(p);
            }

            @Override
            protected void done() {
                if (p.key().equals(shownKey) && model.resolution(p.key()) != null) openPack(p);
            }
        }.execute();
    }

    void openSave(Discovery.Save s) {
        HomeModel.Row row = HomeModel.Row.of(s);
        Resolver.Resolution r = model.resolution(row.key());
        JButton go = Theme.primary(new JButton(HomeModel.primaryLabel(row)));
        go.setEnabled(model.primaryEnabled(row, r, moddedAvailable));
        go.addActionListener(e -> flow.primaryAction(row));
        List<JButton> actions = new ArrayList<>();
        if (s.mods() != null && r != null) {
            JButton remove = Theme.danger(new JButton("Remove selected mod..."));
            remove.setToolTipText("Take the mod selected below out of this save (mods.txt is backed up first)");
            remove.addActionListener(e -> {
                ModBrowser.Item it = browser.selected();
                flow.removeFromSave(s, it != null ? it.entry() : null);
            });
            actions.add(remove);
        }
        actions.add(go);
        List<String> mods = s.mods() != null ? s.mods() : List.of();
        Icon art = s.thumb() != null ? ModImages.picture(s.thumb(), 148, 84, ModImages.Fit.COVER, 10, collage.apply(mods), repaint)
            : null;
        String sub = "last played " + HomeWindow.WHEN.format(s.lastPlayed()) + (s.mods() == null
            ? "   ·   no mods.txt: the game uses its own mod list" : "   ·   " + HomeModel.count(s.mods().size()));
        show(row.key(), art, s.mode() + " save", s.name(), sub, r, r != null, List.of(), actions, mods, () -> openSave(s));
    }

    void openServer(Discovery.HostedServer h) {
        HomeModel.Row row = HomeModel.Row.of(h);
        Resolver.Resolution r = model.resolution(row.key());
        JButton go = Theme.primary(new JButton("Host (modded)"));
        go.setEnabled(model.primaryEnabled(row, r, moddedAvailable));
        go.addActionListener(e -> flow.primaryAction(row));
        String sub = (h.config().map() != null ? h.config().map() + "   ·   " : "")
            + (h.lastPlayed() != null ? "last played " + HomeWindow.WHEN.format(h.lastPlayed()) : "never played")
            + "   ·   " + HomeModel.count(h.config().mods().size());
        show(row.key(), collage.apply(h.config().mods()), "Hosted server", h.name(), sub, r, true, model.workshopMismatch(h),
            List.of(go), h.config().mods(), () -> openServer(h));
    }

    private void show(String key, Icon art, String overline, String title, String sub, Resolver.Resolution r,
                      boolean showStatus, List<String> notes, List<JButton> actions, List<String> ids, Runnable reopen) {
        this.reopen = reopen;
        this.shownKey = key;
        header.removeAll();
        JPanel left = new JPanel(new BorderLayout(18, 0));
        left.setOpaque(false);
        if (art != null) left.add(new JLabel(art), BorderLayout.WEST);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(Widgets.link("←  " + titleOf(backPage.get()), () -> showPage.accept(backPage.get())));
        text.add(Box.createVerticalStrut(8));
        JLabel o = new JLabel(overline.toUpperCase(java.util.Locale.ROOT));
        o.setFont(Theme.overline(o));
        o.setForeground(Theme.MUTED);
        text.add(o);
        JLabel t = new JLabel(title);
        t.setFont(Theme.font(t, Font.BOLD, 22f));
        t.setForeground(Theme.BONE);
        text.add(t);
        JLabel s = new JLabel(sub);
        s.setForeground(Theme.MUTED);
        text.add(s);
        if (showStatus) {
            text.add(Box.createVerticalStrut(8));
            text.add(new Theme.Chip(model.statusWord(r), HomeWindow.colorOf(r)));
        }
        for (String n : notes) {
            JLabel l = new JLabel(n);
            l.setForeground(Theme.HAZARD);
            text.add(Box.createVerticalStrut(4));
            text.add(l);
        }
        for (Component c : text.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        left.add(text, BorderLayout.CENTER);
        JPanel buttons = new JPanel();
        buttons.setOpaque(false);
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.X_AXIS));
        for (JButton b : actions) {
            buttons.add(Box.createHorizontalStrut(8));
            buttons.add(b);
        }
        JPanel right = new JPanel(new BorderLayout());
        right.setOpaque(false);
        right.add(buttons, BorderLayout.SOUTH);
        header.add(left, BorderLayout.CENTER);
        header.add(right, BorderLayout.EAST);

        List<ModBrowser.Item> items = new ArrayList<>();
        ModCatalog catalog = model.catalog();
        Map<String, InstalledMod> installed = catalog != null ? catalog.installed() : Map.of();
        if (r != null) {
            for (Resolver.Entry e : r.entries()) items.add(new ModBrowser.Item(e.id(), e.mod(), e));
        } else {
            for (String id : ids) items.add(new ModBrowser.Item(id, installed.get(id), null));
        }
        browser.setItems(items, installed);
        header.revalidate();
        header.repaint();
        showPage.accept(HomeWindow.DETAIL);
    }

    static String titleOf(String page) {
        return switch (page) {
            case HomeWindow.PACKS -> "Mod packs";
            case HomeWindow.SAVES -> "Saves";
            case HomeWindow.SERVERS -> "Servers";
            case HomeWindow.MODS -> "Mods";
            case HomeWindow.SETTINGS -> "Settings";
            default -> "Home";
        };
    }
}
