package io.github.karl3uwu.zombud.launcher;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.SecondaryLoop;
import java.awt.Toolkit;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import io.github.karl3uwu.zombud.core.InvalidSignatureText;

import io.github.karl3uwu.zombud.core.ModListFile;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * What the home screen's buttons do: continue a save or host a server, play a pack, pick mods for a new game or a
 * join, and take a mod out of a save. Every launch goes through {@link #prepare}: resolve, refuse on errors, check
 * the Java jars' signatures (off the EDT), ask for the Java mods' approval. Runs on the EDT (it shows dialogs); a
 * launch ends in {@code finish}.
 */
final class LaunchFlow {
    private final HomeModel model;
    private final boolean moddedAvailable;
    private final Supplier<Component> parent;
    private final Consumer<Launcher.Plan> finish;
    private final LauncherLog log;
    /** After a save's mods.txt changed and the saves were read again: the save as it is now (null if gone). */
    private final Consumer<Discovery.Save> saveChanged;

    LaunchFlow(HomeModel model, boolean moddedAvailable, Supplier<Component> parent, Consumer<Launcher.Plan> finish,
               LauncherLog log, Consumer<Discovery.Save> saveChanged) {
        this.model = model;
        this.moddedAvailable = moddedAvailable;
        this.parent = parent;
        this.finish = finish;
        this.log = log;
        this.saveChanged = saveChanged;
    }

    /** The Continue / Host button of a save or a server. */
    void primaryAction(HomeModel.Row row) {
        if (row == null) return;
        if (HomeModel.isVanilla(row)) { // a save without mods: vanilla, the player loads it
            finish.accept(Launcher.Plan.VANILLA);
            return;
        }
        if (!moddedAvailable) return;
        if (model.catalog() == null) {
            JOptionPane.showMessageDialog(parent.get(), "Still checking your mods, one moment.");
            return;
        }
        List<String> ids = row.mods();
        LaunchRequest.Intent intent = row.save() != null
            ? new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, row.save().key())
            : new LaunchRequest.Intent(LaunchRequest.IntentKind.HOST, row.server().name());
        String label = row.save() != null ? row.save().key() : "host " + row.server().name();
        LaunchRequest req = prepare(ids, intent, label, List.of());
        if (req != null) finish.accept(Launcher.Plan.modded(req));
    }

    /** A new game with a pack's mods, straight away (remembered as the last used set). */
    void launchPack(HomeModel.Pack p) {
        if (!moddedAvailable) return;
        if (model.catalog() == null) {
            JOptionPane.showMessageDialog(parent.get(), "Still checking your mods, one moment.");
            return;
        }
        rememberLast(p.mods());
        LaunchRequest req = prepare(p.mods(), LaunchRequest.Intent.NEW, "pack " + p.name(), List.of());
        if (req != null) finish.accept(Launcher.Plan.modded(req));
    }

    private void rememberLast(List<String> ids) {
        try {
            model.catalog().saveModSet(ModCatalog.LAST_SET, ids);
        } catch (Exception ignored) {
            // not remembered
        }
    }

    /** Resolve, check signatures, ask for approvals, refuse on errors. Null = don't launch. */
    LaunchRequest prepare(List<String> ids, LaunchRequest.Intent intent, String label, List<String> extraArgs) {
        ModCatalog catalog = model.catalog();
        Resolver.Resolution r = catalog.resolve(ids);
        if (!r.launchable()) {
            StringBuilder sb = new StringBuilder("This mod list can't be launched yet:\n\n");
            for (Resolver.Problem p : r.problems()) if (p.severity() == Resolver.Severity.ERROR) sb.append("• ").append(p.message()).append("\n");
            JOptionPane.showMessageDialog(parent.get(), sb.toString(), "KRL ZomBud", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        // .zbs signatures (the same check the agent makes in the game): may fetch an author's key from Steam
        Resolver.Resolution unchecked = r;
        offEdt(parent.get(), () -> catalog.verifySignatures(unchecked));
        r = catalog.resolve(ids);
        ApprovalPrompt prompt = ApprovalPrompt.of(r);
        if (!prompt.isEmpty()) {
            ApprovalPrompt.Outcome outcome = ask(prompt);
            if (outcome == null) return null;
            try {
                catalog.apply(r, outcome);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(parent.get(), "Couldn't save your choice: " + e.getMessage()
                    + "\nThe game starts without those mods' Java part.", "KRL ZomBud", JOptionPane.WARNING_MESSAGE);
            }
            r = catalog.resolve(ids);
        }
        return ModCatalog.request(r, intent, label, extraArgs);
    }

    /**
     * Runs {@code work} on a background thread while the EDT keeps painting (a secondary event loop), then returns.
     * Off the EDT (tests) it just runs it.
     */
    static void offEdt(Component busy, Runnable work) {
        if (!SwingUtilities.isEventDispatchThread()) {
            work.run();
            return;
        }
        SecondaryLoop loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
        Cursor before = busy != null ? busy.getCursor() : null;
        if (busy != null) busy.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                // a jar whose check failed stays "not checked": the agent checks it again in the game
            } finally {
                // posted to the EDT, so it can only run once the loop below has been entered
                SwingUtilities.invokeLater(loop::exit);
            }
        }, "krl-signature-check");
        t.setDaemon(true);
        t.start();
        loop.enter();
        if (busy != null) busy.setCursor(before);
    }

    /** Shows the prompt until it is answered; null = cancel. A "load anyway as unsigned" needs a second yes. */
    private ApprovalPrompt.Outcome ask(ApprovalPrompt prompt) {
        boolean onlyBlocked = prompt.rows().isEmpty();
        while (true) {
            Map<Resolver.Jar, JCheckBox> boxes = new LinkedHashMap<>();
            JComponent panel = approvalPanel(prompt, boxes);
            Object[] options = onlyBlocked ? new Object[] {"Continue", "Cancel"} : new Object[] {"Allow", "Don't allow", "Cancel"};
            int choice = JOptionPane.showOptionDialog(parent.get(), panel, "Allow Java mods?", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[options.length - 1]);
            ApprovalPrompt.Choice c = choice == 0 ? ApprovalPrompt.Choice.ALLOW
                : choice == 1 && !onlyBlocked ? ApprovalPrompt.Choice.DENY : ApprovalPrompt.Choice.CANCEL;
            if (c == ApprovalPrompt.Choice.CANCEL) return null;
            Set<Resolver.Jar> ticked = new LinkedHashSet<>();
            boxes.forEach((jar, box) -> {
                if (box.isSelected()) ticked.add(jar);
            });
            boolean confirmed = false;
            if (ApprovalPrompt.needsConfirmation(c, ticked)) {
                Object[] second = {InvalidSignatureText.LOAD_ANYWAY, "Go back"};
                int k = JOptionPane.showOptionDialog(parent.get(), InvalidSignatureText.confirmLoad(ticked.size()),
                    "KRL ZomBud — " + InvalidSignatureText.HEADING, JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE,
                    null, second, second[1]);
                if (k != 0) continue; // back to the prompt
                confirmed = true;
            }
            return prompt.decide(c, ticked, confirmed);
        }
    }

    /**
     * The prompt's body: why it asks, one line per jar, and for a jar whose signature is invalid a red
     * "Load anyway as unsigned" box (not ticked). The boxes are put in {@code boxes}, keyed by jar.
     */
    static JComponent approvalPanel(ApprovalPrompt prompt, Map<Resolver.Jar, JCheckBox> boxes) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.add(left(new JLabel(prompt.intro())));
        for (ApprovalPrompt.Row row : prompt.rows()) {
            p.add(Box.createVerticalStrut(8));
            p.add(left(new JLabel(ApprovalPrompt.rowLabel(row))));
            if (row.invalid()) {
                JCheckBox box = new JCheckBox(InvalidSignatureText.LOAD_ANYWAY, false);
                box.setForeground(Theme.BLOOD);
                box.setOpaque(false);
                box.setToolTipText("<html><div style='width:360px'>" + HomeWindow.esc(InvalidSignatureText.WARNING) + "</div></html>");
                box.setBorder(BorderFactory.createEmptyBorder(2, 18, 0, 0));
                boxes.put(row.jar(), box);
                p.add(left(box));
            }
        }
        for (ApprovalPrompt.Row row : prompt.blocked()) {
            p.add(Box.createVerticalStrut(8));
            p.add(left(new JLabel(ApprovalPrompt.rowLabel(row))));
        }
        p.add(Box.createVerticalStrut(10));
        p.add(left(new JLabel("<html><div style='width:480px'><span style='color:" + Theme.hex(Theme.MUTED) + "'>Signatures "
            + "were checked just now; the game checks every jar again when it starts.</span></div></html>")));
        return p;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    /** The mod picker, then launch: a new game, or joining {@code joinAddress}. {@code start} null = last used set. */
    void playModdedNew(String joinAddress, List<String> start, String title) {
        ModCatalog catalog = model.catalog();
        Discovery.Result found = model.found();
        if (catalog == null) {
            if (found == null || model.loadFailed()) { // discovery failed: step-1 behaviour
                finish.accept(Launcher.Plan.modded(LaunchRequest.gameList()));
            } else {
                JOptionPane.showMessageDialog(parent.get(), "Still checking your mods, one moment.");
            }
            return;
        }
        if (start == null) start = catalog.loadModSet(ModCatalog.LAST_SET);
        if (start == null) start = found != null ? found.defaultMods() : List.of();
        List<String> ids = ModPicker.pick(parent.get(), catalog, start, found != null ? found.defaultMods() : List.of(),
            found != null ? found.presets() : ModPresets.Result.EMPTY, model.favorites(),
            title != null ? title : joinAddress == null ? "Play modded: pick mods for a new game" : "Mods for joining " + joinAddress);
        if (ids == null) return;
        rememberLast(ids);
        LaunchRequest req = joinAddress == null
            ? prepare(ids, LaunchRequest.Intent.NEW, "new game", List.of())
            : prepare(ids, new LaunchRequest.Intent(LaunchRequest.IntentKind.JOIN, joinAddress), "join " + joinAddress,
                List.of("+connect", joinAddress));
        if (req != null) finish.accept(Launcher.Plan.modded(req));
    }

    void joinServer() {
        String addr = JOptionPane.showInputDialog(parent.get(), "Server address (host:port, port 16261 if left out):", "Join server",
            JOptionPane.QUESTION_MESSAGE);
        if (addr == null || addr.isBlank()) return;
        addr = addr.trim();
        if (!addr.matches("[\\w.\\-\\[\\]:]+")) {
            JOptionPane.showMessageDialog(parent.get(), "That doesn't look like an address: " + addr);
            return;
        }
        if (!addr.contains(":") || addr.endsWith("]")) addr = addr + ":16261";
        playModdedNew(addr, null, null);
    }

    /** Takes one mod out of a save's mods.txt after a warning; the file work and the rescan run in the background. */
    void removeFromSave(Discovery.Save save, Resolver.Entry entry) {
        if (entry == null || !save.mods().contains(entry.id())) {
            JOptionPane.showMessageDialog(parent.get(), "Select a mod of this save in the list first.");
            return;
        }
        int ok = JOptionPane.showConfirmDialog(parent.get(), "Remove " + entry.id() + " from " + save.name() + "?\n\n"
                + "Some mods can't be removed from an existing save safely (items, buildings or vehicles they added may\n"
                + "break). The save's mods.txt is backed up as mods.txt.krl-bak first.",
            "Remove mod from save", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        new SwingWorker<Discovery.Save, Void>() {
            @Override
            protected Discovery.Save doInBackground() throws Exception {
                Path f = save.dir().resolve("mods.txt");
                // Guarded: refuses to write unless the result is exactly the old list minus this one id.
                ModListFile.removeMod(f, entry.id());
                log.log("removed " + entry.id() + " from " + save.key() + " (backup mods.txt.krl-bak)");
                model.rescan();
                return model.found().save(save.key());
            }

            @Override
            protected void done() {
                Discovery.Save fresh;
                try {
                    fresh = get();
                } catch (Exception e) {
                    Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
                    JOptionPane.showMessageDialog(parent.get(), "Couldn't change mods.txt: " + cause.getMessage());
                    return;
                }
                saveChanged.accept(fresh);
            }
        }.execute();
    }
}
