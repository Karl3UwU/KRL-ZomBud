package io.github.karl3uwu.zombud.launcher;

import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;

import io.github.karl3uwu.zombud.core.ModListFile;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * What the home screen's buttons do: continue a save or host a server, play a pack, pick mods for a new game or a
 * join, and take a mod out of a save. Every launch goes through {@link #prepare}: resolve, refuse on errors, ask
 * for the Java mods' approval. Runs on the EDT (it shows dialogs); a launch ends in {@code finish}.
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

    /** Resolve, ask for approvals, refuse on errors. Null = don't launch. */
    LaunchRequest prepare(List<String> ids, LaunchRequest.Intent intent, String label, List<String> extraArgs) {
        ModCatalog catalog = model.catalog();
        Resolver.Resolution r = catalog.resolve(ids);
        if (!r.launchable()) {
            StringBuilder sb = new StringBuilder("This mod list can't be launched yet:\n\n");
            for (Resolver.Problem p : r.problems()) if (p.severity() == Resolver.Severity.ERROR) sb.append("• ").append(p.message()).append("\n");
            JOptionPane.showMessageDialog(parent.get(), sb.toString(), "KRL ZomBud", JOptionPane.WARNING_MESSAGE);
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
            int choice = JOptionPane.showOptionDialog(parent.get(), approvalMessage(lines), "Allow Java mods?",
                JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[2]);
            if (choice != 0 && choice != 1) return null;
            try {
                catalog.decide(r, pending, choice == 0);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(parent.get(), "Couldn't save your choice: " + e.getMessage()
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
            sb.append("<span style='color:").append(Theme.hex(Theme.HAZARD)).append("'>●</span>&nbsp; <b>").append(HomeWindow.esc(j[0]))
                .append("</b>&nbsp;&nbsp;<span style='color:").append(Theme.hex(Theme.MUTED)).append("'>")
                .append(HomeWindow.esc(j[1])).append(", sha256 ").append(HomeWindow.esc(j[2])).append("...</span><br>");
        }
        // The launcher can't verify .zbs signatures; the agent does, and in a launcher session it skips a jar whose
        // signature is invalid unless it was explicitly approved as "Load anyway as unsigned" in the game's dialog.
        sb.append("<br><span style='color:").append(Theme.hex(Theme.MUTED)).append("'>Signatures are checked when the game "
            + "starts. A jar whose signature is invalid is not loaded, even if you allow it here.</span>");
        return sb.append("</div></html>").toString();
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
