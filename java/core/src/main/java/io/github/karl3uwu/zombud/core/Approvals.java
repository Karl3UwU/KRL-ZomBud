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

/**
 * Java jar approvals: the loader's {@code ~/.krl_zombud/mod_approvals.json} (format 2, written by the agent's
 * {@code ModApprovalsStore}): {@code {"formatVersion": 2, "mods": [{"id", "workshop_id", "jar_hash", "decision",
 * "time", ...}]}}. The launcher reads it to badge jars and adds decisions made before launch, keeping every other
 * entry and field as it was. Decisions are per jar SHA-256; the last entry for a hash wins, as in the agent.
 */
public final class Approvals {
    public static final String FILE_NAME = "mod_approvals.json";

    private final Path file;
    private final Map<String, Object> root;
    private final List<Object> mods;

    private Approvals(Path file, Map<String, Object> root, List<Object> mods) {
        this.file = file;
        this.root = root;
        this.mods = mods;
    }

    /** {@code <home>/.krl_zombud/mod_approvals.json}. */
    public static Path defaultFile(Path home) {
        return home.resolve(".krl_zombud").resolve(FILE_NAME);
    }

    /** An empty store when the file is missing; an exception when it exists but isn't usable (never overwrite it). */
    @SuppressWarnings("unchecked")
    public static Approvals load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("formatVersion", 2L);
            List<Object> mods = new ArrayList<>();
            root.put("mods", mods);
            return new Approvals(file, root, mods);
        }
        Map<String, Object> root;
        try {
            root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IOException(file + " is not valid JSON: " + e.getMessage(), e);
        }
        Object fv = root.get("formatVersion");
        if (!(fv instanceof Number n) || n.intValue() != 2) throw new IOException(file + ": unsupported formatVersion " + fv);
        Object m = root.get("mods");
        if (m == null) root.put("mods", m = new ArrayList<>());
        if (!(m instanceof List)) throw new IOException(file + ": mods is not a list");
        return new Approvals(file, root, (List<Object>) m);
    }

    /** TRUE approved, FALSE denied, null no decision. */
    public Boolean decision(String sha256) {
        if (sha256 == null) return null;
        Boolean d = null;
        for (Object o : mods) {
            if (o instanceof Map<?, ?> e && sha256.equalsIgnoreCase(String.valueOf(e.get("jar_hash")))
                && e.get("decision") instanceof Boolean b) d = b;
        }
        return d;
    }

    /** Records a decision (replacing earlier entries for the same hash). Call {@link #save()} to write. */
    public void decide(String modId, Long workshopId, String sha256, boolean allow) {
        mods.removeIf(o -> o instanceof Map<?, ?> e && sha256.equalsIgnoreCase(String.valueOf(e.get("jar_hash"))));
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", modId);
        if (workshopId != null) e.put("workshop_id", workshopId);
        e.put("jar_hash", sha256.toLowerCase(Locale.ROOT));
        e.put("decision", allow);
        e.put("time", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        mods.add(e);
    }

    public void save() throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public Path file() {
        return file;
    }
}
