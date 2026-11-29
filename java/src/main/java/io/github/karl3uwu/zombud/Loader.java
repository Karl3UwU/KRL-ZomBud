package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.ModFlags.MF_ACTIVE;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.List;

/**
 * Entry points of the loader, kept stable for the agent, the bundled patches and Lua. The work happens in
 * {@link ModApprovals} (policy and approvals), {@link JarLoader} (transform and load a jar), {@link ModListLoader}
 * (the in-game mod list) and {@link PreloadMods}; state lives in {@link LoaderContext}.
 */
public class Loader {
    private Loader() {}

    enum Phase {
        PREMAIN,
        MAIN
    }

    /** {@link JavaModLoadState#reason} of a jar turned off by a failed required patch check. */
    public static final String STATUS_PATCH_FAILED = "PATCH_FAILED";

    /** {@link JavaModLoadState#reason} of a jar that could not be loaded (see the log and the patch report). */
    public static final String STATUS_LOAD_FAILED = "LOAD_FAILED";

    /**
     * Per-modId load/decision snapshot captured at loadMods() time so Lua
     * (and other callers) can display "loaded / blocked" next to each mod in
     * the UI. Keyed by modId; for multi-dir B42 mods the version-dir entry
     * (which typically carries the JAR) overwrites the common-dir one.
     */
    public static record JavaModLoadState (
            String id,
            Path jarPath,
            ModFlags flags,
            String reason,      // "loaded" or a short skip reason
            String sha256,      // JAR sha256, null if no JAR
            Boolean decision    // true = allow, false = deny, null = undecided
    ) {}

    /** Read-only snapshot of the jars active in this run. */
    public static List<JavaModLoadState> getActiveJavaMods() {
        return LoaderContext.current().jarLoadStatus.values().stream()
            .filter(s -> s.flags().has(MF_ACTIVE))
            .toList();
    }

    /** Package-private: mods get the handle only through {@link io.github.karl3uwu.zombud.api.DevAccess}. */
    static Instrumentation getInstrumentation() {
        return LoaderContext.current().instrumentation;
    }

    // ---- agent (premain) -----------------------------------------------------------------------------------

    /** Called from {@link Agent#premain} to load config from disk before any mod loading. */
    static void initConfig() {
        LoaderContext lc = LoaderContext.current();
        lc.config = Config.load();
        lc.configDirty = false;
    }

    // ---- game hooks (Patch_ZomboidFileSystem, Patch_GameWindow) ---------------------------------------------

    public static void maybeReorderMods(List<String> mods) {
        if (LoaderContext.current().session != null && SessionLoader.controlsMods()) {
            return; // the launcher chose the order
        }
        ModListLoader.maybeReorderMods(mods);
    }

    public static void loadMods(List<String> mods) {
        if (SessionLoader.controlsMods()) {
            SessionLoader.onLoadMods(); // jars were loaded at premain; never a second time here
            return;
        }
        ModListLoader.loadMods(mods);
    }

    /** The list {@code ZomboidFileSystem.loadMods(List)} should use: the session's in session mode. */
    public static List<String> modListFor(List<String> gameList) {
        return SessionLoader.modListFor(gameList);
    }

    /** {@code ZomboidFileSystem.loadMods(List)} returned. */
    public static void afterLoadMods() {
        if (LoaderContext.current().sessionRequested) {
            SessionLoader.afterLoadMods();
        }
    }

    public static void onEnterLoadMods(String activeMods) {
        ModListLoader.onEnterLoadMods(activeMods);
    }

    public static void onExitLoadMods(String activeMods) {
        ModListLoader.onExitLoadMods(activeMods);
    }

    // ---- settings (Lua options) ----------------------------------------------------------------------------

    public static void setAutoFixModOrder(boolean value) {
        LoaderContext lc = LoaderContext.current();
        lc.replaceAndSaveConfig(lc.config.withAutoFixModOrder(value));
    }

    public static boolean fixApprovalDialogCursor() {
        return LoaderContext.current().config.fix_approval_dialog_cursor();
    }

    public static void setFixApprovalDialogCursor(boolean value) {
        LoaderContext lc = LoaderContext.current();
        lc.replaceAndSaveConfig(lc.config.withFixApprovalDialogCursor(value));
    }

    public static boolean fixMacOSRetina() {
        return LoaderContext.current().config.fix_macos_retina();
    }

    public static void setFixMacOSRetina(boolean value) {
        LoaderContext lc = LoaderContext.current();
        lc.replaceAndSaveConfig(lc.config.withFixMacOSRetina(value));
    }
}
