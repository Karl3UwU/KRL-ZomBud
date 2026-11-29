package io.github.karl3uwu.zombud;
import io.github.karl3uwu.zombud.api.ZomBud;
import io.github.karl3uwu.zombud.core.ModInfo;
import io.github.karl3uwu.zombud.core.ModScanner;
import io.github.karl3uwu.zombud.core.Version;

import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Java part of a mod, as the loader uses it: the jar for this KRL ZomBud version and side, its package name and
 * preload flag. A thin adapter over krl-core's {@link ModInfo} (which owns mod.info parsing) and
 * {@link ModScanner#chooseModInfo} / {@link ModScanner#resolveJar} (which mod.info applies, where the jar is): this
 * class adds the client/server choice, logging and the mod.info path.
 */
record JavaModInfo(
    Path infPath,        // mod.info file path
    Path jarPath,        // JAR file path
    String javaPkgName,  // Package name
    String krlVersionMin, // Minimum KRL ZomBud version required (KRLVersionMin)
    String krlVersionMax, // Maximum KRL ZomBud version required (KRLVersionMax)
    String displayName,  // From {@code name=} in mod.info; may be null
    boolean javaPreload  // From {@code javaPreload=true} in mod.info; both this and MANIFEST.MF KRL-Preload must be set
) {
    /** Project Zomboid Steam app id used in Workshop paths: .../content/108600/<publishedfileid>/... */
    private static final Pattern WORKSHOP_ITEM_ID_IN_PATH = Pattern.compile("/content/" + SteamWorkshop.PZ_APP_ID + "/([0-9]+)/", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORKSHOP_ITEM_ID_IN_TXT  = Pattern.compile("^id=([0-9]+)$");

    /**
     * Extracts Steam Workshop {@code publishedfileid} from mod directory path:
     * {@code .../content/108600/<workshopItemId>/...}
     *
     * @return typed Workshop item id, or {@code null} when not a Workshop-installed mod path.
     */
    WorkshopItemID getWorkshopItemID() {
        return workshopItemIdFromInfPath(infPath);
    }

    static WorkshopItemID workshopItemIdFromInfPath(Path path) {
        WorkshopItemID id = workshopItemIdFromSteamPath(path);
        if (id != null) return id;

        Path p = path.getParent();
        int depth = 4;                     // XXX assume B41 java-mods live in /41 subdir
        while (p != null && depth > 0) {
            p = p.getParent();
            depth--;
        }
        if (p == null || p.getParent() == null) {
            return null;
        }
        Path ws = p.getParent();
        Path wsName = ws.getFileName(); // null when ws is a filesystem root (e.g. "G:\\" or "/")
        if (wsName != null && wsName.toString().equalsIgnoreCase("workshop") && Utils.isSameFile(ws.getParent(), Utils.getCachePath())) {
            return workshopItemIdFromWorkshopTxtIn(p);
        }
        return null;
    }

    /** Extracts the Steam Workshop item ID from any absolute path */
    static WorkshopItemID workshopItemIdFromSteamPath(Path path) {
        if (path == null) return null;

        path = path.toAbsolutePath();
        String p = path.toString().replace('\\', '/');
        Matcher m = WORKSHOP_ITEM_ID_IN_PATH.matcher(p + "/");
        if (m.find()) {
            try {
                return new WorkshopItemID(Long.parseLong(m.group(1)));
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private static WorkshopItemID workshopItemIdFromWorkshopTxtIn(Path dir) {
        Path workshopTxt = dir.resolve("workshop.txt");
        if (!Files.isRegularFile(workshopTxt)) {
            return null;
        }
        try (var reader = new java.io.BufferedReader(new java.io.FileReader(workshopTxt.toFile()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String s = line.trim();
                Matcher m = WORKSHOP_ITEM_ID_IN_TXT.matcher(s);
                if (!m.matches()) {
                    continue;
                }
                try {
                    return new WorkshopItemID(Long.parseLong(m.group(1)));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        return null;
    }

    /**
     * Mods found to be built for ZombieBuddy (by mod.info path) and their display names, in the order seen. Each
     * one is warned about once; {@link ModListLoader} resets this per mod-list load and logs the summary.
     */
    private static final Map<String, String> madeForZombieBuddy = new LinkedHashMap<>();

    private static String versionMismatchMessage(List<ModInfo.JarEntry> candidates, String loaderVersion) {
        StringBuilder sb = new StringBuilder("(requires one of: ");
        for (int i = 0; i < candidates.size(); i++) {
            if (i > 0) sb.append(", ");
            ModInfo.JarEntry c = candidates.get(i);
            sb.append(c.krlMin() != null ? c.krlMin() : "any")
              .append(" to ")
              .append(c.krlMax() != null ? c.krlMax() : "any");
        }
        sb.append("; KRL ZomBud version: ").append(loaderVersion).append(")");
        return sb.toString();
    }

    /** krl-core's parse of one mod.info file (UTF-8 else cp1252, BOM dropped); null when missing or unreadable. */
    static ModInfo readModInfo(Path infPath) {
        if (infPath == null || !Files.isRegularFile(infPath)) return null;
        try {
            return ModInfo.read(infPath);
        } catch (IOException | RuntimeException e) {
            Logger.error("error reading " + infPath + ": " + e);
            return null;
        }
    }

    /**
     * The Java part of {@code info} (read from {@code infPath}) for this loader version and side, with the jar looked
     * up in {@code dir}, else {@code commonDir}; null (with the reason logged) when there is none.
     */
    static JavaModInfo fromCore(ModInfo info, Path infPath, Path dir, Path commonDir, boolean bLogMissingJar,
                                String loaderVersion, boolean isServer) {
        for (String problem : info.problems()) {
            Logger.error("Warning! " + problem + ": " + infPath);
        }
        List<ModInfo.JarEntry> candidates = info.jars();
        if (candidates.isEmpty()) {
            Logger.trace("No 'javaJarFile' in", infPath);
            return null;
        }
        if (info.madeForZombieBuddy()) {
            noteMadeForZombieBuddy(infPath, info.name());
            return null;
        }
        if (Utils.isBlank(info.javaPkgName())) {
            Logger.error("No 'javaPkgName' in", infPath);
            return null;
        }
        if (!info.hasJarFor(isServer)) {
            Logger.warn(isServer ? "Skipping client-only mod" : "Skipping server-only mod", infPath);
            return null;
        }
        ModInfo.JarEntry match = info.jarFor(loaderVersion, isServer);
        if (match == null) {
            Logger.error("Skipping mod due to version mismatch", infPath, versionMismatchMessage(candidates, loaderVersion));
            return null;
        }

        Path jarPath = ModScanner.resolveJar(dir, commonDir, match.path());
        if (!Files.isRegularFile(jarPath)) {
            Logger.log(bLogMissingJar ? Logger.ERROR : Logger.TRACE, "JAR not found", jarPath);
            return null;
        }
        return new JavaModInfo(infPath, jarPath, info.javaPkgName(), match.krlMin(), match.krlMax(), info.name(),
            info.javaPreload());
    }

    /**
     * True when the mod.info at {@code infPath} has a Java part and ZombieBuddy keys ({@code ZBVersionMin/Max},
     * {@code ZB-Preload} or {@code require=\ZombieBuddy}) but no {@code KRLVersionMin/Max}. Such a mod's Java part
     * is never loaded: KRL ZomBud has no ZombieBuddy compatibility, the author has to port it.
     */
    static boolean isMadeForZombieBuddy(Path infPath) {
        ModInfo info = readModInfo(infPath);
        return info != null && info.madeForZombieBuddy();
    }

    /** Records a made-for-ZombieBuddy mod and warns once per mod.info until the next {@link #resetMadeForZombieBuddy}. */
    private static void noteMadeForZombieBuddy(Path infPath, String displayName) {
        String key = infPath.toAbsolutePath().normalize().toString();
        String name = !Utils.isBlank(displayName) ? displayName : String.valueOf(infPath.getParent());
        synchronized (madeForZombieBuddy) {
            if (madeForZombieBuddy.putIfAbsent(key, name) != null) return;
        }
        Logger.warn("Mod '" + name + "' is built for ZombieBuddy (ZBVersionMin/ZBVersionMax/ZB-Preload or"
            + " require=ZombieBuddy, no KRLVersionMin/KRLVersionMax): its Java part is not loaded, its Lua part still is."
            + " The author needs to port it to " + ModIdentity.DISPLAY_NAME + ". (" + infPath + ")");
    }

    /** Display names of the made-for-ZombieBuddy mods seen since the last {@link #resetMadeForZombieBuddy}. */
    static List<String> madeForZombieBuddyMods() {
        synchronized (madeForZombieBuddy) {
            return new ArrayList<>(madeForZombieBuddy.values());
        }
    }

    static void resetMadeForZombieBuddy() {
        synchronized (madeForZombieBuddy) {
            madeForZombieBuddy.clear();
        }
    }

    /** The one-line summary for {@code count} made-for-ZombieBuddy mods; null when there are none. */
    static String madeForZombieBuddySummary(int count) {
        if (count <= 0) return null;
        return count == 1
            ? "1 mod is built for ZombieBuddy; its Java part is not loaded until the author ports it to " + ModIdentity.DISPLAY_NAME + "."
            : count + " mods are built for ZombieBuddy; their Java part is not loaded until the author ports it to " + ModIdentity.DISPLAY_NAME + ".";
    }

    /**
     * The Java part of the mod whose mod.info and jar are both in {@code modDir} (a Build 41 mod, or one folder),
     * for the running loader and side. Null when there is none (the reason is logged).
     */
    static JavaModInfo parse(Path modDir) {
        if (modDir == null || !Files.isDirectory(modDir)) {
            Logger.trace("not a dir      ", modDir);
            return null;
        }
        Path infPath = modDir.resolve("mod.info");
        ModInfo info = readModInfo(infPath);
        if (info == null) {
            Logger.trace("no/bad mod.info", infPath);
            return null;
        }
        return fromCore(info, infPath, modDir, null, false, ZomBud.getVersion(), Utils.isServer());
    }

    static JavaModInfo parse(String modDirPath) {
        if (Utils.isBlank(modDirPath)) {
            return null;
        }
        return parse(Path.of(modDirPath));
    }

    static String javaPkgNameFrom(Path infPath) {
        ModInfo info = readModInfo(infPath);
        return info != null ? info.javaPkgName() : null;
    }

    /**
     * A Build 42 mod in the running game: {@code versionDir} and {@code commonDir} as the game reports them (either
     * may be blank or missing). See {@link #resolve}.
     */
    static JavaModInfo parseB42(String versionDir, String commonDir) {
        Path v = Utils.isBlank(versionDir) ? null : Path.of(versionDir);
        Path c = Utils.isBlank(commonDir) ? null : Path.of(commonDir);
        return resolve(v, c, ZomBud.getVersion(), Utils.isServer(), true);
    }

    /**
     * For tools outside the game (session CLI, a Java launcher): the same lookup the in-game path does, with the
     * loader version and client/server side given instead of read from the running game. {@code versionDir} or
     * {@code commonDir} may be null (a B41-style mod passes its folder as {@code versionDir}).
     */
    static JavaModInfo resolveForTool(Path versionDir, Path commonDir, String loaderVersion, boolean isServer) {
        return resolve(versionDir, commonDir, loaderVersion, isServer, false);
    }

    /**
     * The Java part of a mod laid out in a version folder and/or {@code common}, as krl-core and the launcher see it:
     * the mod.info the game uses ({@code versionDir}'s, else {@code common}'s; see {@link ModScanner#chooseModInfo}),
     * and its jar in the version folder, else in {@code common} ({@link ModScanner#resolveJar}).
     */
    static JavaModInfo resolve(Path versionDir, Path commonDir, String loaderVersion, boolean isServer, boolean bLogMissingJar) {
        Path common = commonDir != null && Files.isDirectory(commonDir) ? commonDir : null;
        Path dir = versionDir != null && Files.isDirectory(versionDir) ? versionDir : common;
        if (dir == null) return null;
        ModScanner.Chosen chosen = ModScanner.chooseModInfo(dir, common, null);
        if (chosen == null) {
            Logger.trace("no/bad mod.info", dir);
            return null;
        }
        return fromCore(chosen.info(), chosen.file(), dir, common, bLogMissingJar, loaderVersion, isServer);
    }

    /**
     * Checks if a version is within the specified minimum and maximum range (both inclusive), as krl-core does
     * ({@link Version#inRange}): a prerelease sorts before its release, {@code 3.0.0-beta3 < 3.0.0}, and
     * {@code KRLVersionMin=3.0.0} rejects {@code 3.0.0-beta3}. An unknown current version is in every range.
     */
    static boolean isVersionInRange(String currentVersion, String minVersion, String maxVersion) {
        return Version.isUnknown(currentVersion) || Version.inRange(currentVersion, minVersion, maxVersion);
    }
}
