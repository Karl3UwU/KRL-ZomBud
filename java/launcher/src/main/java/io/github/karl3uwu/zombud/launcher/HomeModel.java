package io.github.karl3uwu.zombud.launcher;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.Resolver;
import io.github.karl3uwu.zombud.core.SteamLibraries;

/**
 * What the home screen shows, without any Swing: the discovery result (saves, hosted servers, the game's presets and
 * mod list), the mod catalog, the mod packs and a resolution for each save, server and pack. {@link #loadNow} runs in
 * the background; the window reads the fields from the EDT, so they are volatile and replaced as a whole.
 */
final class HomeModel {
    /** A save or a hosted server (exactly one is set). */
    record Row(Discovery.Save save, Discovery.HostedServer server) {
        static Row of(Discovery.Save save) {
            return new Row(save, null);
        }

        static Row of(Discovery.HostedServer server) {
            return new Row(null, server);
        }

        String key() {
            return save != null ? "save:" + save.key() : "server:" + server.name();
        }

        /** The mod ids of the save or the server; null for a save without mods.txt. */
        List<String> mods() {
            return save != null ? save.mods() : server.config().mods();
        }
    }

    /** A mod pack: a preset from the game's Mods screen, a launcher mod set or the game's current mod list. */
    record Pack(String name, String source, List<String> mods) {
        String key() {
            return "pack:" + source + ":" + name;
        }
    }

    static final String FROM_GAME_PRESET = "In-game preset", FROM_KRL = "KRL mod set", FROM_GAME_LIST = "Game's mod list";

    /** The save or server the Continue card starts, and why it was picked. */
    record ContinueTarget(Row row, String why) {}

    private final Path userRoot, krlDir, gameDir, approvalsFile;
    private final List<Path> extraSteamRoots;
    private final Supplier<String> gameBuild, loaderVersion;
    private final LauncherLog log;

    private volatile Discovery.Result found;
    private volatile ModCatalog catalog;
    private volatile Map<String, Resolver.Resolution> resolutions = new ConcurrentHashMap<>();
    private volatile String loadError;

    HomeModel(Path userRoot, Path krlDir, Path gameDir, List<Path> extraSteamRoots, Supplier<String> gameBuild,
              Supplier<String> loaderVersion, Path approvalsFile, LauncherLog log) {
        this.userRoot = userRoot;
        this.krlDir = krlDir;
        this.gameDir = gameDir;
        this.extraSteamRoots = extraSteamRoots;
        this.gameBuild = gameBuild;
        this.loaderVersion = loaderVersion;
        this.approvalsFile = approvalsFile;
        this.log = log;
    }

    static HomeModel of(HomeWindow.Context ctx) {
        return new HomeModel(ctx.userRoot(), ctx.krlDir(), ctx.command().gameDir(), ctx.extraSteamRoots(), ctx.gameBuild(),
            ctx.loaderVersion(), ctx.approvalsFile(), ctx.log());
    }

    Discovery.Result found() {
        return found;
    }

    ModCatalog catalog() {
        return catalog;
    }

    /** True once {@link #loadNow} failed: Play modded then uses the game's own mod list. */
    boolean loadFailed() {
        return loadError != null;
    }

    // ---- loading ---------------------------------------------------------------------------------------------------

    /** Discovery and the mod scan. {@code savesFound} runs once the saves are known. Returns an error, or null. */
    String loadNow(Runnable savesFound) {
        long t0 = System.nanoTime();
        try {
            found = Discovery.scan(userRoot);
            savesFound.run();
            var libs = SteamLibraries.find(gameDir, extraSteamRoots);
            catalog = ModCatalog.load(userRoot, krlDir, libs, gameBuild.get(), loaderVersion.get(), approvalsFile);
            resolveAll();
            Discovery.Result f = found;
            log.log("home: " + f.saves().size() + " saves, " + f.servers().size() + " servers, "
                + f.presets().presets().size() + " game presets, " + catalog.installed().size() + " mods ("
                + libs.size() + " Steam libraries) in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            return null;
        } catch (Throwable t) {
            log.log("home: discovery failed: " + t);
            loadError = t.toString();
            return loadError;
        }
    }

    /** Saves and servers again (after a save's mods.txt changed), then every resolution. */
    void rescan() {
        found = Discovery.scan(userRoot);
        resolveAll();
    }

    /** A resolution for every save with mods, every hosted server and every pack (needs the catalog). */
    void resolveAll() {
        ModCatalog c = catalog;
        Discovery.Result f = found;
        Map<String, Resolver.Resolution> out = new ConcurrentHashMap<>();
        for (Discovery.Save s : f.saves()) if (s.mods() != null) out.put(Row.of(s).key(), c.resolve(s.mods()));
        for (Discovery.HostedServer h : f.servers()) out.put(Row.of(h).key(), c.resolve(h.config().mods()));
        for (Pack p : packs()) out.put(p.key(), c.resolve(p.mods()));
        resolutions = out;
    }

    Resolver.Resolution resolution(String key) {
        return resolutions.get(key);
    }

    /** A pack's resolution, resolving it now if it's missing (may hash jars: not on the EDT). Null without catalog. */
    Resolver.Resolution resolvePack(Pack p) {
        ModCatalog c = catalog;
        return resolutions.computeIfAbsent(p.key(), k -> c != null ? c.resolve(p.mods()) : null);
    }

    // ---- what's known ----------------------------------------------------------------------------------------------

    List<Pack> packs() {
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

    Set<String> favorites() {
        Discovery.Result f = found;
        return f != null ? f.presets().favorites() : Set.of();
    }

    /** Display name -> id of installed mods, for crash reports (empty until the scan finished). */
    Map<String, String> modNames() {
        Map<String, String> out = new HashMap<>();
        ModCatalog c = catalog;
        if (c != null) for (InstalledMod m : c.installed().values()) out.putIfAbsent(m.displayName(), m.id());
        return out;
    }

    /** Installed mods for these ids (null where not installed or not scanned yet). */
    List<InstalledMod> modsOf(List<String> ids) {
        ModCatalog c = catalog;
        List<InstalledMod> out = new ArrayList<>();
        for (String id : ids) out.add(c != null ? c.installed().get(id) : null);
        return out;
    }

    /**
     * The Continue card's target: the save or hosted server of the last KRL session, else the game's latest save.
     * Null when discovery hasn't finished or there is nothing to continue.
     */
    ContinueTarget continueTarget(Path sessionsDir) {
        Discovery.Result f = found;
        if (f == null) return null;
        Row target = null;
        String why = null;
        try {
            List<String> ids = SessionWriter.ids(sessionsDir);
            if (!ids.isEmpty()) {
                LaunchRequest last = SessionWriter.readRequest(sessionsDir.resolve(ids.get(ids.size() - 1) + ".json"));
                if (last.intent().kind() == LaunchRequest.IntentKind.CONTINUE && f.save(last.intent().target()) != null) {
                    target = Row.of(f.save(last.intent().target()));
                } else if (last.intent().kind() == LaunchRequest.IntentKind.HOST && f.server(last.intent().target()) != null) {
                    target = Row.of(f.server(last.intent().target()));
                }
                why = "your last KRL session";
            }
        } catch (Exception ignored) {
            // fall back to the game's latest save
        }
        if (target == null && f.latestSave() != null && f.save(f.latestSave()) != null) {
            target = Row.of(f.save(f.latestSave()));
            why = "the game's latest save";
        }
        return target == null ? null : new ContinueTarget(target, why);
    }

    /** Mods= entries whose Workshop item isn't in WorkshopItems= (players joining would miss them). */
    List<String> workshopMismatch(Discovery.HostedServer h) {
        List<String> out = new ArrayList<>();
        ModCatalog c = catalog;
        if (c == null) return out;
        for (String id : h.config().mods()) {
            InstalledMod m = c.installed().get(id);
            if (m != null && m.workshopId() != null && !h.config().workshopItems().contains(m.workshopId())) {
                out.add("⚠ " + m.displayName() + ": its Workshop item " + m.workshopId() + " is not in WorkshopItems=.");
            }
        }
        return out;
    }

    // ---- launch rules and status words -----------------------------------------------------------------------------

    static boolean hasMods(Row row) {
        return row.save() != null ? row.save().mods() != null && !row.save().mods().isEmpty() : !row.server().config().mods().isEmpty();
    }

    /** A save without mods is vanilla: the player loads it in the game. */
    static boolean isVanilla(Row row) {
        return row.save() != null && !hasMods(row);
    }

    static String primaryLabel(Row row) {
        if (row.server() != null) return "Host (modded)";
        return hasMods(row) ? "Continue (modded)" : "Continue (vanilla)";
    }

    boolean primaryEnabled(Row row, Resolver.Resolution r, boolean moddedAvailable) {
        if (isVanilla(row)) return true;
        return moddedAvailable && (catalog == null || (r != null && r.launchable()));
    }

    String statusWord(Row row, Resolver.Resolution r) {
        if (isVanilla(row)) return "vanilla (no mods)";
        return statusWord(r);
    }

    String statusWord(Resolver.Resolution r) {
        if (r == null) return catalog == null ? "checking mods..." : "unknown";
        Resolver.Severity w = r.worst();
        if (w == null) return "ready";
        long n = r.problems().size();
        return (w == Resolver.Severity.ERROR ? "can't launch: " : "warnings: ") + n + (n == 1 ? " problem" : " problems");
    }

    /** A card's status: ready, warnings or can't launch (the counts are on the detail page). */
    String shortStatus(Resolver.Resolution r) {
        if (r == null) return catalog == null ? "checking..." : "unknown";
        Resolver.Severity w = r.worst();
        if (w == null) return "ready";
        long n = r.problems().stream().filter(p -> p.severity() == w).count();
        return w == Resolver.Severity.ERROR ? "can't launch" : n + (n == 1 ? " warning" : " warnings");
    }

    static String count(int n) {
        return n + (n == 1 ? " mod" : " mods");
    }
}
