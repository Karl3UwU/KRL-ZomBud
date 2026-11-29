package io.github.karl3uwu.zombud.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Ed25519 author keys ({@code JavaModZBS:...}) that actually verified a jar signature, in
 * {@code ~/.krl_zombud/verified_author_keys.json}. Lets a previously verified signed mod stay verifiable when the
 * Steam profile can't be fetched (offline, HTTP 429). A key is only added after a successful verify. The agent and
 * the launcher share the file.
 *
 * <pre>{"format_version": 1, "authors": {"76561198000000000": ["&lt;64 hex&gt;"]}}</pre>
 */
public final class VerifiedKeyCache implements ZbsVerifier.KeyCache {
    public static final String FILE_NAME = "verified_author_keys.json";
    private static final Pattern KEY_HEX = Pattern.compile("^[0-9a-f]{64}$");

    private final Path file;
    private final SigLog log;
    private Map<String, List<String>> data;

    public VerifiedKeyCache(Path file, SigLog log) {
        this.file = file;
        this.log = log != null ? log : SigLog.NONE;
    }

    /** {@code <home>/.krl_zombud/verified_author_keys.json}. */
    public static Path defaultFile(Path home) {
        return home.resolve(".krl_zombud").resolve(FILE_NAME);
    }

    public Path file() {
        return file;
    }

    @Override
    public synchronized List<String> get(long steamId) {
        List<String> keys = data().get(Long.toString(steamId));
        return keys == null ? List.of() : List.copyOf(keys);
    }

    @Override
    public synchronized void remember(long steamId, String keyHex) {
        if (keyHex == null) return;
        String k = keyHex.trim().toLowerCase(Locale.ROOT);
        if (!KEY_HEX.matcher(k).matches()) return;
        List<String> keys = data().computeIfAbsent(Long.toString(steamId), x -> new ArrayList<>());
        if (keys.contains(k)) return;
        keys.add(k);
        try {
            if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("format_version", 1L);
            root.put("authors", data);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            log.info("Remembered verified signing key for author " + steamId + " in " + file.getFileName());
        } catch (Exception e) {
            log.warn("Could not save " + file + ": " + e);
        }
    }

    /** Reads the file once; malformed entries are dropped, an unreadable file counts as empty. */
    private Map<String, List<String>> data() {
        if (data != null) return data;
        Map<String, List<String>> clean = new LinkedHashMap<>();
        try {
            if (Files.isRegularFile(file)) {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                if (!json.isBlank()) {
                    Object authors = Json.parseObject(json.startsWith("﻿") ? json.substring(1) : json).get("authors");
                    if (authors instanceof Map<?, ?> m) {
                        for (var e : m.entrySet()) {
                            String sid = String.valueOf(e.getKey());
                            if (!sid.matches("\\d{17}") || !(e.getValue() instanceof List<?> list)) continue;
                            List<String> keys = new ArrayList<>();
                            for (Object o : list) {
                                if (!(o instanceof String s)) continue;
                                String kk = s.trim().toLowerCase(Locale.ROOT);
                                if (KEY_HEX.matcher(kk).matches() && !keys.contains(kk)) keys.add(kk);
                            }
                            if (!keys.isEmpty()) clean.put(sid, keys);
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Could not read " + file + ", ignoring it: " + e);
        }
        data = clean;
        return data;
    }
}
