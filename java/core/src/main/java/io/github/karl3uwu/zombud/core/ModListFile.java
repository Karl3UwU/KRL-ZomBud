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
 * The game's mod list files: a save's {@code mods.txt} and {@code mods/default.txt}:
 * <pre>
 * VERSION = 1,
 * mods { mod = \ModA, mod = ModB, }
 * maps { map = Muldraugh, KY, }
 * </pre>
 * Ids are read with or without the Build 42 backslash and written with it.
 */
public record ModListFile(List<String> mods, List<String> maps) {
    private static final Pattern BLOCK = Pattern.compile("(?is)\\b(mods|maps)\\s*\\{(.*?)\\}");
    private static final Pattern MOD = Pattern.compile("(?i)^\\s*mod\\s*=\\s*(.*?)\\s*,?\\s*$");
    private static final Pattern MAP = Pattern.compile("(?i)^\\s*map\\s*=\\s*(.*?)\\s*,?\\s*$");

    public static ModListFile read(Path file) throws IOException {
        return parse(ModInfo.decode(Files.readAllBytes(file)));
    }

    public static ModListFile parse(String text) {
        List<String> mods = new ArrayList<>(), maps = new ArrayList<>();
        Matcher b = BLOCK.matcher(text);
        while (b.find()) {
            boolean isMods = b.group(1).equalsIgnoreCase("mods");
            for (String line : b.group(2).split("\\r?\\n|\\r")) {
                Matcher m = (isMods ? MOD : MAP).matcher(line);
                if (!m.matches()) continue;
                String v = isMods ? ModInfo.normalizeId(m.group(1)) : blankToNull(m.group(1));
                if (v != null && !(isMods ? mods : maps).contains(v)) (isMods ? mods : maps).add(v);
            }
        }
        return new ModListFile(List.copyOf(mods), List.copyOf(maps));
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

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
