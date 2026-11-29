package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.google.gson.annotations.SerializedName;

/**
 * Persistent Java-mod JAR allow/deny decisions under {@code ~/.krl_zombud/}.
 * JSON shape:
 * {
 *   "formatVersion": 2,
 *   "mods": [
 *     {
 *       "id": "ZBetterModList",
 *       "workshop_id": 3709229404,
 *       "jar_hash": "c180d888eac78369a58dd266e98095ca7e86e16533294ee43ec750e729827064",
 *       "decision": true,
 *       "time": "2026-04-01T12:34:56Z",
 *       "author_id": 76561198043849998
 *     }
 *     // "load_as_unsigned": true marks an allow the user gave explicitly to a jar whose .zbs signature was
 *     // invalid ("load anyway as unsigned"). Only such an entry lets an invalid-signature jar load; a plain
 *     // allow of the same hash (no key, or false) does not. Omitted for normal decisions.
 *   ]
 * }
 */
public final class ModApprovalsStore {

    public static final String JSON_FILE_NAME = "mod_approvals.json";
    public static final String LEGACY_TXT_FILE_NAME = "java_mod_approvals.txt";
    private static final int FORMAT_VERSION = 2;

    private ModApprovalsStore() {}

    /** Root JSON structure. */
    public static final class FileData {
        @SerializedName("formatVersion")
        public int formatVersion = FORMAT_VERSION;

        @SerializedName("mods")
        public List<ModEntry> mods = new ArrayList<>();
    }

    /** A single mod approval entry. */
    public static final class ModEntry {
        @SerializedName("id")
        public String id = "";
        
        @SerializedName("workshop_id")
        public WorkshopItemID workshopId;
        
        @SerializedName("jar_hash")
        public String jarHash;
        
        @SerializedName("decision")
        public boolean decision;
        
        @SerializedName("time")
        public String time;
        
        @SerializedName("author_id")
        public SteamID64 authorId;

        /** true: explicit "load anyway as unsigned" allow of a jar with an invalid signature; null otherwise. */
        @SerializedName("load_as_unsigned")
        public Boolean loadAsUnsigned;

        public ModEntry() {}

        public boolean isLoadAsUnsigned() {
            return decision && Boolean.TRUE.equals(loadAsUnsigned);
        }

        public ModEntry(String id, WorkshopItemID workshopId, String jarHash, boolean decision, String time, SteamID64 authorId) {
            this.id = id != null ? id : "";
            this.workshopId = workshopId;
            this.jarHash = jarHash;
            this.decision = decision;
            this.time = time;
            this.authorId = authorId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ModEntry other)) return false;
            return decision == other.decision
                && Objects.equals(id, other.id)
                && Objects.equals(workshopId, other.workshopId)
                && Objects.equals(jarHash, other.jarHash)
                && Objects.equals(authorId, other.authorId)
                && isLoadAsUnsigned() == other.isLoadAsUnsigned();
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, workshopId, jarHash, decision, authorId, isLoadAsUnsigned());
        }
    }

    static Path jsonPath() {
        return Agent.configDir().resolve(JSON_FILE_NAME);
    }

    static Path legacyTxtPath() {
        return Agent.configDir().resolve(LEGACY_TXT_FILE_NAME);
    }

    static FileData load() {
        Path jp = jsonPath();
        Path leg = legacyTxtPath();
        FileData data = new FileData();
        try {
            if (Files.exists(jp)) {
                String json = Files.readString(jp, StandardCharsets.UTF_8);
                if (json != null && !json.trim().isEmpty()) {
                    FileData loaded = KrlGson.PRETTY.fromJson(json, FileData.class);
                    if (loaded != null) {
                        data = loaded;
                        if (data.mods == null) data.mods = new ArrayList<>();
                        Logger.info("Java mod approvals read from " + jp + ": " + data.mods.size() + " mod(s)");
                    }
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

    static void save(FileData data) {
        try {
            Path jp = jsonPath();
            Files.createDirectories(jp.getParent());
            Utils.writeFileAtomic(jp, KrlGson.PRETTY.toJson(data), StandardCharsets.UTF_8);
            Logger.info("Java mod approvals written to " + jp + ": " + data.mods.size() + " mod(s)");
        } catch (Exception e) {
            Logger.error("Could not save Java mod approvals: " + e);
        }
    }
}
