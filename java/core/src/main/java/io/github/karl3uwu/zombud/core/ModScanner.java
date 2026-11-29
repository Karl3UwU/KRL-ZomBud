package io.github.karl3uwu.zombud.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds installed mods the way the game does, without the game: {@code <user>/mods}, the upload folders
 * {@code <user>/Workshop/<item>/Contents/mods}, and Workshop content in every Steam library
 * ({@code <library>/steamapps/workshop/content/108600/<id>/mods}). Local mods win over Workshop ones with the same id.
 * For Build 42 mods it picks the highest version folder not newer than the game build, else {@code common}.
 *
 * <p>mod.info texts are cached in an {@link Index} keyed by path, size and modification time, so a warm scan only
 * lists folders and stats files.
 */
public final class ModScanner {
    private ModScanner() {}

    public static final String APP_ID = "108600";
    private static final Pattern VERSION_DIR = Pattern.compile("(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?");

    public record Root(Path dir, InstalledMod.Source source) {}

    /** Roots in the game's order of preference: local, uploads, then each library's Workshop content. */
    public static List<Root> roots(Path userDir, List<Path> steamLibraries) {
        List<Root> roots = new ArrayList<>();
        if (userDir != null) {
            roots.add(new Root(userDir.resolve("mods"), InstalledMod.Source.LOCAL));
            for (Path item : listDirs(userDir.resolve("Workshop"))) {
                roots.add(new Root(item.resolve("Contents").resolve("mods"), InstalledMod.Source.UPLOAD));
            }
        }
        for (Path lib : steamLibraries) {
            for (Path item : listDirs(lib.resolve("steamapps").resolve("workshop").resolve("content").resolve(APP_ID))) {
                roots.add(new Root(item.resolve("mods"), InstalledMod.Source.WORKSHOP));
            }
        }
        return roots;
    }

    /** Every mod by id (first root wins). {@code index} may be null. */
    public static Map<String, InstalledMod> scan(List<Root> roots, String gameBuild, Index index) {
        Map<String, InstalledMod> out = new LinkedHashMap<>();
        for (Root root : roots) {
            for (Path folder : listDirs(root.dir())) {
                InstalledMod m = describe(folder, root.source(), gameBuild, index);
                if (m != null) out.putIfAbsent(m.id(), m);
            }
        }
        return out;
    }

    /** One mod folder; null when no mod.info with an id applies to this build. */
    public static InstalledMod describe(Path folder, InstalledMod.Source source, String gameBuild, Index index) {
        Path common = folder.resolve("common");
        Path commonDir = Files.isDirectory(common) ? common : null;
        Path version = bestVersionDir(folder, gameBuild);
        Path dir = version != null ? version : commonDir != null ? commonDir : folder;
        Chosen chosen = chooseModInfo(dir, commonDir, index);
        ModInfo info = chosen == null ? null : chosen.info();
        if (info == null || info.id() == null) return null;
        return new InstalledMod(info.id(), info, folder.toAbsolutePath().normalize(), dir.toAbsolutePath().normalize(),
            commonDir == null ? null : commonDir.toAbsolutePath().normalize(),
            version == null ? null : version.getFileName().toString(), workshopIdOf(folder), source);
    }

    /** A mod.info file and what it says. */
    public record Chosen(Path file, ModInfo info) {}

    /**
     * The mod.info that applies to a mod, as the game picks it: the one in {@code dir} (the version folder, else
     * {@code common}, else the mod folder) when it has an id, else the one in {@code commonDir}. When neither has an
     * id, the first that exists (callers that need an id check it). Null when there is none. {@code commonDir} may
     * be null or the same as {@code dir}; {@code index} may be null. Shared by the launcher and the agent.
     */
    public static Chosen chooseModInfo(Path dir, Path commonDir, Index index) {
        Path dirFile = dir == null ? null : dir.resolve("mod.info");
        ModInfo v = dirFile == null ? null : readInfo(dirFile, index);
        if (v != null && v.id() != null) return new Chosen(dirFile, v);
        Path commonFile = commonDir == null || commonDir.equals(dir) ? null : commonDir.resolve("mod.info");
        ModInfo c = commonFile == null ? null : readInfo(commonFile, index);
        if (c != null && c.id() != null) return new Chosen(commonFile, c);
        if (v != null) return new Chosen(dirFile, v);
        return c != null ? new Chosen(commonFile, c) : null;
    }

    /**
     * Where a {@code javaJarFile} path points: in {@code dir} (the folder the game uses for this build, whichever
     * folder the mod.info came from) when the file is there, else in {@code commonDir} when it is there, else the
     * {@code dir} path (missing).
     */
    public static Path resolveJar(Path dir, Path commonDir, String relative) {
        Path p = dir.resolve(relative).normalize();
        if (!Files.isRegularFile(p) && commonDir != null) {
            Path c = commonDir.resolve(relative).normalize();
            if (Files.isRegularFile(c)) return c;
        }
        return p;
    }

    private static ModInfo readInfo(Path file, Index index) {
        try {
            String text = index != null ? index.text(file) : (Files.isRegularFile(file) ? ModInfo.decode(Files.readAllBytes(file)) : null);
            return text == null ? null : ModInfo.parse(text);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Highest {@code N[.M[.P]]} folder not newer than {@code gameBuild}; any version folder when the build is unknown. */
    public static Path bestVersionDir(Path folder, String gameBuild) {
        long[] game = parseVersion(gameBuild);
        Path best = null;
        long[] bestV = null;
        for (Path d : listDirs(folder)) {
            long[] v = parseVersion(d.getFileName().toString());
            if (v == null) continue;
            if (game != null && compare(v, game) > 0) continue;
            if (bestV == null || compare(v, bestV) > 0) {
                best = d;
                bestV = v;
            }
        }
        return best;
    }

    static long[] parseVersion(String s) {
        if (s == null) return null;
        Matcher m = VERSION_DIR.matcher(s.trim());
        if (!m.matches()) return null;
        return new long[] {Long.parseLong(m.group(1)), m.group(2) != null ? Long.parseLong(m.group(2)) : 0,
            m.group(3) != null ? Long.parseLong(m.group(3)) : 0};
    }

    private static int compare(long[] a, long[] b) {
        for (int i = 0; i < 3; i++) {
            int c = Long.compare(a[i], b[i]);
            if (c != 0) return c;
        }
        return 0;
    }

    /** Workshop item id from {@code .../content/108600/<id>/mods/<mod>}, else null. */
    public static Long workshopIdOf(Path folder) {
        Path mods = folder.toAbsolutePath().normalize().getParent();
        Path item = mods != null ? mods.getParent() : null;
        Path content = item != null ? item.getParent() : null;
        if (content == null || content.getFileName() == null || !APP_ID.equals(content.getFileName().toString())) return null;
        try {
            return Long.parseLong(item.getFileName().toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The folders directly in {@code dir}, sorted; empty when it's missing or unreadable. */
    public static List<Path> listDirs(Path dir) {
        List<Path> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, Files::isDirectory)) {
            for (Path p : s) out.add(p);
        } catch (IOException | RuntimeException ignored) {
            // unreadable folder: skip
        }
        out.sort(null);
        return out;
    }

    /** mod.info texts by path, valid while size and modification time match. */
    public static final class Index {
        private static final int MAGIC = 0x4B524C31; // "KRL1"
        /** Limits for a cache file: past them it's corrupt (and rebuilt), not a reason to allocate gigabytes. */
        static final int MAX_ENTRIES = 1 << 20, MAX_TEXT_BYTES = 1 << 20;
        private record Entry(long size, long mtime, String text) {}

        private final Map<String, Entry> entries = new HashMap<>();
        private final Map<String, Entry> used = new HashMap<>();
        private int hits, misses;

        /** The file's text, from the cache when unchanged; null when the file doesn't exist. */
        public String text(Path file) throws IOException {
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(file, BasicFileAttributes.class);
            } catch (IOException e) {
                return null;
            }
            if (!a.isRegularFile()) return null;
            String key = file.toAbsolutePath().normalize().toString();
            long mtime = a.lastModifiedTime().toMillis();
            Entry e = entries.get(key);
            if (e == null || e.size() != a.size() || e.mtime() != mtime) {
                e = new Entry(a.size(), mtime, ModInfo.decode(Files.readAllBytes(file)));
                misses++;
            } else {
                hits++;
            }
            used.put(key, e);
            return e.text();
        }

        /** Entries loaded from the cache file (for tests). */
        int size() {
            return entries.size();
        }

        public int hits() {
            return hits;
        }

        public int misses() {
            return misses;
        }

        /** An empty index when the file is missing or unreadable. */
        public static Index load(Path file) {
            Index idx = new Index();
            if (file == null || !Files.isRegularFile(file)) return idx;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                if (in.readInt() != MAGIC) return idx;
                int n = in.readInt();
                if (n < 0 || n > MAX_ENTRIES) throw new IOException("corrupt index: " + n + " entries");
                for (int i = 0; i < n; i++) {
                    String key = in.readUTF();
                    long size = in.readLong(), mtime = in.readLong();
                    int len = in.readInt();
                    if (len < 0 || len > MAX_TEXT_BYTES) throw new IOException("corrupt index: text of " + len + " bytes");
                    byte[] text = new byte[len];
                    in.readFully(text);
                    idx.entries.put(key, new Entry(size, mtime, new String(text, StandardCharsets.UTF_8)));
                }
            } catch (IOException | RuntimeException e) {
                idx.entries.clear();
            }
            return idx;
        }

        /** Writes the entries used since loading (files that disappeared drop out). */
        public void save(Path file) throws IOException {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                // only what load() accepts back (a huge mod.info is just read again next time)
                Map<String, byte[]> texts = new LinkedHashMap<>();
                for (var e : used.entrySet()) {
                    byte[] text = e.getValue().text().getBytes(StandardCharsets.UTF_8);
                    if (text.length <= MAX_TEXT_BYTES && texts.size() < MAX_ENTRIES) texts.put(e.getKey(), text);
                }
                out.writeInt(MAGIC);
                out.writeInt(texts.size());
                for (var t : texts.entrySet()) {
                    Entry e = used.get(t.getKey());
                    out.writeUTF(t.getKey());
                    out.writeLong(e.size());
                    out.writeLong(e.mtime());
                    out.writeInt(t.getValue().length);
                    out.write(t.getValue());
                }
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
