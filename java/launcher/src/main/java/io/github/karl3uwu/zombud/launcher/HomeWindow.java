package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonModel;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModListFile;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * The launcher window, laid out like a mod pack manager: a sidebar (Home, Mod packs, Saves, Servers, Mods and the
 * Play buttons) and pages of cards. Home has a Continue card for the last session, the mod packs and the recent saves.
 * Mod packs are the presets saved in the game's Mods screen, the launcher's own mod sets and the game's current mod
 * list. Opening a pack, a save or a server shows its mods with icons and, for the selected mod, everything the game's
 * Mods panel shows ({@link ModBrowser}). Discovery and the mod scan run in the background, so the window is up at once.
 * Colors and pieces come from {@link Theme} and {@link Widgets}; every clickable thing reacts to the mouse.
 */
public final class HomeWindow implements Launcher.Chooser {
    /** What the home screen needs; suppliers may be slow (they run in the background). */
    public record Context(LaunchCommand command, Path userRoot, Path krlDir, Path sessionsDir, LauncherLog log,
                          Supplier<String> gameBuild, Supplier<String> loaderVersion, List<Path> extraSteamRoots,
                          Path approvalsFile, Launcher.CrashHandler crashHandler) {}

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault());
    static final String HOME = "home", PACKS = "packs", SAVES = "saves", SERVERS = "servers", MODS = "mods", DETAIL = "detail",
        SETTINGS = "settings";

    private final Context ctx;
    private volatile ModCatalog catalog;
    private volatile Discovery.Result found;
    private final CompletableFuture<Launcher.Plan> result = new CompletableFuture<>();
    private final Map<String, Resolver.Resolution> resolutions = new java.util.concurrent.ConcurrentHashMap<>();

    private JFrame frame;
    private JLabel status;
    private JLabel headerInfo;
    private ContinueCard continueCard;
    private JButton vanilla;
    private JButton modded;
    private JButton join;
    private boolean moddedAvailable;
    private String moddedProblem;
    private JComponent banner;

    private final CardLayout pages = new CardLayout();
    private final JPanel pageHost = new JPanel(pages);
    private final Map<String, Widgets.NavItem> nav = new LinkedHashMap<>();
    private String currentPage = HOME, backPage = HOME;
    private JPanel homeBody, packsBody, savesBody, serversBody;
    private ModBrowser library;
    private SettingsPage settings;
    private JPanel detailHeader;
    private ModBrowser detailBrowser;
    private Runnable reopenDetail;

    public HomeWindow(Context ctx) {
        this.ctx = ctx;
    }

    /** Display name -> id of installed mods, for crash reports (empty until the scan finished). */
    public Map<String, String> modNames() {
        Map<String, String> out = new HashMap<>();
        ModCatalog c = catalog;
        if (c != null) for (InstalledMod m : c.installed().values()) out.putIfAbsent(m.displayName(), m.id());
        return out;
    }

    // ---- what can be launched --------------------------------------------------------------------------------------

    /** A save or a hosted server. */
    record Row(String header, Discovery.Save save, Discovery.HostedServer server) {
        String key() {
            return save != null ? "save:" + save.key() : server != null ? "server:" + server.name() : "h:" + header;
        }
    }

    /** A mod pack: a preset from the game's Mods screen, a launcher mod set or the game's current mod list. */
    record Pack(String name, String source, List<String> mods) {
        String key() {
            return "pack:" + source + ":" + name;
        }
    }

    static final String FROM_GAME_PRESET = "In-game preset", FROM_KRL = "KRL mod set", FROM_GAME_LIST = "Game's mod list";

    private List<Pack> packs() {
        List<Pack> out = new ArrayList<>();
        Discovery.Result f = found;
        if (f == null) return out;
        if (!f.defaultMods().isEmpty()) out.add(new Pack("Current in-game mods", FROM_GAME_LIST, f.defaultMods()));
        for (ModPresets.Preset p : f.presets().presets()) out.add(new Pack(p.name(), FROM_GAME_PRESET, p.mods()));
        ModCatalog c = catalog;
        if (c != null) {
            List<String> last = c.loadModSet(ModCatalog.LAST_SET);
            if (last != null && !last.isEmpty()) out.add(new Pack("Last used", FROM_KRL, last));
            for (String s : c.modSets()) {
                List<String> ids = c.loadModSet(s);
                if (ids != null) out.add(new Pack(s, FROM_KRL, ids));
            }
        }
        return out;
    }

    private Set<String> favorites() {
        Discovery.Result f = found;
        return f != null ? f.presets().favorites() : Set.of();
    }

    // ---- window ----------------------------------------------------------------------------------------------------

    @Override
    public Launcher.Plan choose(boolean moddedAvailable, String moddedProblem) throws Exception {
        this.moddedAvailable = moddedAvailable;
        SwingUtilities.invokeAndWait(() -> build(moddedProblem));
        loadInBackground();
        try {
            return result.get();
        } finally {
            SwingUtilities.invokeLater(() -> frame.dispose()); // gone while the game runs
        }
    }

    private void finish(Launcher.Plan plan) {
        if (result.complete(plan) && frame != null) frame.setVisible(false);
    }

    private void build(String moddedProblem) {
        frame = new JFrame("KRL ZomBud");
        frame.setIconImages(Theme.icons());
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                result.complete(Launcher.Plan.CANCEL);
            }
        });
        frame.setContentPane(content(moddedProblem));
        frame.getRootPane().setDefaultButton(vanilla);
        frame.setSize(1200, 780);
        frame.setMinimumSize(new Dimension(980, 620));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        frame.toFront();
    }

    /** Everything inside the window; separate from {@link #build} so the UI preview can paint it without one. */
    JComponent content(String moddedProblem) {
        this.moddedProblem = moddedProblem;
        continueCard = new ContinueCard();
        continueCard.show("Looking for your last session...", "", Theme.FAINT, false);
        Path unfinished = Launcher.unfinishedSession(ctx.sessionsDir());
        banner = unfinished != null ? unfinishedBanner(unfinished) : null;

        homeBody = gridHost();
        packsBody = gridHost();
        savesBody = gridHost();
        serversBody = gridHost();
        library = new ModBrowser(this::favorites, true);
        detailBrowser = new ModBrowser(this::favorites, false);
        detailHeader = new JPanel(new BorderLayout());
        detailHeader.setOpaque(false);

        pageHost.setOpaque(false);
        pageHost.add(page(homeBody, null, null, true), HOME);
        pageHost.add(page(packsBody, "Mod packs", "Presets from the game's Mods screen, your KRL mod sets and the game's current list.", true), PACKS);
        pageHost.add(page(savesBody, "Saves", "Your singleplayer worlds, newest first.", true), SAVES);
        pageHost.add(page(serversBody, "Servers", "Servers you host from the game.", true), SERVERS);
        pageHost.add(page(library, "Mods", "Every mod installed for this game build.", false), MODS);
        settings = new SettingsPage(configFile());
        pageHost.add(page(settings, "Settings", "Loader settings. Changes are saved at once and apply from the next game start.", true), SETTINGS);
        JPanel detail = new JPanel(new BorderLayout(0, 16));
        detail.setOpaque(false);
        detail.setBorder(BorderFactory.createEmptyBorder(20, 24, 18, 24));
        detail.add(detailHeader, BorderLayout.NORTH);
        detail.add(detailBrowser, BorderLayout.CENTER);
        pageHost.add(detail, DETAIL);
        fillPages();

        status = new JLabel(moddedAvailable ? "Looking for saves and mods..." : "Play modded is off: " + moddedProblem);
        status.setForeground(moddedAvailable ? Theme.MUTED : Theme.HAZARD);
        status.setFont(Theme.font(status, Font.PLAIN, 12f));
        JPanel statusBar = Theme.fill(new JPanel(new BorderLayout()), Theme.SURFACE);
        statusBar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
            BorderFactory.createEmptyBorder(7, 18, 8, 18)));
        statusBar.add(status, BorderLayout.CENTER);

        JPanel root = Theme.fill(new JPanel(new BorderLayout()), Theme.INK);
        root.add(header(), BorderLayout.NORTH);
        root.add(sidebar(), BorderLayout.WEST);
        root.add(pageHost, BorderLayout.CENTER);
        root.add(statusBar, BorderLayout.SOUTH);
        showPage(HOME);
        return root;
    }

    /** Logo and name on the left, game build and KRL version on the right, hazard tape under it. */
    private JComponent header() {
        JLabel brand = new JLabel("<html><span style='color:" + Theme.hex(Theme.MOSS) + "'>KRL</span>&nbsp;ZomBud</html>",
            new ImageIcon(Theme.logo(34)), JLabel.LEFT);
        brand.setIconTextGap(12);
        brand.setFont(Theme.font(brand, Font.BOLD, 20f));
        brand.setForeground(Theme.BONE);
        headerInfo = new JLabel(" ");
        headerInfo.setFont(Theme.font(headerInfo, Font.PLAIN, 12f));
        headerInfo.setForeground(Theme.MUTED);
        JPanel bar = Theme.fill(new JPanel(new BorderLayout()), Theme.SURFACE);
        bar.setBorder(BorderFactory.createEmptyBorder(12, 18, 12, 18));
        bar.add(brand, BorderLayout.WEST);
        bar.add(headerInfo, BorderLayout.EAST);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.add(bar, BorderLayout.CENTER);
        wrap.add(new Theme.HazardStripe(5), BorderLayout.SOUTH);
        return wrap;
    }

    /** The pages, then the Play buttons at the bottom (Play vanilla is the Enter key). */
    private JComponent sidebar() {
        JPanel side = Theme.fill(new JPanel(), Theme.mix(Theme.INK, Theme.BONE, 0.025));
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.LINE),
            BorderFactory.createEmptyBorder(16, 12, 16, 12)));
        String[][] items = {{HOME, "Home"}, {PACKS, "Mod packs"}, {SAVES, "Saves"}, {SERVERS, "Servers"}, {MODS, "Mods"},
            {SETTINGS, "Settings"}};
        for (String[] it : items) {
            Widgets.NavItem n = new Widgets.NavItem(it[1]);
            n.addActionListener(e -> showPage(it[0]));
            nav.put(it[0], n);
            side.add(n);
            side.add(Box.createVerticalStrut(2));
        }
        side.add(Box.createVerticalGlue());

        modded = Theme.primary(new JButton("Play modded..."));
        modded.setEnabled(moddedAvailable);
        modded.setToolTipText(moddedAvailable ? "Pick mods for a new game" : moddedProblem);
        modded.addActionListener(e -> playModdedNew(null, null, null));
        join = Theme.secondary(new JButton("Join server..."));
        join.setEnabled(moddedAvailable);
        join.setToolTipText(moddedAvailable ? "Join a server by address, with mods you pick" : moddedProblem);
        join.addActionListener(e -> joinServer());
        vanilla = Theme.secondary(new JButton("Play vanilla"));
        vanilla.setToolTipText("Start the game exactly as Steam would, with nothing of KRL ZomBud loaded");
        vanilla.addActionListener(e -> finish(Launcher.Plan.VANILLA));
        for (JButton b : new JButton[] {modded, join, vanilla}) {
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(Integer.MAX_VALUE, b.getPreferredSize().height + 6));
            side.add(b);
            side.add(Box.createVerticalStrut(8));
        }
        side.setPreferredSize(new Dimension(212, 10));
        return side;
    }

    void showPage(String name) {
        if (!name.equals(DETAIL) && !name.equals(currentPage)) backPage = name;
        currentPage = name;
        pages.show(pageHost, name);
        String navKey = name.equals(DETAIL) ? backPage : name;
        nav.forEach((k, n) -> n.setCurrent(k.equals(navKey)));
    }

    /** A page: optional title and line under it, then the body (in a scroll pane for card grids). */
    private static JComponent page(JComponent body, String title, String subtitle, boolean scroll) {
        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(20, 24, 18, 24));
        if (title != null) {
            JPanel head = new JPanel();
            head.setOpaque(false);
            head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
            JLabel t = new JLabel(title);
            t.setFont(Theme.font(t, Font.BOLD, 22f));
            t.setForeground(Theme.BONE);
            head.add(t);
            if (subtitle != null) {
                JLabel s = new JLabel(subtitle);
                s.setForeground(Theme.MUTED);
                head.add(Box.createVerticalStrut(2));
                head.add(s);
            }
            p.add(head, BorderLayout.NORTH);
        }
        if (scroll) {
            JScrollPane sp = new JScrollPane(body);
            sp.setBorder(BorderFactory.createEmptyBorder());
            sp.setOpaque(false);
            sp.getViewport().setOpaque(false);
            sp.getVerticalScrollBar().setUnitIncrement(24);
            p.add(sp, BorderLayout.CENTER);
        } else {
            p.add(body, BorderLayout.CENTER);
        }
        return p;
    }

    private static JPanel gridHost() {
        JPanel p = new Widgets.ScrollablePanel(null);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        return p;
    }

    private static JPanel grid() {
        JPanel g = new JPanel(new Widgets.Grid(Widgets.Card.WIDTH, 16));
        g.setOpaque(false);
        g.setAlignmentX(Component.LEFT_ALIGNMENT);
        return g;
    }

    private JPanel unfinishedBanner(Path sessionFile) {
        JPanel p = Theme.fill(new JPanel(new BorderLayout(12, 0)), Theme.tint(Theme.HAZARD));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 4, 0, 0, Theme.HAZARD),
            BorderFactory.createEmptyBorder(8, 12, 8, 10)));
        JLabel text = new JLabel("<html><b>Your last modded session didn't finish normally.</b>"
            + "<span style='color:" + Theme.hex(Theme.MUTED) + "'>&nbsp;&nbsp;The launcher can tell you what probably went wrong.</span></html>");
        text.setForeground(Theme.BONE);
        p.add(text, BorderLayout.CENTER);
        JButton details = Theme.secondary(new JButton("What happened?"));
        details.addActionListener(e -> {
            try {
                LaunchRequest req = SessionWriter.readRequest(sessionFile);
                String id = sessionFile.getFileName().toString().replace(".json", "");
                SessionWriter.Info info = new SessionWriter.Info(id, java.time.Instant.EPOCH, "unknown", "unknown",
                    sessionFile.resolveSibling(id + ".stage"), sessionFile.getParent(), req);
                CrashAnalyzer.Outcome o = CrashAnalyzer.analyze(info, -1, java.time.Instant.MAX, null,
                    ctx.userRoot().resolve("console.txt"), modNames());
                Launcher.writeResult(info, o);
                p.setVisible(false);
                Launcher.Plan plan = ctx.crashHandler().onCrash(o, info, false);
                if (plan != null && plan.kind() != Launcher.Kind.CANCEL && moddedAvailable) finish(plan);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(frame, "Can't read that session: " + ex.getMessage());
            }
        });
        p.add(details, BorderLayout.EAST);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        return p;
    }

    // ---- background loading ----------------------------------------------------------------------------------------

    private void loadInBackground() {
        new SwingWorker<Void, Void>() {
            String error;

            @Override
            protected Void doInBackground() {
                error = loadNow(() -> SwingUtilities.invokeLater(HomeWindow.this::fillPages));
                return null;
            }

            @Override
            protected void done() {
                applyLoaded(error);
            }
        }.execute();
    }

    /** Discovery and the mod scan. {@code savesFound} runs once the saves are known. Returns an error, or null. */
    private String loadNow(Runnable savesFound) {
        long t0 = System.nanoTime();
        try {
            found = Discovery.scan(ctx.userRoot());
            savesFound.run();
            var libs = io.github.karl3uwu.zombud.core.SteamLibraries.find(ctx.command().gameDir(), ctx.extraSteamRoots());
            catalog = ModCatalog.load(ctx.userRoot(), ctx.krlDir(), libs, ctx.gameBuild().get(), ctx.loaderVersion().get(),
                ctx.approvalsFile());
            resolveAll();
            ctx.log().log("home: " + found.saves().size() + " saves, " + found.servers().size() + " servers, "
                + found.presets().presets().size() + " game presets, " + catalog.installed().size() + " mods ("
                + libs.size() + " Steam libraries) in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            return null;
        } catch (Throwable t) {
            ctx.log().log("home: discovery failed: " + t);
            return t.toString();
        }
    }

    private void resolveAll() {
        resolutions.clear();
        for (Discovery.Save s : found.saves()) if (s.mods() != null) resolutions.put("save:" + s.key(), catalog.resolve(s.mods()));
        for (Discovery.HostedServer h : found.servers()) resolutions.put("server:" + h.name(), catalog.resolve(h.config().mods()));
        for (Pack p : packs()) resolutions.put(p.key(), catalog.resolve(p.mods()));
    }

    private void applyLoaded(String error) {
        if (error != null) {
            status.setText("Couldn't read your saves or mods (" + error + "). Play modded uses the game's own mod list.");
            status.setForeground(Theme.HAZARD);
        } else if (catalog != null) {
            headerInfo.setText("game " + catalog.gameBuild() + "   ·   KRL ZomBud " + catalog.loaderVersion());
            List<String> notes = new ArrayList<>();
            if (!moddedAvailable) notes.add("Play modded is off: " + moddedProblem);
            notes.add(catalog.installed().size() + " mods installed");
            notes.add(found.presets().presets().size() + " presets from the game");
            if (catalog.approvalsProblem() != null) notes.add("approvals file unreadable: " + catalog.approvalsProblem());
            status.setText(String.join("   ·   ", notes));
            status.setForeground(!moddedAvailable || catalog.approvalsProblem() != null ? Theme.HAZARD : Theme.MUTED);
        }
        fillPages();
    }

    // ---- pages -----------------------------------------------------------------------------------------------------

    /** (Re)builds the card pages and the library from what's known so far. */
    private void fillPages() {
        updateContinueCard();
        boolean loading = found == null;
        boolean modsKnown = catalog != null;

        homeBody.removeAll();
        if (banner != null) {
            homeBody.add(banner);
            homeBody.add(Box.createVerticalStrut(14));
        }
        continueCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        homeBody.add(continueCard);
        homeBody.add(Box.createVerticalStrut(24));
        List<Pack> packs = packs();
        homeBody.add(Widgets.section("Mod packs", packs.size() > 4 ? Widgets.link("See all " + packs.size() + "  →", () -> showPage(PACKS)) : null));
        homeBody.add(Box.createVerticalStrut(10));
        homeBody.add(cards(packs.subList(0, Math.min(4, packs.size())).stream().map(this::packCard).toList(),
            loading || !modsKnown ? "Looking for mod packs..." : "No mod packs yet. Save a preset in the game's Mods screen, or a mod set in Play modded."));
        homeBody.add(Box.createVerticalStrut(24));
        List<Discovery.Save> saves = found != null ? found.saves() : List.of();
        homeBody.add(Widgets.section("Recent saves", saves.size() > 4 ? Widgets.link("See all " + saves.size() + "  →", () -> showPage(SAVES)) : null));
        homeBody.add(Box.createVerticalStrut(10));
        homeBody.add(cards(saves.subList(0, Math.min(4, saves.size())).stream().map(this::saveCard).toList(),
            loading ? "Looking for saves..." : "No saves yet."));

        packsBody.removeAll();
        packsBody.add(cards(packs.stream().map(this::packCard).toList(), modsKnown ? "No mod packs yet." : "Looking for mod packs..."));
        savesBody.removeAll();
        savesBody.add(cards(saves.stream().map(this::saveCard).toList(), loading ? "Looking for saves..." : "No saves yet."));
        serversBody.removeAll();
        List<Discovery.HostedServer> servers = found != null ? found.servers() : List.of();
        serversBody.add(cards(servers.stream().map(this::serverCard).toList(),
            loading ? "Looking for servers..." : "No hosted servers. Servers you host from the game's Host screen show up here."));

        if (modsKnown) {
            List<ModBrowser.Item> all = new ArrayList<>();
            for (InstalledMod m : catalog.sortedByName().values()) all.add(new ModBrowser.Item(m.id(), m, null));
            library.setItems(all, catalog.installed());
        }
        for (JPanel p : new JPanel[] {homeBody, packsBody, savesBody, serversBody}) {
            p.revalidate();
            p.repaint();
        }
        if (reopenDetail != null && currentPage.equals(DETAIL)) reopenDetail.run();
    }

    private static JComponent cards(List<? extends JComponent> cards, String empty) {
        if (cards.isEmpty()) {
            JLabel l = new JLabel(empty);
            l.setForeground(Theme.MUTED);
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            return l;
        }
        JPanel g = grid();
        cards.forEach(g::add);
        return g;
    }

    private List<InstalledMod> modsOf(List<String> ids) {
        List<InstalledMod> out = new ArrayList<>();
        for (String id : ids) out.add(catalog != null ? catalog.installed().get(id) : null);
        return out;
    }

    /** Card art: up to four mod icons, those with a real icon first. */
    private Icon collage(List<String> ids) {
        List<String> order = new ArrayList<>(ids);
        if (catalog != null) order.sort(java.util.Comparator.comparing(id -> {
            InstalledMod m = catalog.installed().get(id);
            return m == null || m.iconFile() == null;
        }));
        List<String> top = order.subList(0, Math.min(4, order.size()));
        List<String> names = top.stream().map(id -> {
            InstalledMod m = catalog != null ? catalog.installed().get(id) : null;
            return m != null ? m.displayName() : id;
        }).toList();
        return ModImages.collage(modsOf(top), names, Widgets.Card.WIDTH - 2, Widgets.Card.ART_HEIGHT, pageHost::repaint);
    }

    private Widgets.Card packCard(Pack p) {
        Resolver.Resolution r = resolutions.get(p.key());
        return new Widgets.Card(collage(p.mods()), p.name(), p.source() + "   ·   " + count(p.mods().size()),
            colorOf(r), shortStatus(r), "Start a new game with this pack",
            () -> openPack(p), moddedAvailable ? () -> launchPack(p) : null);
    }

    private Widgets.Card saveCard(Discovery.Save s) {
        Row row = new Row(null, s, null);
        Resolver.Resolution r = resolutions.get(row.key());
        Icon art = s.thumb() != null
            ? ModImages.picture(s.thumb(), Widgets.Card.WIDTH - 2, Widgets.Card.ART_HEIGHT, ModImages.Fit.COVER, 0,
                collage(s.mods() != null ? s.mods() : List.of()), pageHost::repaint)
            : collage(s.mods() != null ? s.mods() : List.of());
        return new Widgets.Card(art, s.name(), s.mode() + "   ·   " + WHEN.format(s.lastPlayed()), colorOf(row, r),
            row.save() != null && !hasMods(row) ? "vanilla" : shortStatus(r), primaryLabel(row), () -> openSave(s), primaryEnabled(row, r) ? () -> primaryAction(row) : null);
    }

    private Widgets.Card serverCard(Discovery.HostedServer h) {
        Row row = new Row(null, null, h);
        Resolver.Resolution r = resolutions.get(row.key());
        String sub = (h.config().map() != null ? h.config().map() + "   ·   " : "")
            + (h.lastPlayed() != null ? WHEN.format(h.lastPlayed()) : "never played");
        return new Widgets.Card(collage(h.config().mods()), h.name(), sub, colorOf(row, r), shortStatus(r),
            "Host this server (modded)", () -> openServer(h), primaryEnabled(row, r) ? () -> primaryAction(row) : null);
    }

    // ---- detail page: one pack, save or server ---------------------------------------------------------------------

    void openPack(Pack p) {
        Resolver.Resolution r = resolutions.computeIfAbsent(p.key(), k -> catalog != null ? catalog.resolve(p.mods()) : null);
        JButton play = Theme.primary(new JButton("Play"));
        play.setToolTipText("Start a new game with this pack");
        play.setEnabled(moddedAvailable && catalog != null && (r == null || r.launchable()));
        play.addActionListener(e -> launchPack(p));
        JButton edit = Theme.secondary(new JButton("Change mods..."));
        edit.setToolTipText("Open the mod picker with this pack's mods, then launch");
        edit.setEnabled(moddedAvailable && catalog != null);
        edit.addActionListener(e -> playModdedNew(null, p.mods(), "Mods for a new game: " + p.name()));
        showDetail(collage(p.mods()), p.source(), p.name(), count(p.mods().size()), r, true, List.of(), List.of(edit, play),
            p.mods(), () -> openPack(p));
    }

    void openSave(Discovery.Save s) {
        Row row = new Row(null, s, null);
        Resolver.Resolution r = resolutions.get(row.key());
        JButton go = Theme.primary(new JButton(primaryLabel(row)));
        go.setEnabled(primaryEnabled(row, r));
        go.addActionListener(e -> primaryAction(row));
        List<JButton> actions = new ArrayList<>();
        if (s.mods() != null && r != null) {
            JButton remove = Theme.danger(new JButton("Remove selected mod..."));
            remove.setToolTipText("Take the mod selected below out of this save (mods.txt is backed up first)");
            remove.addActionListener(e -> {
                ModBrowser.Item it = detailBrowser.selected();
                removeFromSave(s, it != null ? it.entry() : null);
            });
            actions.add(remove);
        }
        actions.add(go);
        Icon art = s.thumb() != null ? ModImages.picture(s.thumb(), 148, 84, ModImages.Fit.COVER, 10,
            collage(s.mods() != null ? s.mods() : List.of()), pageHost::repaint) : null;
        String sub = "last played " + WHEN.format(s.lastPlayed()) + (s.mods() == null
            ? "   ·   no mods.txt: the game uses its own mod list" : "   ·   " + count(s.mods().size()));
        showDetail(art, s.mode() + " save", s.name(), sub, r, r != null,
            List.of(), actions, s.mods() != null ? s.mods() : List.of(), () -> openSave(s));
    }

    void openServer(Discovery.HostedServer h) {
        Row row = new Row(null, null, h);
        Resolver.Resolution r = resolutions.get(row.key());
        JButton go = Theme.primary(new JButton("Host (modded)"));
        go.setEnabled(primaryEnabled(row, r));
        go.addActionListener(e -> primaryAction(row));
        String sub = (h.config().map() != null ? h.config().map() + "   ·   " : "")
            + (h.lastPlayed() != null ? "last played " + WHEN.format(h.lastPlayed()) : "never played")
            + "   ·   " + count(h.config().mods().size());
        showDetail(collage(h.config().mods()), "Hosted server", h.name(), sub, r, true, workshopMismatch(h), List.of(go),
            h.config().mods(), () -> openServer(h));
    }

    /** The detail page: back link, art, overline, title, muted line, status chip, notes, actions; the mods below. */
    private void showDetail(Icon art, String overline, String title, String sub, Resolver.Resolution r, boolean showStatus,
                            List<String> notes, List<JButton> actions, List<String> ids, Runnable reopen) {
        reopenDetail = reopen;
        detailHeader.removeAll();
        JPanel left = new JPanel(new BorderLayout(18, 0));
        left.setOpaque(false);
        if (art != null) left.add(new JLabel(art), BorderLayout.WEST);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(Widgets.link("←  " + titleOf(backPage), () -> showPage(backPage)));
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
            text.add(new Theme.Chip(statusWord(r), colorOf(r)));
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
        detailHeader.add(left, BorderLayout.CENTER);
        detailHeader.add(right, BorderLayout.EAST);

        List<ModBrowser.Item> items = new ArrayList<>();
        Map<String, InstalledMod> installed = catalog != null ? catalog.installed() : Map.of();
        if (r != null) {
            for (Resolver.Entry e : r.entries()) items.add(new ModBrowser.Item(e.id(), e.mod(), e));
        } else {
            for (String id : ids) items.add(new ModBrowser.Item(id, installed.get(id), null));
        }
        detailBrowser.setItems(items, installed);
        detailHeader.revalidate();
        detailHeader.repaint();
        showPage(DETAIL);
    }

    private static String titleOf(String page) {
        return switch (page) {
            case PACKS -> "Mod packs";
            case SAVES -> "Saves";
            case SERVERS -> "Servers";
            case MODS -> "Mods";
            case SETTINGS -> "Settings";
            default -> "Home";
        };
    }

    private static String count(int n) {
        return n + (n == 1 ? " mod" : " mods");
    }

    // ---- continue card ---------------------------------------------------------------------------------------------

    private void updateContinueCard() {
        if (found == null) return;
        Row target = null;
        String why = null;
        try {
            List<String> ids = SessionWriter.ids(ctx.sessionsDir());
            if (!ids.isEmpty()) {
                LaunchRequest last = SessionWriter.readRequest(ctx.sessionsDir().resolve(ids.get(ids.size() - 1) + ".json"));
                if (last.intent().kind() == LaunchRequest.IntentKind.CONTINUE && found.save(last.intent().target()) != null) {
                    target = new Row(null, found.save(last.intent().target()), null);
                } else if (last.intent().kind() == LaunchRequest.IntentKind.HOST && found.server(last.intent().target()) != null) {
                    target = new Row(null, null, found.server(last.intent().target()));
                }
                why = "your last KRL session";
            }
        } catch (Exception ignored) {
            // fall back to the game's latest save
        }
        if (target == null && found.latestSave() != null && found.save(found.latestSave()) != null) {
            target = new Row(null, found.save(found.latestSave()), null);
            why = "the game's latest save";
        }
        for (var l : continueCard.getActionListeners()) continueCard.removeActionListener(l);
        if (target == null) {
            continueCard.show("Nothing to continue yet", "Pick a mod pack for a new game, or play vanilla.", Theme.FAINT, false);
            return;
        }
        Row t = target;
        Resolver.Resolution r = resolutions.get(t.key());
        String name = t.save() != null ? t.save().name() + "  ·  " + t.save().mode() : "Host " + t.server().name();
        int count = t.save() != null ? (t.save().mods() == null ? 0 : t.save().mods().size()) : t.server().config().mods().size();
        // a modded save can't start while Play modded is off (primaryAction does nothing then): show it as such
        boolean canStart = moddedAvailable || (t.save() != null && !hasMods(t));
        continueCard.show(name, count(count) + "   ·   " + why + "   ·   " + (canStart ? statusWord(t, r) : "Play modded is off"),
            colorOf(t, r), canStart);
        continueCard.addActionListener(e -> primaryAction(t));
    }

    /**
     * The big "continue where you left off" button: an overline, the save's name, a muted line under it, a bar in the
     * save's status color on the left and a round Moss play button on the right.
     */
    static final class ContinueCard extends JButton {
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

    // ---- actions ---------------------------------------------------------------------------------------------------

    private static boolean hasMods(Row row) {
        return row.save() != null ? row.save().mods() != null && !row.save().mods().isEmpty() : !row.server().config().mods().isEmpty();
    }

    private String primaryLabel(Row row) {
        if (row.server() != null) return "Host (modded)";
        return hasMods(row) ? "Continue (modded)" : "Continue (vanilla)";
    }

    private boolean primaryEnabled(Row row, Resolver.Resolution r) {
        if (row.save() != null && !hasMods(row)) return true; // vanilla
        return moddedAvailable && (catalog == null || (r != null && r.launchable()));
    }

    private void primaryAction(Row row) {
        if (row == null || row.header() != null) return;
        if (row.save() != null && !hasMods(row)) { // a save without mods: vanilla, the player loads it
            finish(Launcher.Plan.VANILLA);
            return;
        }
        if (!moddedAvailable) return;
        if (catalog == null) {
            JOptionPane.showMessageDialog(frame, "Still checking your mods, one moment.");
            return;
        }
        List<String> ids = row.save() != null ? row.save().mods() : row.server().config().mods();
        LaunchRequest.Intent intent = row.save() != null
            ? new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, row.save().key())
            : new LaunchRequest.Intent(LaunchRequest.IntentKind.HOST, row.server().name());
        String label = row.save() != null ? row.save().key() : "host " + row.server().name();
        LaunchRequest req = prepare(ids, intent, label, List.of());
        if (req != null) finish(Launcher.Plan.modded(req));
    }

    /** A new game with a pack's mods, straight away (remembered as the last used set). */
    private void launchPack(Pack p) {
        if (!moddedAvailable) return;
        if (catalog == null) {
            JOptionPane.showMessageDialog(frame, "Still checking your mods, one moment.");
            return;
        }
        rememberLast(p.mods());
        LaunchRequest req = prepare(p.mods(), LaunchRequest.Intent.NEW, "pack " + p.name(), List.of());
        if (req != null) finish(Launcher.Plan.modded(req));
    }

    private void rememberLast(List<String> ids) {
        try {
            catalog.saveModSet(ModCatalog.LAST_SET, ids);
        } catch (Exception ignored) {
            // not remembered
        }
    }

    /** Resolve, ask for approvals, refuse on errors. Null = don't launch. */
    LaunchRequest prepare(List<String> ids, LaunchRequest.Intent intent, String label, List<String> extraArgs) {
        Resolver.Resolution r = catalog.resolve(ids);
        if (!r.launchable()) {
            StringBuilder sb = new StringBuilder("This mod list can't be launched yet:\n\n");
            for (Resolver.Problem p : r.problems()) if (p.severity() == Resolver.Severity.ERROR) sb.append("• ").append(p.message()).append("\n");
            JOptionPane.showMessageDialog(frame, sb.toString(), "KRL ZomBud", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        List<Resolver.Jar> pending = r.jarsNeedingApproval();
        if (!pending.isEmpty()) {
            List<String[]> lines = new ArrayList<>();
            for (Resolver.Jar j : pending) {
                Resolver.Entry owner = r.entries().stream().filter(e -> e.jars().contains(j)).findFirst().orElse(null);
                lines.add(new String[] {owner != null && owner.mod() != null ? owner.mod().displayName() : j.pkg(),
                    j.path().getFileName().toString(), j.sha256().substring(0, 12)});
            }
            Object[] options = {"Allow", "Don't allow", "Cancel"};
            int choice = JOptionPane.showOptionDialog(frame, approvalMessage(lines), "Allow Java mods?",
                JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[2]);
            if (choice != 0 && choice != 1) return null;
            try {
                catalog.decide(r, pending, choice == 0);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(frame, "Couldn't save your choice: " + e.getMessage()
                    + "\nThe game starts without those mods' Java part.", "KRL ZomBud", JOptionPane.WARNING_MESSAGE);
            }
            r = catalog.resolve(ids);
        }
        return ModCatalog.request(r, intent, label, extraArgs);
    }

    /**
     * The approval prompt's text: why it asks, then one line per jar ({mod name, jar file name, first 12 hex of its
     * sha256}): the name in Bone, file and hash muted.
     */
    static String approvalMessage(List<String[]> jars) {
        StringBuilder sb = new StringBuilder("<html><div style='width:460px'><b>These mods include Java code.</b><br>"
            + "<span style='color:" + Theme.hex(Theme.MUTED) + "'>Java mods run with full access to your computer, like any program "
            + "you install. Allow them only if you trust their authors.</span><br><br>");
        for (String[] j : jars) {
            sb.append("<span style='color:").append(Theme.hex(Theme.HAZARD)).append("'>●</span>&nbsp; <b>").append(esc(j[0]))
                .append("</b>&nbsp;&nbsp;<span style='color:").append(Theme.hex(Theme.MUTED)).append("'>")
                .append(esc(j[1])).append(", sha256 ").append(esc(j[2])).append("...</span><br>");
        }
        // The launcher can't verify .zbs signatures; the agent does, and in a launcher session it skips a jar whose
        // signature is invalid unless it was explicitly approved as "Load anyway as unsigned" in the game's dialog.
        sb.append("<br><span style='color:").append(Theme.hex(Theme.MUTED)).append("'>Signatures are checked when the game "
            + "starts. A jar whose signature is invalid is not loaded, even if you allow it here.</span>");
        return sb.append("</div></html>").toString();
    }

    /** The mod picker, then launch: a new game, or joining {@code joinAddress}. {@code start} null = last used set. */
    private void playModdedNew(String joinAddress, List<String> start, String title) {
        if (catalog == null) {
            if (found == null || status.getText().startsWith("Couldn't")) { // discovery failed: step-1 behaviour
                finish(Launcher.Plan.modded(LaunchRequest.gameList()));
            } else {
                JOptionPane.showMessageDialog(frame, "Still checking your mods, one moment.");
            }
            return;
        }
        if (start == null) start = catalog.loadModSet(ModCatalog.LAST_SET);
        if (start == null) start = found != null ? found.defaultMods() : List.of();
        List<String> ids = ModPicker.pick(frame, catalog, start, found != null ? found.defaultMods() : List.of(),
            found != null ? found.presets() : ModPresets.Result.EMPTY, favorites(),
            title != null ? title : joinAddress == null ? "Play modded: pick mods for a new game" : "Mods for joining " + joinAddress);
        if (ids == null) return;
        rememberLast(ids);
        LaunchRequest req = joinAddress == null
            ? prepare(ids, LaunchRequest.Intent.NEW, "new game", List.of())
            : prepare(ids, new LaunchRequest.Intent(LaunchRequest.IntentKind.JOIN, joinAddress), "join " + joinAddress,
                List.of("+connect", joinAddress));
        if (req != null) finish(Launcher.Plan.modded(req));
    }

    private void joinServer() {
        String addr = JOptionPane.showInputDialog(frame, "Server address (host:port, port 16261 if left out):", "Join server",
            JOptionPane.QUESTION_MESSAGE);
        if (addr == null || addr.isBlank()) return;
        addr = addr.trim();
        if (!addr.matches("[\\w.\\-\\[\\]:]+")) {
            JOptionPane.showMessageDialog(frame, "That doesn't look like an address: " + addr);
            return;
        }
        if (!addr.contains(":") || addr.endsWith("]")) addr = addr + ":16261";
        playModdedNew(addr, null, null);
    }

    private void removeFromSave(Discovery.Save save, Resolver.Entry entry) {
        if (entry == null || !save.mods().contains(entry.id())) {
            JOptionPane.showMessageDialog(frame, "Select a mod of this save in the list first.");
            return;
        }
        int ok = JOptionPane.showConfirmDialog(frame, "Remove " + entry.id() + " from " + save.name() + "?\n\n"
                + "Some mods can't be removed from an existing save safely (items, buildings or vehicles they added may\n"
                + "break). The save's mods.txt is backed up as mods.txt.krl-bak first.",
            "Remove mod from save", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        try {
            Path f = save.dir().resolve("mods.txt");
            // Guarded: refuses to write unless the result is exactly the old list minus this one id.
            ModListFile.removeMod(f, entry.id());
            ctx.log().log("removed " + entry.id() + " from " + save.key() + " (backup mods.txt.krl-bak)");
            found = Discovery.scan(ctx.userRoot());
            resolveAll();
            Discovery.Save fresh = found.save(save.key());
            reopenDetail = fresh != null ? () -> openSave(fresh) : null;
            fillPages();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "Couldn't change mods.txt: " + e.getMessage());
        }
    }

    // ---- presentation helpers --------------------------------------------------------------------------------------

    /** Mods= entries whose Workshop item isn't in WorkshopItems= (players joining would miss them). */
    private List<String> workshopMismatch(Discovery.HostedServer h) {
        List<String> out = new ArrayList<>();
        if (catalog == null) return out;
        for (String id : h.config().mods()) {
            InstalledMod m = catalog.installed().get(id);
            if (m != null && m.workshopId() != null && !h.config().workshopItems().contains(m.workshopId())) {
                out.add("⚠ " + m.displayName() + ": its Workshop item " + m.workshopId() + " is not in WorkshopItems=.");
            }
        }
        return out;
    }

    private static Color colorOf(Resolver.Severity w) {
        return w == null ? Theme.MOSS : w == Resolver.Severity.ERROR ? Theme.BLOOD : Theme.HAZARD;
    }

    private Color colorOf(Row row, Resolver.Resolution r) {
        if (row.save() != null && !hasMods(row)) return Theme.FAINT;
        return colorOf(r);
    }

    private Color colorOf(Resolver.Resolution r) {
        if (r == null) return Theme.FAINT;
        return colorOf(r.worst());
    }

    private String statusWord(Row row, Resolver.Resolution r) {
        if (row.save() != null && !hasMods(row)) return "vanilla (no mods)";
        return statusWord(r);
    }

    private String statusWord(Resolver.Resolution r) {
        if (r == null) return catalog == null ? "checking mods..." : "unknown";
        Resolver.Severity w = r.worst();
        if (w == null) return "ready";
        long n = r.problems().size();
        return (w == Resolver.Severity.ERROR ? "can't launch: " : "warnings: ") + n + (n == 1 ? " problem" : " problems");
    }

    /** A card's status: ready, warnings or can't launch (the counts are on the detail page). */
    private String shortStatus(Resolver.Resolution r) {
        if (r == null) return catalog == null ? "checking..." : "unknown";
        Resolver.Severity w = r.worst();
        if (w == null) return "ready";
        long n = r.problems().stream().filter(p -> p.severity() == w).count();
        return w == Resolver.Severity.ERROR ? "can't launch" : n + (n == 1 ? " warning" : " warnings");
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---- UI preview ------------------------------------------------------------------------------------------------

    /** For the UI preview: builds and loads on this thread. */
    JComponent preview(String moddedProblem, boolean moddedAvailable) {
        this.moddedAvailable = moddedAvailable;
        JComponent root = content(moddedProblem);
        String error = loadNow(() -> {});
        applyLoaded(error);
        return root;
    }

    List<Pack> previewPacks() {
        return packs();
    }

    Discovery.Result previewFound() {
        return found;
    }

    ModBrowser previewDetailBrowser() {
        return detailBrowser;
    }

    ModBrowser previewLibrary() {
        return library;
    }

    SettingsPage previewSettings() {
        return settings;
    }

    /**
     * The loader's {@code config.json}: next to the approvals file ({@code ~/.krl_zombud/}), where the agent reads it.
     */
    Path configFile() {
        Path approvals = ctx.approvalsFile();
        return approvals != null ? approvals.resolveSibling(io.github.karl3uwu.zombud.core.LoaderConfig.FILE_NAME)
            : io.github.karl3uwu.zombud.core.LoaderConfig.defaultFile(Path.of(System.getProperty("user.home")));
    }

    /** The first card on the current page, to show its hover look. */
    void previewHoverFirstCard(String page) {
        JPanel body = switch (page) {
            case PACKS -> packsBody;
            case SAVES -> savesBody;
            case SERVERS -> serversBody;
            default -> homeBody;
        };
        hoverFirst(body);
    }

    private static boolean hoverFirst(java.awt.Container c) {
        for (Component child : c.getComponents()) {
            if (child instanceof Widgets.Card card) {
                card.forceHover(true);
                return true;
            }
            if (child instanceof java.awt.Container k && hoverFirst(k)) return true;
        }
        return false;
    }
}
