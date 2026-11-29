package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code Zomboid/Server/<name>.ini} of a server the player hosts: {@code Mods=} (ids separated by {@code ;}, Build 42
 * writes {@code \ModId}), {@code WorkshopItems=} ({@code ;}-separated item ids) and {@code Map=}.
 */
public record ServerIni(String name, List<String> mods, List<Long> workshopItems, String map) {
    public static ServerIni read(Path file) throws IOException {
        String fn = file.getFileName().toString();
        return parse(fn.endsWith(".ini") ? fn.substring(0, fn.length() - 4) : fn, ModInfo.decode(Files.readAllBytes(file)));
    }

    public static ServerIni parse(String name, String text) {
        List<String> mods = new ArrayList<>();
        List<Long> items = new ArrayList<>();
        String map = null;
        for (String line : text.split("\\r?\\n|\\r")) {
            int eq = line.indexOf('=');
            if (eq <= 0 || line.trim().startsWith("#")) continue;
            String key = line.substring(0, eq).trim(), value = line.substring(eq + 1).trim();
            if (key.equalsIgnoreCase("Mods")) {
                for (String p : value.split(";")) {
                    String id = ModInfo.normalizeId(p);
                    if (id != null && !mods.contains(id)) mods.add(id);
                }
            } else if (key.equalsIgnoreCase("WorkshopItems")) {
                for (String p : value.split(";")) {
                    try {
                        if (!p.isBlank()) items.add(Long.parseLong(p.trim()));
                    } catch (NumberFormatException ignored) {
                        // not an item id
                    }
                }
            } else if (key.equalsIgnoreCase("Map")) {
                map = value.isEmpty() ? null : value;
            }
        }
        return new ServerIni(name, List.copyOf(mods), List.copyOf(items), map);
    }
}
