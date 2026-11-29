package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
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
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * The launcher window, laid out like a mod pack manager: a sidebar (Home, Mod packs, Saves, Servers, Mods and the
 * Play buttons) and pages of cards. Home has a Continue card for the last session, the mod packs and the recent saves.
 * Mod packs are the presets saved in the game's Mods screen, the launcher's own mod sets and the game's current mod
 * list. Opening a pack, a save or a server shows its mods with icons and, for the selected mod, everything the game's
 * Mods panel shows ({@link DetailPage}, {@link ModBrowser}). What's known lives in {@link HomeModel} (discovery and
 * the mod scan run in the background, so the window is up at once); what the buttons do is in {@link LaunchFlow}.
 * Colors and pieces come from {@link Theme} and {@link Widgets}; every clickable thing reacts to the mouse.
 */
public final class HomeWindow implements Launcher.Chooser {
    /** What the home screen needs; suppliers may be slow (they run in the background). */
    public record Context(LaunchCommand command, Path userRoot, Path krlDir, Path sessionsDir, LauncherLog log,
                          Supplier<String> gameBuild, Supplier<String> loaderVersion, List<Path> extraSteamRoots,
                          Path approvalsFile, Launcher.CrashHandler crashHandler) {}

    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault());
    static final String HOME = "home", PACKS = "packs", SAVES = "saves", SERVERS = "servers", MODS = "mods", DETAIL = "detail",
        SETTINGS = "settings";

    private final Context ctx;
    private final HomeModel model;
    private final CompletableFuture<Launcher.Plan> result = new CompletableFuture<>();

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
    private LaunchFlow flow;
    private DetailPage detail;

    private final CardLayout pages = new CardLayout();
    private final JPanel pageHost = new JPanel(pages);
    private final Map<String, Widgets.NavItem> nav = new LinkedHashMap<>();
    private String currentPage = HOME, backPage = HOME;
    private JPanel homeBody, packsBody, savesBody, serversBody;
    private ModBrowser library;
    private SettingsPage settings;

    public HomeWindow(Context ctx) {
        this.ctx = ctx;
        this.model = HomeModel.of(ctx);
    }

    /** Display name -> id of installed mods, for crash reports (empty until the scan finished). */
    public Map<String, String> modNames() {
        return model.modNames();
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
        flow = new LaunchFlow(model, moddedAvailable, () -> frame, this::finish, ctx.log(), fresh -> {
            detail.reopenSave(fresh);
            fillPages();
        });
        continueCard = new ContinueCard();
        continueCard.show("Looking for your last session...", "", Theme.FAINT, false);
        Path unfinished = Launcher.unfinishedSession(ctx.sessionsDir());
        banner = unfinished != null ? unfinishedBanner(unfinished) : null;

        homeBody = gridHost();
        packsBody = gridHost();
        savesBody = gridHost();
        serversBody = gridHost();
        library = new ModBrowser(model::favorites, true);
        detail = new DetailPage(model, flow, moddedAvailable, this::collage, pageHost::repaint, this::showPage, () -> backPage);

        pageHost.setOpaque(false);
        pageHost.add(page(homeBody, null, null, true), HOME);
        pageHost.add(page(packsBody, "Mod packs", "Presets from the game's Mods screen, your KRL mod sets and the game's current list.", true), PACKS);
        pageHost.add(page(savesBody, "Saves", "Your singleplayer worlds, newest first.", true), SAVES);
        pageHost.add(page(serversBody, "Servers", "Servers you host from the game.", true), SERVERS);
        pageHost.add(page(library, "Mods", "Every mod installed for this game build.", false), MODS);
        settings = new SettingsPage(configFile());
        pageHost.add(page(settings, "Settings", "Loader settings. Changes are saved at once and apply from the next game start.", true), SETTINGS);
        pageHost.add(detail.component(), DETAIL);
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
        modded.addActionListener(e -> flow.playModdedNew(null, null, null));
        join = Theme.secondary(new JButton("Join server..."));
        join.setEnabled(moddedAvailable);
        join.setToolTipText(moddedAvailable ? "Join a server by address, with mods you pick" : moddedProblem);
        join.addActionListener(e -> flow.joinServer());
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
        details.addActionListener(e -> whatHappened(sessionFile, p, details));
        p.add(details, BorderLayout.EAST);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        return p;
    }

    /** Reads the session, its stage file and console.txt (up to 8 MB) off the EDT, then shows the crash dialog. */
    private void whatHappened(Path sessionFile, JPanel banner, JButton details) {
        details.setEnabled(false);
        Map<String, String> names = model.modNames();
        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() throws Exception {
                LaunchRequest req = SessionWriter.readRequest(sessionFile);
                String id = sessionFile.getFileName().toString().replace(".json", "");
                SessionWriter.Info info = new SessionWriter.Info(id, java.time.Instant.EPOCH, "unknown", "unknown",
                    sessionFile.resolveSibling(id + ".stage"), sessionFile.getParent(), req);
                Path console = ctx.userRoot().resolve("console.txt");
                // a console.txt from a later game run would blame the wrong session: leave its trace out
                if (CrashAnalyzer.consoleFromLaterRun(console, info.stageFile())) console = null;
                CrashAnalyzer.Outcome o = CrashAnalyzer.analyze(info, -1, java.time.Instant.MAX, null, console, names);
                Launcher.writeResult(info, o);
                return new Object[] {info, o};
            }

            @Override
            protected void done() {
                details.setEnabled(true);
                try {
                    Object[] r = get();
                    SessionWriter.Info info = (SessionWriter.Info) r[0];
                    CrashAnalyzer.Outcome o = (CrashAnalyzer.Outcome) r[1];
                    banner.setVisible(false);
                    Launcher.Plan plan = ctx.crashHandler().onCrash(o, info, false);
                    if (plan != null && plan.kind() != Launcher.Kind.CANCEL && moddedAvailable) finish(plan);
                } catch (Exception ex) {
                    Throwable cause = ex instanceof java.util.concurrent.ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                    JOptionPane.showMessageDialog(frame, "Can't read that session: " + cause.getMessage());
                }
            }
        }.execute();
    }

    // ---- background loading ----------------------------------------------------------------------------------------

    private void loadInBackground() {
        new SwingWorker<Void, Void>() {
            String error;

            @Override
            protected Void doInBackground() {
                error = model.loadNow(() -> SwingUtilities.invokeLater(HomeWindow.this::fillPages));
                return null;
            }

            @Override
            protected void done() {
                applyLoaded(error);
            }
        }.execute();
    }

    private void applyLoaded(String error) {
        ModCatalog catalog = model.catalog();
        if (error != null) {
            status.setText("Couldn't read your saves or mods (" + error + "). Play modded uses the game's own mod list.");
            status.setForeground(Theme.HAZARD);
        } else if (catalog != null) {
            headerInfo.setText("game " + catalog.gameBuild() + "   ·   KRL ZomBud " + catalog.loaderVersion());
            List<String> notes = new ArrayList<>();
            if (!moddedAvailable) notes.add("Play modded is off: " + moddedProblem);
            notes.add(catalog.installed().size() + " mods installed");
            notes.add(model.found().presets().presets().size() + " presets from the game");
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
        Discovery.Result found = model.found();
        ModCatalog catalog = model.catalog();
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
        List<HomeModel.Pack> packs = model.packs();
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
        if (currentPage.equals(DETAIL)) detail.reopen();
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

    /** Card art: up to four mod icons, those with a real icon first. */
    private Icon collage(List<String> ids) {
        ModCatalog catalog = model.catalog();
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
        return ModImages.collage(model.modsOf(top), names, Widgets.Card.WIDTH - 2, Widgets.Card.ART_HEIGHT, pageHost::repaint);
    }

    private Widgets.Card packCard(HomeModel.Pack p) {
        Resolver.Resolution r = model.resolution(p.key());
        return new Widgets.Card(collage(p.mods()), p.name(), p.source() + "   ·   " + HomeModel.count(p.mods().size()),
            colorOf(r), model.shortStatus(r), "Start a new game with this pack",
            () -> detail.openPack(p), moddedAvailable ? () -> flow.launchPack(p) : null);
    }

    private Widgets.Card saveCard(Discovery.Save s) {
        HomeModel.Row row = HomeModel.Row.of(s);
        Resolver.Resolution r = model.resolution(row.key());
        Icon art = s.thumb() != null
            ? ModImages.picture(s.thumb(), Widgets.Card.WIDTH - 2, Widgets.Card.ART_HEIGHT, ModImages.Fit.COVER, 0,
                collage(s.mods() != null ? s.mods() : List.of()), pageHost::repaint)
            : collage(s.mods() != null ? s.mods() : List.of());
        return new Widgets.Card(art, s.name(), s.mode() + "   ·   " + WHEN.format(s.lastPlayed()), colorOf(row, r),
            HomeModel.isVanilla(row) ? "vanilla" : model.shortStatus(r), HomeModel.primaryLabel(row), () -> detail.openSave(s),
            model.primaryEnabled(row, r, moddedAvailable) ? () -> flow.primaryAction(row) : null);
    }

    private Widgets.Card serverCard(Discovery.HostedServer h) {
        HomeModel.Row row = HomeModel.Row.of(h);
        Resolver.Resolution r = model.resolution(row.key());
        String sub = (h.config().map() != null ? h.config().map() + "   ·   " : "")
            + (h.lastPlayed() != null ? WHEN.format(h.lastPlayed()) : "never played");
        return new Widgets.Card(collage(h.config().mods()), h.name(), sub, colorOf(row, r), model.shortStatus(r),
            "Host this server (modded)", () -> detail.openServer(h),
            model.primaryEnabled(row, r, moddedAvailable) ? () -> flow.primaryAction(row) : null);
    }

    void openPack(HomeModel.Pack p) {
        detail.openPack(p);
    }

    void openSave(Discovery.Save s) {
        detail.openSave(s);
    }

    void openServer(Discovery.HostedServer h) {
        detail.openServer(h);
    }

    // ---- continue card ---------------------------------------------------------------------------------------------

    private void updateContinueCard() {
        if (model.found() == null) return;
        HomeModel.ContinueTarget target = model.continueTarget(ctx.sessionsDir());
        for (var l : continueCard.getActionListeners()) continueCard.removeActionListener(l);
        if (target == null) {
            continueCard.show("Nothing to continue yet", "Pick a mod pack for a new game, or play vanilla.", Theme.FAINT, false);
            return;
        }
        HomeModel.Row t = target.row();
        Resolver.Resolution r = model.resolution(t.key());
        String name = t.save() != null ? t.save().name() + "  ·  " + t.save().mode() : "Host " + t.server().name();
        List<String> mods = t.mods();
        // a modded save can't start while Play modded is off (primaryAction does nothing then): show it as such
        boolean canStart = moddedAvailable || HomeModel.isVanilla(t);
        continueCard.show(name, HomeModel.count(mods == null ? 0 : mods.size()) + "   ·   " + target.why() + "   ·   "
            + (canStart ? model.statusWord(t, r) : "Play modded is off"), colorOf(t, r), canStart);
        continueCard.addActionListener(e -> flow.primaryAction(t));
    }

    // ---- presentation helpers --------------------------------------------------------------------------------------

    private static Color colorOf(Resolver.Severity w) {
        return w == null ? Theme.MOSS : w == Resolver.Severity.ERROR ? Theme.BLOOD : Theme.HAZARD;
    }

    static Color colorOf(HomeModel.Row row, Resolver.Resolution r) {
        if (HomeModel.isVanilla(row)) return Theme.FAINT;
        return colorOf(r);
    }

    static Color colorOf(Resolver.Resolution r) {
        if (r == null) return Theme.FAINT;
        return colorOf(r.worst());
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---- UI preview ------------------------------------------------------------------------------------------------

    /** For the UI preview: builds and loads on this thread. */
    JComponent preview(String moddedProblem, boolean moddedAvailable) {
        this.moddedAvailable = moddedAvailable;
        JComponent root = content(moddedProblem);
        String error = model.loadNow(() -> {});
        applyLoaded(error);
        return root;
    }

    List<HomeModel.Pack> previewPacks() {
        return model.packs();
    }

    Discovery.Result previewFound() {
        return model.found();
    }

    ModBrowser previewDetailBrowser() {
        return detail.browser();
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
