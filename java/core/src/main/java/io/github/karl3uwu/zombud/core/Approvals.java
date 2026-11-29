package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Java jar approvals: the loader's {@code ~/.krl_zombud/mod_approvals.json}, format 2. This class owns the format;
 * the agent's {@code ModApprovalsStore} and the launcher both read and write it through here.
 *
 * <pre>
 * {"formatVersion": 2, "mods": [
 *   {"id": "Mod", "workshop_id": 123, "jar_hash": "&lt;sha256&gt;", "decision": true, "time": "2026-04-01T12:34:56Z",
 *    "author_id": 76561198000000000, "load_as_unsigned": true}
 * ]}
 * </pre>
 *
 * <ul>
 *   <li>Decisions are per jar SHA-256, compared case-insensitively and written in lower case. The last entry with a
 *       decision for a hash wins.</li>
 *   <li>An entry without a boolean {@code decision} is undecided (the jar is asked about again), not denied.</li>
 *   <li>{@code load_as_unsigned: true} on an allow marks the explicit "load anyway as unsigned" choice for a jar with
 *       an invalid signature; a plain allow of the same hash does not count for such a jar.</li>
 *   <li>Keys this version doesn't know, on the root or on an entry, and entries that aren't objects, are kept as
 *       they were, in their order. A missing {@code formatVersion} is read as 2; any other version is refused (and
 *       never overwritten).</li>
 * </ul>
 */
public final class Approvals {
    public static final String FILE_NAME = "mod_approvals.json";
    public static final int FORMAT_VERSION = 2;

    /**
     * One entry of {@code mods}. The fields are the known keys (null: the key is absent); {@link #extra()} has the
     * others. Setting a field to null removes its key on write, unless it was null (or not of the known type) when
     * read: then whatever the file had stays as it was.
     */
    public static final class Entry {
        public String id;
        public Long workshopId;
        public String jarHash;
        public Boolean decision;
        public String time;
        public Long authorId;
        public Boolean loadAsUnsigned;

        /** The entry as read, in file order (null for a new entry); a non-object item of {@code mods} is kept here. */
        private final Object source;
        private final Object[] read;

        public Entry() {
            this.source = null;
            this.read = new Object[7];
        }

        private Entry(Object source) {
            this.source = source;
            if (source instanceof Map<?, ?> m) {
                id = m.get("id") instanceof String s ? s : null;
                workshopId = asLong(m.get("workshop_id"));
                jarHash = m.get("jar_hash") instanceof String s ? s.toLowerCase(Locale.ROOT) : null;
                decision = m.get("decision") instanceof Boolean b ? b : null;
                time = m.get("time") instanceof String s ? s : null;
                authorId = asLong(m.get("author_id"));
                loadAsUnsigned = m.get("load_as_unsigned") instanceof Boolean b ? b : null;
            }
            this.read = values();
        }

        /** An item of {@code mods} that isn't a JSON object: kept on write, ignored otherwise. */
        public boolean isOpaque() {
            return source != null && !(source instanceof Map);
        }

        /** An explicit "load anyway as unsigned" allow. */
        public boolean isLoadAsUnsigned() {
            return Boolean.TRUE.equals(decision) && Boolean.TRUE.equals(loadAsUnsigned);
        }

        /** The keys this version doesn't know, as read (a copy). */
        public Map<String, Object> extra() {
            Map<String, Object> out = new LinkedHashMap<>();
            if (source instanceof Map<?, ?> m) {
                for (var e : m.entrySet()) {
                    String k = String.valueOf(e.getKey());
                    if (!KEYS.contains(k)) out.put(k, e.getValue());
                }
            }
            return out;
        }

        boolean hashIs(String sha256) {
            return jarHash != null && sha256 != null && jarHash.equalsIgnoreCase(sha256);
        }

        private Object[] values() {
            return new Object[] {id, workshopId, jarHash, decision, time, authorId, loadAsUnsigned};
        }

        Object toJson() {
            if (isOpaque()) return source;
            Map<String, Object> out = new LinkedHashMap<>();
            if (source instanceof Map<?, ?> m) m.forEach((k, v) -> out.put(String.valueOf(k), v));
            Object[] now = values();
            if (jarHash != null) now[2] = jarHash.toLowerCase(Locale.ROOT);
            for (int i = 0; i < KEYS.size(); i++) {
                String key = KEYS.get(i);
                if (now[i] != null) out.put(key, now[i]);
                else if (read[i] != null) out.remove(key);
            }
            return out;
        }

        private static Long asLong(Object o) {
            if (o instanceof Long l) return l;
            if (o instanceof Integer i) return i.longValue();
            if (o instanceof String s && s.trim().matches("\\d{1,18}")) return Long.parseLong(s.trim());
            return null;
        }
    }

    /** Known entry keys, in the order a new entry is written. */
    private static final List<String> KEYS =
        List.of("id", "workshop_id", "jar_hash", "decision", "time", "author_id", "load_as_unsigned");

    private final Path file;
    private final Map<String, Object> root;
    private final List<Entry> entries;

    private Approvals(Path file, Map<String, Object> root, List<Entry> entries) {
        this.file = file;
        this.root = root;
        this.entries = entries;
    }

    /** {@code <home>/.krl_zombud/mod_approvals.json}. */
    public static Path defaultFile(Path home) {
        return home.resolve(".krl_zombud").resolve(FILE_NAME);
    }

    /** An empty store when the file is missing or blank; an exception when it isn't usable (never overwrite it). */
    public static Approvals load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return parse(file, null);
        return parse(file, Files.readString(file, StandardCharsets.UTF_8));
    }

    /** {@code json} as the content of {@code file} (null or blank: empty). */
    @SuppressWarnings("unchecked")
    public static Approvals parse(Path file, String json) throws IOException {
        if (json == null || json.isBlank()) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("formatVersion", (long) FORMAT_VERSION);
            root.put("mods", new ArrayList<>());
            return new Approvals(file, root, new ArrayList<>());
        }
        if (json.charAt(0) == '﻿') json = json.substring(1);
        Map<String, Object> root;
        try {
            root = Json.parseObject(json);
        } catch (RuntimeException e) {
            throw new IOException(file + " is not valid JSON: " + e.getMessage(), e);
        }
        Object fv = root.get("formatVersion");
        if (fv != null && (!(fv instanceof Long n) || n != FORMAT_VERSION)) {
            throw new IOException(file + ": unsupported formatVersion " + fv);
        }
        Object m = root.get("mods");
        if (m != null && !(m instanceof List)) throw new IOException(file + ": mods is not a list");
        List<Entry> entries = new ArrayList<>();
        if (m != null) for (Object o : (List<Object>) m) entries.add(new Entry(o));
        return new Approvals(file, root, entries);
    }

    /** The entries in file order (a live list: add, remove or edit, then {@link #save()}). Includes opaque items. */
    public List<Entry> entries() {
        return entries;
    }

    /** TRUE approved, FALSE denied, null no decision. */
    public Boolean decision(String sha256) {
        Entry e = decidingEntry(sha256);
        return e == null ? null : e.decision;
    }

    /** The decision for the hash is an explicit "load anyway as unsigned" allow. */
    public boolean loadAsUnsigned(String sha256) {
        Entry e = decidingEntry(sha256);
        return e != null && e.isLoadAsUnsigned();
    }

    /** The last entry for the hash that has a decision, or null. */
    private Entry decidingEntry(String sha256) {
        if (sha256 == null) return null;
        Entry d = null;
        for (Entry e : entries) {
            if (!e.isOpaque() && e.hashIs(sha256) && e.decision != null) d = e;
        }
        return d;
    }

    /**
     * Records a normal decision for the hash: updates the last entry for it in place (its other keys stay, a
     * "load anyway as unsigned" mark is cleared) and drops earlier entries for the same hash, or adds an entry.
     * Call {@link #save()} to write.
     */
    public void decide(String modId, Long workshopId, String sha256, boolean allow) {
        Objects.requireNonNull(sha256, "sha256");
        Entry last = null;
        for (Entry e : entries) if (!e.isOpaque() && e.hashIs(sha256)) last = e;
        Entry keep = last;
        entries.removeIf(x -> x != keep && !x.isOpaque() && x.hashIs(sha256));
        Entry e = last != null ? last : new Entry();
        if (modId != null && !modId.isBlank()) e.id = modId;
        if (workshopId != null) e.workshopId = workshopId;
        e.jarHash = sha256.toLowerCase(Locale.ROOT);
        e.decision = allow;
        e.loadAsUnsigned = null;
        e.time = now();
        if (last == null) entries.add(e);
    }

    /**
     * Records the explicit "Load anyway as unsigned" allow for a jar whose signature is invalid: like
     * {@link #decide} with allow, plus {@code load_as_unsigned: true} on the entry. Call {@link #save()} to write.
     */
    public void decideLoadAsUnsigned(String modId, Long workshopId, String sha256) {
        decide(modId, workshopId, sha256, true);
        decidingEntry(sha256).loadAsUnsigned = Boolean.TRUE;
    }

    /** The current time as written in {@code time}: ISO-8601 UTC, whole seconds. */
    public static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** The file's JSON: root keys as read (formatVersion set to 2), entries as described above. */
    public String toJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!root.containsKey("formatVersion")) out.put("formatVersion", (long) FORMAT_VERSION);
        root.forEach(out::put);
        out.put("formatVersion", (long) FORMAT_VERSION);
        List<Object> mods = new ArrayList<>();
        for (Entry e : entries) mods.add(e.toJson());
        out.put("mods", mods);
        return Json.write(out);
    }

    public void save() throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, toJson(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public Path file() {
        return file;
    }
}
