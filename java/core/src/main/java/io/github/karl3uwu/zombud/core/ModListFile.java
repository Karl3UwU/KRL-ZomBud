package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The game's mod list files: a save's {@code mods.txt} and {@code mods/default.txt}, one entry per line or all on
 * one line:
 * <pre>
 * VERSION = 1,
 * mods { mod = \ModA, mod = ModB, }
 * maps { map = Muldraugh, KY, }
 * </pre>
 * Ids are read with or without the Build 42 backslash and written with it. Entries are found by their
 * {@code mod =} / {@code map =} keys, not by line: a mod id ends at a comma or line break, a map name (which may
 * contain commas, {@code Muldraugh, KY}) at the next {@code map =} or line break, trailing commas dropped.
 */
public record ModListFile(List<String> mods, List<String> maps) {
    private static final Pattern BLOCK = Pattern.compile("(?is)\\b(mods|maps)\\s*\\{(.*?)\\}");
    private static final Pattern MOD_KEY = Pattern.compile("(?i)\\bmod\\s*=");
    private static final Pattern MAP_KEY = Pattern.compile("(?i)\\bmap\\s*=");

    public static ModListFile read(Path file) throws IOException {
        return parse(ModInfo.decode(Files.readAllBytes(file)));
    }

    public static ModListFile parse(String text) {
        List<String> mods = new ArrayList<>(), maps = new ArrayList<>();
        Matcher b = BLOCK.matcher(text);
        while (b.find()) {
            boolean isMods = b.group(1).equalsIgnoreCase("mods");
            List<String> out = isMods ? mods : maps;
            for (String raw : values(b.group(2), isMods)) {
                String v = isMods ? ModInfo.normalizeId(raw) : ModInfo.blankToNull(raw);
                if (v != null && !out.contains(v)) out.add(v);
            }
        }
        return new ModListFile(List.copyOf(mods), List.copyOf(maps));
    }

    /** The raw values in one block's body: the text after each key, up to the next key, cut as described above. */
    private static List<String> values(String body, boolean isMods) {
        List<String> out = new ArrayList<>();
        Matcher k = (isMods ? MOD_KEY : MAP_KEY).matcher(body);
        List<int[]> keys = new ArrayList<>();
        while (k.find()) keys.add(new int[] {k.start(), k.end()});
        for (int i = 0; i < keys.size(); i++) {
            int end = i + 1 < keys.size() ? keys.get(i + 1)[0] : body.length();
            String v = body.substring(keys.get(i)[1], end);
            int cut = firstOf(v, isMods ? "\r\n," : "\r\n");
            if (cut >= 0) v = v.substring(0, cut);
            v = v.strip();
            while (v.endsWith(",")) v = v.substring(0, v.length() - 1).strip();
            out.add(v);
        }
        return out;
    }

    private static int firstOf(String s, String chars) {
        for (int i = 0; i < s.length(); i++) if (chars.indexOf(s.charAt(i)) >= 0) return i;
        return -1;
    }

    public String format() {
        StringBuilder sb = new StringBuilder("VERSION = 1,\n\nmods\n{\n");
        for (String m : mods) sb.append("    mod = \\").append(m).append(",\n");
        sb.append("}\n\nmaps\n{\n");
        for (String m : maps) sb.append("    map = ").append(m).append(",\n");
        return sb.append("}\n").toString();
    }

    /** Writes the file, keeping the previous one as {@code <name>.krl-bak} (once: an existing backup is kept). */
    public void writeWithBackup(Path file) throws IOException {
        Path bak = file.resolveSibling(file.getFileName() + ".krl-bak");
        if (Files.isRegularFile(file) && !Files.exists(bak)) Files.copy(file, bak);
        Path tmp = file.resolveSibling(file.getFileName() + ".krl-tmp");
        Files.writeString(tmp, format(), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Removes one mod from a mod list file (a save's mods.txt), keeping the old file as {@code <name>.krl-bak}
     * (see {@link #writeWithBackup}). Refuses, with an IOException and without writing, unless the id is in the list,
     * every id read from the file looks like an id (no {@code = , { }} or line break: a sign the file was misread),
     * and the new file reads back as exactly the old list minus that one id, maps unchanged. Returns the new list.
     */
    public static ModListFile removeMod(Path file, String id) throws IOException {
        String norm = ModInfo.normalizeId(id);
        ModListFile old = read(file);
        if (norm == null || !old.mods().contains(norm)) throw new IOException(id + " is not in " + file.getFileName());
        for (String m : old.mods()) {
            if (firstOf(m, "=,{}\r\n") >= 0) {
                throw new IOException(file.getFileName() + " wasn't understood (entry \"" + m + "\"); nothing changed");
            }
        }
        List<String> expected = new ArrayList<>(old.mods());
        expected.remove(norm);
        ModListFile updated = new ModListFile(List.copyOf(expected), old.maps());
        ModListFile reread = parse(updated.format());
        if (!reread.equals(updated) || reread.mods().size() != old.mods().size() - 1 || !reread.maps().equals(old.maps())) {
            throw new IOException(file.getFileName() + " couldn't be rewritten safely; nothing changed");
        }
        updated.writeWithBackup(file);
        return updated;
    }
}
