package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import io.github.karl3uwu.zombud.core.Approvals;

/**
 * Persistent Java-mod JAR allow/deny decisions in {@code ~/.krl_zombud/mod_approvals.json}. krl-core's
 * {@link Approvals} owns the file format (see there); this is the agent's typed view of it:
 * <ul>
 *   <li>keys and entries this version doesn't know are kept on save;</li>
 *   <li>an entry without a {@code decision} is undecided ({@link ModEntry#decision} null), not denied;</li>
 *   <li>{@code jar_hash} is read and written in lower case;</li>
 *   <li>{@code load_as_unsigned: true} marks an allow the user gave explicitly to a jar whose .zbs signature was
 *       invalid ("load anyway as unsigned"); only such an entry lets an invalid-signature jar load.</li>
 * </ul>
 */
public final class ModApprovalsStore {

    public static final String JSON_FILE_NAME = Approvals.FILE_NAME;
    public static final String LEGACY_TXT_FILE_NAME = "java_mod_approvals.txt";
    private static final int FORMAT_VERSION = Approvals.FORMAT_VERSION;

    private ModApprovalsStore() {}

    /** Root JSON structure. */
    public static final class FileData {
        public int formatVersion = FORMAT_VERSION;

        public List<ModEntry> mods = new ArrayList<>();

        /** The file as read (unknown keys, non-object entries); null when it was missing or unreadable. */
        transient Approvals source;
        /** The file exists but couldn't be read: back it up before writing over it. */
        transient boolean unreadable;
    }

    /** A single mod approval entry. */
    public static final class ModEntry {
        public String id = "";

        public WorkshopItemID workshopId;

        /** Lower-case SHA-256 hex. */
        public String jarHash;

        /** true allow, false deny, null undecided (no {@code decision} in the file). */
        public Boolean decision;

        public String time;

        public SteamID64 authorId;

        /** true: explicit "load anyway as unsigned" allow of a jar with an invalid signature; null otherwise. */
        public Boolean loadAsUnsigned;

        /** The core entry this was read from (keeps its unknown keys); null for a new entry. */
        transient Approvals.Entry source;

        public ModEntry() {}

        public boolean isLoadAsUnsigned() {
            return Boolean.TRUE.equals(decision) && Boolean.TRUE.equals(loadAsUnsigned);
        }

        public ModEntry(String id, WorkshopItemID workshopId, String jarHash, Boolean decision, String time, SteamID64 authorId) {
            this.id = id != null ? id : "";
            this.workshopId = workshopId;
            this.jarHash = normalizeHash(jarHash);
            this.decision = decision;
            this.time = time;
            this.authorId = authorId;
        }

        static ModEntry fromCore(Approvals.Entry e) {
            ModEntry m = new ModEntry(e.id, e.workshopId != null ? new WorkshopItemID(e.workshopId) : null, e.jarHash,
                e.decision, e.time, e.authorId != null ? new SteamID64(e.authorId) : null);
            m.loadAsUnsigned = e.loadAsUnsigned;
            m.source = e;
            return m;
        }

        Approvals.Entry toCore() {
            Approvals.Entry e = source != null ? source : new Approvals.Entry();
            e.id = Utils.isBlank(id) && (source == null || source.id == null) ? null : id;
            e.workshopId = workshopId != null ? workshopId.value() : null;
            e.jarHash = normalizeHash(jarHash);
            e.decision = decision;
            e.time = time;
            e.authorId = authorId != null ? authorId.value() : null;
            e.loadAsUnsigned = loadAsUnsigned;
            return e;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ModEntry other)) return false;
            return Objects.equals(decision, other.decision)
                && Objects.equals(id, other.id)
                && Objects.equals(workshopId, other.workshopId)
                && Objects.equals(normalizeHash(jarHash), normalizeHash(other.jarHash))
                && Objects.equals(authorId, other.authorId)
                && isLoadAsUnsigned() == other.isLoadAsUnsigned();
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, workshopId, normalizeHash(jarHash), decision, authorId, isLoadAsUnsigned());
        }
    }

    /** SHA-256 hex in lower case (null stays null). */
    static String normalizeHash(String sha256) {
        return sha256 == null ? null : sha256.toLowerCase(Locale.ROOT);
    }

    static Path jsonPath() {
        return Agent.configDir().resolve(JSON_FILE_NAME);
    }

    static Path legacyTxtPath() {
        return Agent.configDir().resolve(LEGACY_TXT_FILE_NAME);
    }

    /** The file's content as {@link FileData}; an IOException when it isn't a usable approvals file. */
    static FileData parse(Path file, String json) throws IOException {
        return fromCore(Approvals.parse(file, json));
    }

    static FileData fromCore(Approvals a) {
        FileData data = new FileData();
        data.source = a;
        for (Approvals.Entry e : a.entries()) {
            if (!e.isOpaque()) data.mods.add(ModEntry.fromCore(e));
        }
        return data;
    }

    /** {@code data} as the file's JSON, keeping what {@code data.source} had beyond the known keys. */
    static String toJson(FileData data) throws IOException {
        return toCore(data, null).toJson();
    }

    private static Approvals toCore(FileData data, Path file) throws IOException {
        Approvals target = data.source != null ? data.source : Approvals.parse(file, null);
        List<Approvals.Entry> opaque = new ArrayList<>();
        for (Approvals.Entry e : target.entries()) if (e.isOpaque()) opaque.add(e);
        target.entries().clear();
        for (ModEntry m : data.mods) if (m != null) target.entries().add(m.toCore());
        target.entries().addAll(opaque);
        return target;
    }

    static FileData load() {
        Path jp = jsonPath();
        Path leg = legacyTxtPath();
        FileData data = new FileData();
        try {
            if (Files.exists(jp)) {
                try {
                    data = fromCore(Approvals.load(jp));
                    Logger.info("Java mod approvals read from " + jp + ": " + data.mods.size() + " mod(s)");
                } catch (IOException e) {
                    data = new FileData();
                    data.unreadable = true;
                    Logger.error("Could not read Java mod approvals (" + e.getMessage() + "); it will be kept as "
                        + jp.getFileName() + ".bak if decisions are saved");
                }
            }
            if (Files.exists(leg)) {
                Files.delete(leg);
                Logger.info("Deleted legacy Java mod approvals file " + leg.getFileName());
            }
        } catch (Exception e) {
            Logger.error("Could not load Java mod approvals: " + e);
        }
        return data;
    }

    /**
     * Writes {@code data}. Keeps what the file had beyond the known keys: from {@code data.source} when it came from
     * {@link #load()}, else from the file on disk (entries matched by hash). A file that can't be read is moved to
     * {@code mod_approvals.json.bak} first, never silently replaced.
     */
    static void save(FileData data) {
        try {
            Path jp = jsonPath();
            Files.createDirectories(jp.getParent());
            if (data.source == null && Files.exists(jp)) {
                try {
                    adoptFromDisk(data, Approvals.load(jp));
                } catch (IOException unreadable) {
                    Path bak = jp.resolveSibling(jp.getFileName() + ".bak");
                    Files.move(jp, bak, StandardCopyOption.REPLACE_EXISTING);
                    Logger.warn("Java mod approvals file could not be read (" + unreadable.getMessage() + "); moved to " + bak);
                }
            }
            Approvals a = toCore(data, jp);
            Utils.writeFileAtomic(jp, a.toJson(), java.nio.charset.StandardCharsets.UTF_8);
            Logger.info("Java mod approvals written to " + jp + ": " + data.mods.size() + " mod(s)");
        } catch (Exception e) {
            Logger.error("Could not save Java mod approvals: " + e);
        }
    }

    /** Uses {@code disk} as the source for {@code data}: root keys, opaque items, and unknown keys of entries by hash. */
    private static void adoptFromDisk(FileData data, Approvals disk) {
        data.source = disk;
        java.util.Set<Approvals.Entry> used = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (ModEntry m : data.mods) if (m != null && m.source != null) used.add(m.source);
        for (ModEntry m : data.mods) {
            if (m == null || m.source != null || m.jarHash == null) continue;
            Approvals.Entry match = null;
            for (Approvals.Entry e : disk.entries()) {
                if (!e.isOpaque() && !used.contains(e) && m.jarHash.equalsIgnoreCase(e.jarHash)) match = e; // the last one
            }
            if (match != null) {
                m.source = match;
                used.add(match);
            }
        }
    }
}
