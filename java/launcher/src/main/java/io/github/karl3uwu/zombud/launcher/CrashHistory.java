package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * {@code <KRL>\crash-history.txt}: one line per finished modded session ({@code id, set key, clean,
 * before-main-menu}). Two crashes before the main menu in a row with the same mod set make the next launch suggest
 * Safe Mode.
 */
public final class CrashHistory {
    private final Path file;

    public CrashHistory(Path file) {
        this.file = file;
    }

    /** Same mods (any order) and Safe Mode setting -> same key. */
    public static String setKey(LaunchRequest r) {
        return Integer.toHexString(String.join(",", new TreeSet<>(r.ids())).hashCode()) + (r.safeMode() ? "-safe" : "");
    }

    public void record(String sessionId, LaunchRequest r, CrashAnalyzer.Outcome o) {
        String line = sessionId + "\t" + setKey(r) + "\t" + o.clean() + "\t" + (!o.clean() && o.beforeMainMenu()) + System.lineSeparator();
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            trim(50);
        } catch (IOException | RuntimeException ignored) {
            // history is a hint only
        }
    }

    /** The last two sessions with this set both crashed before the main menu (and nothing else ran in between). */
    public boolean suggestSafeMode(LaunchRequest r) {
        List<String[]> rows = rows();
        if (rows.size() < 2) return false;
        String key = setKey(r.withSafeMode(false));
        for (int i = rows.size() - 2; i < rows.size(); i++) {
            String[] row = rows.get(i);
            if (row.length < 4 || !row[1].equals(key) || !Boolean.parseBoolean(row[3])) return false;
        }
        return true;
    }

    private List<String[]> rows() {
        List<String[]> out = new ArrayList<>();
        try {
            for (String l : Files.readAllLines(file, StandardCharsets.UTF_8)) if (!l.isBlank()) out.add(l.split("\t"));
        } catch (IOException | RuntimeException ignored) {
            // none
        }
        return out;
    }

    private void trim(int keep) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.size() > keep) Files.write(file, lines.subList(lines.size() - keep, lines.size()), StandardCharsets.UTF_8);
    }
}
