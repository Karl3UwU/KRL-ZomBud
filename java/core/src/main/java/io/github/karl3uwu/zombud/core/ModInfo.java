package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One {@code mod.info}: {@code key=value} lines, keys case-insensitive. Lists ({@code require}, {@code loadModAfter},
 * {@code loadModBefore}, {@code incompatible}) are comma-separated and may repeat; ids lose a leading backslash
 * (Build 42 writes {@code \ModId}). Java jars: {@code javaJarFile[N]} with {@code KRLVersionMin[N]} /
 * {@code KRLVersionMax[N]} (the loader picks the first N whose range holds its version) and one {@code javaPkgName}.
 * ZombieBuddy's {@code ZBVersionMin/Max} are read only to tell that a mod was made for ZombieBuddy.
 * What the game's Mods panel shows is read too: {@code poster} (may repeat), {@code icon} (the last one counts),
 * {@code description} (every line appended, as the game does; it keeps the game's {@code <LINE>}-style tags),
 * {@code author}, {@code url}, {@code modversion}, {@code category}. Image paths are relative to the mod.info folder,
 * else {@code common} (see {@link InstalledMod#asset}).
 */
public record ModInfo(
    String id,
    String name,
    List<String> require,
    List<String> loadModAfter,
    List<String> loadModBefore,
    List<String> incompatible,
    String versionMin,
    String versionMax,
    List<JarEntry> jars,
    String javaPkgName,
    boolean zombieBuddyKeys,
    List<String> posters,
    String icon,
    String description,
    String author,
    String url,
    String modVersion,
    String category
) {
    /** {@code javaJarFile[N]} with its loader range; {@code path} is relative to the mod.info folder. */
    public record JarEntry(int index, String path, String krlMin, String krlMax) {}

    private static final Pattern INDEXED = Pattern.compile("(javajarfile|krlversionmin|krlversionmax|zbversionmin|zbversionmax)(\\d*)");

    public static ModInfo read(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        return parse(decode(bytes));
    }

    /** UTF-8, else Windows-1252 (old mods and other game text files). A BOM is dropped. */
    public static String decode(byte[] bytes) {
        String s;
        try {
            s = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            s = new String(bytes, Charset.forName("windows-1252"));
        }
        return !s.isEmpty() && s.charAt(0) == '﻿' ? s.substring(1) : s;
    }

    public static ModInfo parse(String text) {
        String id = null, name = null, vMin = null, vMax = null, pkg = null;
        String icon = null, author = null, url = null, modVersion = null, category = null;
        StringBuilder description = new StringBuilder();
        List<String> require = new ArrayList<>(), after = new ArrayList<>(), before = new ArrayList<>(), incompatible = new ArrayList<>();
        List<String> posters = new ArrayList<>();
        Map<Integer, String[]> jars = new TreeMap<>(); // index -> {path, min, max}
        boolean zb = false;
        for (String raw : text.split("\\r?\\n|\\r")) {
            int eq = raw.indexOf('=');
            if (eq <= 0) continue;
            String key = raw.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = raw.substring(eq + 1).trim();
            switch (key) {
                case "id" -> { if (id == null) id = normalizeId(value); }
                case "name" -> { if (name == null && !value.isEmpty()) name = value; }
                case "require" -> addIds(require, value);
                case "loadmodafter" -> addIds(after, value);
                case "loadmodbefore" -> addIds(before, value);
                case "incompatible" -> addIds(incompatible, value);
                case "versionmin" -> vMin = blankToNull(value);
                case "versionmax" -> vMax = blankToNull(value);
                case "javapkgname" -> { if (pkg == null) pkg = blankToNull(value); }
                case "poster" -> { if (!value.isBlank()) posters.add(value); }
                case "icon" -> { if (!value.isBlank()) icon = value; }
                case "description" -> description.append(raw.substring(eq + 1));
                case "author" -> author = blankToNull(value);
                case "url" -> url = blankToNull(value);
                case "modversion" -> modVersion = blankToNull(value);
                case "category" -> category = blankToNull(value);
                default -> {
                    Matcher m = INDEXED.matcher(key);
                    if (!m.matches()) break;
                    int idx;
                    try {
                        idx = m.group(2).isEmpty() ? 0 : Integer.parseInt(m.group(2));
                    } catch (NumberFormatException tooBig) {
                        break; // an index past int range: skip this key, keep the mod
                    }
                    String[] j = jars.computeIfAbsent(idx, k -> new String[3]);
                    switch (m.group(1)) {
                        case "javajarfile" -> { if (j[0] == null && value.endsWith(".jar")) j[0] = value; }
                        case "krlversionmin" -> j[1] = blankToNull(value);
                        case "krlversionmax" -> j[2] = blankToNull(value);
                        default -> zb = true;
                    }
                }
            }
        }
        List<JarEntry> jarList = new ArrayList<>();
        jars.forEach((idx, j) -> { if (j[0] != null) jarList.add(new JarEntry(idx, j[0], j[1], j[2])); });
        return new ModInfo(id, name, List.copyOf(require), List.copyOf(after), List.copyOf(before),
            List.copyOf(incompatible), vMin, vMax, Collections.unmodifiableList(jarList), pkg, zb, List.copyOf(posters),
            icon, blankToNull(description.toString()), author, url, modVersion, category);
    }

    /** The first poster, or null. */
    public String poster() {
        return posters.isEmpty() ? null : posters.get(0);
    }

    /** The jar the loader would pick for {@code loaderVersion}: the first whose KRL range holds it; null if none. */
    public JarEntry jarFor(String loaderVersion) {
        for (JarEntry j : jars) {
            if (Version.isUnknown(loaderVersion) || Version.inRange(loaderVersion, j.krlMin(), j.krlMax())) return j;
        }
        return null;
    }

    /** Made for ZombieBuddy, not KRL ZomBud: ZB version keys or a ZombieBuddy requirement, and no KRL range. */
    public boolean madeForZombieBuddy() {
        boolean krlKeys = jars.stream().anyMatch(j -> j.krlMin() != null || j.krlMax() != null);
        boolean needsZb = require.stream().anyMatch(r -> r.equalsIgnoreCase("ZombieBuddy"));
        return !jars.isEmpty() && !krlKeys && (zombieBuddyKeys || needsZb);
    }

    public String displayName() {
        return name != null ? name : id;
    }

    /** Leading backslashes and blanks removed: {@code \ModId} -> {@code ModId}. */
    public static String normalizeId(String id) {
        if (id == null) return null;
        String s = id.trim();
        while (s.startsWith("\\")) s = s.substring(1).trim();
        return s.isEmpty() ? null : s;
    }

    private static void addIds(List<String> out, String value) {
        for (String part : value.split("[,;]")) {
            String id = normalizeId(part);
            if (id != null && !out.contains(id)) out.add(id);
        }
    }

    /** Trimmed, or null when null or blank (shared by core's parsers). */
    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
