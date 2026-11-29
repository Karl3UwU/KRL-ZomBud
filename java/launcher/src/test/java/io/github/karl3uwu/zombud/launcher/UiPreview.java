package io.github.karl3uwu.zombud.launcher;

import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * Dev tool, not a test. Paints the launcher's screens into PNG files without a window (headless only), to check the
 * look: {@code ./gradlew :launcher:uiPreview}, output in {@code launcher/build/ui-preview/}. With
 * {@code -PpreviewUserDir=<Zomboid dir> -PpreviewGameDir=<game dir>} it shows real saves and mods; those are only
 * read, the mod caches go to a temp folder.
 */
public final class UiPreview {
    private UiPreview() {}

    public static void main(String[] args) throws Exception {
        if (!GraphicsEnvironment.isHeadless()) throw new IllegalStateException("run headless (-Djava.awt.headless=true)");
        if (!Theme.install()) throw new IllegalStateException("FlatLaf didn't install; the previews would show the system look");
        Path out = Path.of(args[1]);
        Files.createDirectories(out);
        Path tmp = Files.createTempDirectory("krl-ui-preview");
        Path userRoot = arg(args, 2) != null ? Path.of(arg(args, 2)) : Files.createDirectories(tmp.resolve("Zomboid"));
        Path gameDir = arg(args, 3) != null ? Path.of(arg(args, 3)) : Files.createDirectories(tmp.resolve("game"));

        // home screen, real (or empty) data; the KRL folder is a temp copy so nothing is written to the real one
        Path krl = Files.createDirectories(tmp.resolve("KRL"));
        HomeWindow.Context ctx = new HomeWindow.Context(
            LaunchCommand.parse(new String[] {"--", gameDir.resolve("ProjectZomboid64.exe").toString()}),
            userRoot, krl, userRoot.resolve("KRL").resolve("sessions"), new LauncherLog(krl.resolve("launcher.log")),
            () -> "42.22.2", () -> "0.1.0-alpha", List.of(), krl.resolve("mod_approvals.json"), null);
        HomeWindow home = new HomeWindow(ctx);
        JComponent[] root = new JComponent[1];
        int w = 1200, h = 780;
        SwingUtilities.invokeAndWait(() -> root[0] = home.preview("", true));
        render(root[0], w, h, out.resolve("home.png"), null);

        // mod packs, the first card under the mouse
        SwingUtilities.invokeAndWait(() -> {
            home.showPage(HomeWindow.PACKS);
            home.previewHoverFirstCard(HomeWindow.PACKS);
        });
        render(root[0], w, h, out.resolve("packs.png"), null);

        // one pack opened, a well-documented mod selected (description and posters), a row under the mouse
        SwingUtilities.invokeAndWait(() -> {
            List<HomeModel.Pack> packs = home.previewPacks();
            HomeModel.Pack pack = packs.stream().filter(p -> p.source().equals(HomeModel.FROM_GAME_PRESET)).findFirst()
                .orElse(packs.isEmpty() ? null : packs.get(0));
            if (pack != null) home.openPack(pack);
            selectRichMod(home.previewDetailBrowser());
        });
        render(root[0], w, h, out.resolve("pack-detail.png"), null);

        SwingUtilities.invokeAndWait(() -> home.showPage(HomeWindow.SAVES));
        render(root[0], w, h, out.resolve("saves.png"), null);

        SwingUtilities.invokeAndWait(() -> {
            var saves = home.previewFound().saves();
            saves.stream().filter(s -> s.mods() != null && !s.mods().isEmpty()).findFirst().ifPresent(home::openSave);
        });
        render(root[0], w, h, out.resolve("save-detail.png"), null);

        SwingUtilities.invokeAndWait(() -> {
            home.showPage(HomeWindow.MODS);
            selectRichMod(home.previewLibrary());
        });
        render(root[0], w, h, out.resolve("mods.png"), null);

        // settings (its config.json is the temp KRL folder's, next to the temp approvals file)
        SwingUtilities.invokeAndWait(() -> home.showPage(HomeWindow.SETTINGS));
        render(root[0], w, h, out.resolve("settings.png"), null);

        HomeWindow off = new HomeWindow(ctx);
        SwingUtilities.invokeAndWait(() -> root[0] = off.preview("KRLZomBud.jar was not found next to the launcher", false));
        render(root[0], w, h, out.resolve("home-modded-off.png"), null);

        // the mod picker, real mods, the game's own list chosen, a mod selected
        var libs = io.github.karl3uwu.zombud.core.SteamLibraries.find(gameDir, List.of());
        ModCatalog catalog = ModCatalog.load(userRoot, krl, libs, "42.22.2", "0.1.0-alpha", krl.resolve("mod_approvals.json"));
        Discovery.Result found = Discovery.scan(userRoot);
        List<String> gameList = found.defaultMods();
        ModPicker.View[] picker = new ModPicker.View[1];
        SwingUtilities.invokeAndWait(() -> picker[0] = ModPicker.view(catalog, gameList, gameList, found.presets(),
            found.presets().favorites()));
        render(picker[0].root(), 1100, 680, out.resolve("mod-picker.png"), null);

        // the crash dialog: with a likely cause and the Safe Mode hint, and with nothing singled out
        LaunchRequest req = new LaunchRequest(List.of(new LaunchRequest.SessionMod("RealLimbs", null, tmp, List.of())),
            new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, "Apocalypse/2026-11-27_19-43-52"), false, false,
            List.of(), "Apocalypse/2026-11-27_19-43-52");
        SessionWriter.Info info = new SessionWriter.Info("20261129-043009585-3a499196", java.time.Instant.now(), "42.22.2",
            "0.1.0-alpha", tmp.resolve("x.stage"), tmp, req);
        CrashDialog crash = new CrashDialog("player", tmp);
        CrashAnalyzer.Outcome cause = new CrashAnalyzer.Outcome(false, 1, "mods-loaded",
            List.of("required patch failed: RealLimbs.Patch_IsoZombie (target method not found)"), Path.of("hs_err_pid4242.log"),
            "RealLimbs", "its classes are in the crash's stack trace",
            List.of("java.lang.NoSuchFieldError: ragdoll at com.example.reallimbs.Patch_IsoZombie.onEnter(Patch_IsoZombie.java:42)"));
        CrashAnalyzer.Outcome unknown = new CrashAnalyzer.Outcome(false, -1, "in-game", List.of(), null, null, null, List.of());
        CrashDialog.View[] cv = new CrashDialog.View[1];
        SwingUtilities.invokeAndWait(() -> cv[0] = crash.view(cause, info, true, p -> {}, () -> {}));
        java.awt.Dimension cs = cv[0].root().getPreferredSize();
        render(cv[0].root(), Math.max(cs.width, 680), cs.height, out.resolve("crash.png"), null);
        SwingUtilities.invokeAndWait(() -> cv[0] = crash.view(unknown, info, false, p -> {}, () -> {}));
        cs = cv[0].root().getPreferredSize();
        render(cv[0].root(), Math.max(cs.width, 680), cs.height, out.resolve("crash-unknown.png"), null);

        // the approval prompt: an ordinary jar, one whose signature couldn't be checked, one with an INVALID signature,
        // and one hard-blocked by the setting
        java.util.function.BiFunction<String, io.github.karl3uwu.zombud.core.Resolver.SigInfo, io.github.karl3uwu.zombud.core.Resolver.Jar> jar =
            (f, sig) -> new io.github.karl3uwu.zombud.core.Resolver.Jar(tmp.resolve(f), Integer.toHexString(f.hashCode()).repeat(8), "p", null, sig);
        ApprovalPrompt prompt = ApprovalPrompt.of(List.of(
            new ApprovalPrompt.Row(jar.apply("BetterFPS.jar", io.github.karl3uwu.zombud.core.Resolver.SigInfo.NOT_CHECKED), "Better FPS", false, false, ""),
            new ApprovalPrompt.Row(jar.apply("RealLimbs.jar", null), "Real Limbs", false, false,
                JarSignatures.NOT_VERIFIED_OFFLINE + ": Could not load the author's key from Steam: Could not load Steam profile (HTTP 429)."),
            new ApprovalPrompt.Row(jar.apply("Tampered.jar", null), "Tampered Mod", true, false,
                "Invalid signature.\nInvalid signature — JAR may have been tampered with.")),
            List.of(new ApprovalPrompt.Row(null, "Hard Blocked", true, true, "")));
        Object[] options = {"Allow", "Don't allow", "Cancel"};
        JOptionPane approval = new JOptionPane(LaunchFlow.approvalPanel(prompt, new java.util.LinkedHashMap<>()),
            JOptionPane.WARNING_MESSAGE, JOptionPane.DEFAULT_OPTION, null, options, options[2]);
        java.awt.Dimension size = approval.getPreferredSize();
        render(approval, size.width, size.height, out.resolve("approval.png"), null);

        ImageIO.write(Theme.logo(256), "png", out.resolve("logo-256.png").toFile());
        // every icon size, on a dark and a light strip (taskbars come in both)
        int[] sizes = {16, 20, 24, 32, 48, 64, 128};
        BufferedImage strip = new BufferedImage(420, 2 * 150, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = strip.createGraphics();
        java.awt.Color[] backs = {Theme.SURFACE, new java.awt.Color(0xF3F3F3)};
        for (int row = 0; row < 2; row++) {
            g.setColor(backs[row]);
            g.fillRect(0, row * 150, 420, 150);
            int x = 10;
            for (int s : sizes) {
                g.drawImage(Theme.logo(s), x, row * 150 + 75 - s / 2, null);
                x += s + 12;
            }
        }
        g.dispose();
        ImageIO.write(strip, "png", out.resolve("logos.png").toFile());
        System.out.println("wrote previews to " + out);
        System.exit(0); // Swing's threads
    }

    /** Selects the first mod with a description and a poster (else the first), and hovers the row under it. */
    private static void selectRichMod(ModBrowser b) {
        var list = b.modList();
        int pick = 0;
        for (int i = 0; i < list.getModel().getSize(); i++) {
            var it = list.getModel().getElementAt(i);
            if (it.mod() != null && it.mod().info().description() != null && !it.mod().posterFiles().isEmpty()) {
                pick = i;
                break;
            }
        }
        if (list.getModel().getSize() > 0) {
            list.setSelectedIndex(pick);
            Widgets.setHoveredRow(list, pick + 1);
        }
    }

    private static String arg(String[] args, int i) {
        return args.length > i && !args[i].isBlank() ? args[i] : null;
    }

    /** Lays the component out at w x h (no window) and paints it at 1x into a PNG (twice: icons load on the first). */
    static void render(JComponent c, int w, int h, Path file, Runnable afterLayout) throws Exception {
        paint(c, w, h, file, afterLayout);
        ModImages.awaitIdle(20_000);
        paint(c, w, h, file, afterLayout);
    }

    private static void paint(JComponent c, int w, int h, Path file, Runnable afterLayout) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            c.setSize(w, h);
            layout(c);
            layout(c); // wrapping text needs its parent's width from the first pass
            if (afterLayout != null) {
                afterLayout.run();
                layout(c);
            }
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            Theme.antialias(g);
            c.printAll(g);
            g.dispose();
            try {
                ImageIO.write(img, "png", file.toFile());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static void layout(Component c) {
        if (c instanceof Container k) {
            k.doLayout();
            for (Component child : k.getComponents()) layout(child);
        }
    }
}
