package io.github.karl3uwu.zombud.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A mod found on disk, resolved for one game build.
 *
 * @param folder      the mod's own folder ({@code .../mods/<Mod>})
 * @param dir         the folder the game uses for this build: the best version folder, else {@code common}, else
 *                    {@code folder} (Build 41 layout)
 * @param commonDir   {@code folder/common} when it exists
 * @param buildFolder the version folder's name ({@code 42.13}) or null
 */
public record InstalledMod(String id, ModInfo info, Path folder, Path dir, Path commonDir, String buildFolder,
                           Long workshopId, Source source) {
    public enum Source { LOCAL, UPLOAD, WORKSHOP }

    /** Where a {@code javaJarFile} path points: next to the chosen mod.info, else in common (as the loader looks). */
    public Path jarPath(ModInfo.JarEntry jar) {
        Path p = dir.resolve(jar.path()).normalize();
        if (!Files.isRegularFile(p) && commonDir != null) {
            Path c = commonDir.resolve(jar.path()).normalize();
            if (Files.isRegularFile(c)) return c;
        }
        return p;
    }

    /**
     * A file named in mod.info ({@code poster=}, {@code icon=}): next to the chosen mod.info, else in common, as the
     * game looks for images. Null when the name is null or the file is in neither place.
     */
    public Path asset(String relative) {
        if (relative == null || relative.isBlank()) return null;
        try {
            Path p = dir.resolve(relative.trim()).normalize();
            if (Files.isRegularFile(p)) return p;
            if (commonDir != null) {
                Path c = commonDir.resolve(relative.trim()).normalize();
                if (Files.isRegularFile(c)) return c;
            }
        } catch (java.nio.file.InvalidPathException ignored) {
            // a name Windows can't use
        }
        return null;
    }

    /**
     * The icon file, else the first poster that exists (the game's list shows the poster when there's no icon).
     * Looked up once per mod (the launcher asks on every paint); see {@link #images}.
     */
    public Path iconFile() {
        return images().icon();
    }

    /** Poster files that exist, in mod.info order (looked up once per mod, like {@link #iconFile}). */
    public java.util.List<Path> posterFiles() {
        return images().posters();
    }

    private record Images(Path icon, java.util.List<Path> posters) {}

    /**
     * Image lookups by mod. Records compare by value, so an equal mod (same folders and mod.info) shares the entry;
     * weak keys let it go with the mod. Computed outside the lock: two threads may both look, one result is kept.
     */
    private static final java.util.Map<InstalledMod, Images> IMAGES =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private Images images() {
        Images got = IMAGES.get(this);
        if (got != null) return got;
        java.util.List<Path> posters = new java.util.ArrayList<>();
        for (String p : info.posters()) {
            Path f = asset(p);
            if (f != null && !posters.contains(f)) posters.add(f);
        }
        Path icon = asset(info.icon());
        if (icon == null && !posters.isEmpty()) icon = posters.get(0);
        Images computed = new Images(icon, java.util.List.copyOf(posters));
        Images prev = IMAGES.putIfAbsent(this, computed);
        return prev != null ? prev : computed;
    }

    /** Laid out for Build 42 (a version folder or {@code common}), not a flat Build 41 mod. */
    public boolean isBuild42Layout() {
        return buildFolder != null || commonDir != null;
    }

    public String displayName() {
        return info.displayName();
    }
}
