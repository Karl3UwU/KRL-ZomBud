package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Steam library folders (each holds {@code steamapps}), from {@code libraryfolders.vdf}. */
public final class SteamLibraries {
    private SteamLibraries() {}

    private static final Pattern PATH = Pattern.compile("\"path\"\\s+\"((?:[^\"\\\\]|\\\\.)*)\"", Pattern.CASE_INSENSITIVE);

    /**
     * The game's own library ({@code <lib>/steamapps/common/<game>}) first, then every library listed in a
     * {@code libraryfolders.vdf} found next to it or in {@code extraSteamRoots} (e.g. the Steam install folder).
     * Only folders that exist are returned.
     */
    public static List<Path> find(Path gameDir, List<Path> extraSteamRoots) {
        Set<Path> libs = new LinkedHashSet<>();
        List<Path> vdfs = new ArrayList<>();
        Path own = libraryOf(gameDir);
        if (own != null) {
            libs.add(own);
            vdfs.add(own.resolve("steamapps").resolve("libraryfolders.vdf"));
        }
        for (Path root : extraSteamRoots) {
            if (root != null) vdfs.add(root.resolve("steamapps").resolve("libraryfolders.vdf"));
        }
        for (Path vdf : vdfs) {
            if (!Files.isRegularFile(vdf)) continue;
            try {
                for (String p : parse(Files.readString(vdf, StandardCharsets.UTF_8))) libs.add(Path.of(p).toAbsolutePath().normalize());
            } catch (IOException | RuntimeException ignored) {
                // unreadable: the game's own library still counts
            }
        }
        List<Path> out = new ArrayList<>();
        for (Path l : libs) if (Files.isDirectory(l.resolve("steamapps"))) out.add(l);
        return out;
    }

    /** {@code <lib>} for {@code <lib>/steamapps/common/<game>}, else null. */
    public static Path libraryOf(Path gameDir) {
        if (gameDir == null) return null;
        Path g = gameDir.toAbsolutePath().normalize();
        Path common = g.getParent();
        Path steamapps = common == null ? null : common.getParent();
        if (steamapps == null || common.getFileName() == null || steamapps.getFileName() == null) return null;
        if (!common.getFileName().toString().equalsIgnoreCase("common")
            || !steamapps.getFileName().toString().equalsIgnoreCase("steamapps")) return null;
        return steamapps.getParent();
    }

    /** Every {@code "path"} value in a libraryfolders.vdf, unescaped ({@code D:\\Steam} -> {@code D:\Steam}). */
    public static List<String> parse(String vdf) {
        List<String> out = new ArrayList<>();
        Matcher m = PATH.matcher(vdf);
        while (m.find()) out.add(m.group(1).replaceAll("\\\\(.)", "$1"));
        return out;
    }
}
