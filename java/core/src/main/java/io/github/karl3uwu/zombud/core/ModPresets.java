package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The mod presets saved in the game's Mods screen ("Save" next to the preset list), from
 * {@code <user data>\Lua\pz_modlist_settings.cfg}. One line per preset, {@code Name:id;id;...}; ids may carry the
 * Build 42 backslash ({@code \ModId}, dropped here). The first line {@code !fav!:id;...} holds the mods starred as
 * favorites. The game keeps each preset as a set, so the order of ids means nothing. Read only.
 */
public final class ModPresets {
    private ModPresets() {}

    public static final String FILE = "pz_modlist_settings.cfg";
    static final String FAVORITES = "!fav!";

    /** A preset: its name as the game shows it, and its mod ids (file order, duplicates dropped). */
    public record Preset(String name, List<String> mods) {}

    /** Presets sorted by name (case-insensitive) and the favorite mod ids. */
    public record Result(List<Preset> presets, Set<String> favorites) {
        public static final Result EMPTY = new Result(List.of(), Set.of());

        public Preset preset(String name) {
            return presets.stream().filter(p -> p.name().equals(name)).findFirst().orElse(null);
        }
    }

    /** {@code userRoot} is the Zomboid user folder; no file (or an unreadable one) gives {@link Result#EMPTY}. */
    public static Result read(Path userRoot) {
        Path f = userRoot.resolve("Lua").resolve(FILE);
        if (!Files.isRegularFile(f)) return Result.EMPTY;
        try {
            return parse(ModInfo.decode(Files.readAllBytes(f)));
        } catch (IOException | RuntimeException e) {
            return Result.EMPTY;
        }
    }

    public static Result parse(String text) {
        List<Preset> presets = new ArrayList<>();
        Set<String> favorites = new LinkedHashSet<>();
        boolean first = true;
        for (String line : text.split("\\r?\\n|\\r")) {
            int sep = line.indexOf(':');
            String name = sep < 0 ? "" : line.substring(0, sep);
            String ids = sep < 0 ? "" : line.substring(sep + 1);
            if (first && line.startsWith(FAVORITES)) {
                favorites.addAll(ids(ids));
            } else if (!name.isEmpty()) {
                // a later preset with the same name replaces the earlier one, like the game's table
                presets.removeIf(p -> p.name().equals(name));
                presets.add(new Preset(name, List.copyOf(ids(ids))));
            }
            first = false;
        }
        presets.sort(Comparator.comparing(Preset::name, String.CASE_INSENSITIVE_ORDER));
        return new Result(List.copyOf(presets), Set.copyOf(favorites));
    }

    private static Set<String> ids(String list) {
        Set<String> out = new LinkedHashSet<>();
        for (String part : list.split(";")) {
            String id = ModInfo.normalizeId(part);
            if (id != null) out.add(id);
        }
        return out;
    }
}
