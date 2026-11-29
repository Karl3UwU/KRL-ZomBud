package io.github.karl3uwu.zombud;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;

/**
 * Local cache of Ed25519 author keys ({@code JavaModZBS:...}) that actually verified a jar signature, stored in
 * {@code verified_author_keys.json} under the config dir. Lets a previously verified signed mod stay verifiable when
 * the Steam profile can't be fetched (offline, HTTP 429). A key is only added after a successful Ed25519 verify.
 */
final class VerifiedAuthorKeys {
    private VerifiedAuthorKeys() {}

    static final String JSON_FILE_NAME = "verified_author_keys.json";
    private static final Pattern KEY_HEX = Pattern.compile("^[0-9a-f]{64}$");

    /** On-disk format. */
    static final class FileData {
        int format_version = 1;
        /** SteamID64 (decimal string) to lowercase key hexes. */
        Map<String, List<String>> authors = new LinkedHashMap<>();
    }

    /** Tests point this at a temp file; {@code null} means {@code <configDir>/verified_author_keys.json}. */
    static volatile Path pathOverride;

    private static FileData cached;
    private static Path cachedPath;

    static Path jsonPath() {
        Path p = pathOverride;
        return p != null ? p : Agent.configDir().resolve(JSON_FILE_NAME);
    }

    /** Keys that verified a jar for this author before (lowercase hex), or an empty list. */
    static synchronized List<String> get(SteamID64 sid) {
        if (sid == null) return Collections.emptyList();
        List<String> keys = data().authors.get(sid.toString());
        return keys == null ? Collections.emptyList() : List.copyOf(keys);
    }

    /** Records a key that just verified a jar signed by {@code sid}. No-op if already known. */
    static synchronized void remember(SteamID64 sid, String keyHex) {
        if (sid == null || keyHex == null) return;
        String k = keyHex.trim().toLowerCase(Locale.ROOT);
        if (!KEY_HEX.matcher(k).matches()) return;
        FileData d = data();
        List<String> keys = d.authors.computeIfAbsent(sid.toString(), x -> new ArrayList<>());
        if (keys.contains(k)) return;
        keys.add(k);
        Path p = jsonPath();
        try {
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Utils.writeFileAtomic(p, KrlGson.PRETTY.toJson(d), StandardCharsets.UTF_8);
            Logger.info("Remembered verified signing key for author " + sid + " in " + p.getFileName());
        } catch (Exception e) {
            Logger.warn("Could not save " + p + ": " + e);
        }
    }

    /** Drops the in-memory copy (tests). */
    static synchronized void resetForTests() {
        cached = null;
        cachedPath = null;
    }

    private static FileData data() {
        Path p = jsonPath();
        if (cached != null && p.equals(cachedPath)) return cached;
        FileData d = null;
        try {
            if (Files.isRegularFile(p)) {
                String json = Files.readString(p, StandardCharsets.UTF_8);
                if (!json.isBlank()) d = KrlGson.PRETTY.fromJson(json, FileData.class);
            }
        } catch (Exception e) {
            Logger.warn("Could not read " + p + ", ignoring it: " + e);
        }
        if (d == null) d = new FileData();
        if (d.authors == null) d.authors = new LinkedHashMap<>();
        // Keep only well-formed entries.
        Map<String, List<String>> clean = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : d.authors.entrySet()) {
            if (e.getKey() == null || !e.getKey().matches("\\d{17}") || e.getValue() == null) continue;
            List<String> keys = new ArrayList<>();
            for (String k : e.getValue()) {
                if (k == null) continue;
                String kk = k.trim().toLowerCase(Locale.ROOT);
                if (KEY_HEX.matcher(kk).matches() && !keys.contains(kk)) keys.add(kk);
            }
            if (!keys.isEmpty()) clean.put(e.getKey(), keys);
        }
        d.authors = clean;
        cached = d;
        cachedPath = p;
        return d;
    }
}
