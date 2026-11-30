package io.github.karl3uwu.zombud;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import io.github.karl3uwu.zombud.core.VerifiedKeyCache;

/**
 * The agent's view of {@code verified_author_keys.json} under the config dir: a thin adapter over krl-core's
 * {@link VerifiedKeyCache} (the launcher uses the same file). Keys that actually verified a jar signature, so a
 * previously verified signed mod stays verifiable when the Steam profile can't be fetched (offline, HTTP 429).
 */
final class VerifiedAuthorKeys {
    private VerifiedAuthorKeys() {}

    static final String JSON_FILE_NAME = VerifiedKeyCache.FILE_NAME;

    /** Tests point this at a temp file; {@code null} means {@code <configDir>/verified_author_keys.json}. */
    static volatile Path pathOverride;

    private static VerifiedKeyCache cached;

    static Path jsonPath() {
        Path p = pathOverride;
        return p != null ? p : Agent.configDir().resolve(JSON_FILE_NAME);
    }

    /** The cache for the current path (re-created when the path changes). */
    static synchronized VerifiedKeyCache cache() {
        Path p = jsonPath();
        if (cached == null || !cached.file().equals(p)) cached = new VerifiedKeyCache(p, SteamWorkshop.LOG);
        return cached;
    }

    /** Keys that verified a jar for this author before (lowercase hex), or an empty list. */
    static List<String> get(SteamID64 sid) {
        return sid == null ? Collections.emptyList() : cache().get(sid.value());
    }

    /** Records a key that just verified a jar signed by {@code sid}. No-op if already known. */
    static void remember(SteamID64 sid, String keyHex) {
        if (sid == null || keyHex == null) return;
        cache().remember(sid.value(), keyHex);
    }

    /** Drops the in-memory copy (tests). */
    static synchronized void resetForTests() {
        cached = null;
    }
}
