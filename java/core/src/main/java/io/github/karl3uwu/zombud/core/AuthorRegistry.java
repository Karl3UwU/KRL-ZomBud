package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The known-authors registry: SteamID64 to display name and Ed25519 {@code .zbs} public keys.
 *
 * <p>Read only from a bundled copy of {@code authors.json} (a classpath resource, {@value #BUNDLED_RESOURCE}, which
 * krl-core's jar carries byte for byte, so the agent jar and the launcher jar both have it) or from a file. Nothing
 * is fetched from the network. If the copy is missing or its signature does not verify, the registry is empty.
 * Authors who are not in it are simply unknown, which never makes a mod trusted.
 *
 * <p>File format: a JSON object with {@code updated_at}, {@code authors} ({@code id}, {@code name}, {@code keys}) and
 * {@code signature}. The signature is Ed25519 over {@code "ZBAuthors:" + sha256hex(body with the signature value
 * cleared to "")}, verified against {@link #PUBKEY_HEX}.
 */
public final class AuthorRegistry {
    /** Classpath location of the bundled registry. */
    public static final String BUNDLED_RESOURCE = "/authors.json";

    /** Ed25519 key that signs authors.json (built into the jar). */
    public static final String PUBKEY_HEX = "c0fe7daaa1fbd1ee54096d96669a7bbb10cd0a2ad08949d664d4804c50e34db1";

    private static final Pattern SIG_PATTERN = Pattern.compile("(\"signature\"\\s*:\\s*\")([0-9a-fA-F]*)(\")");

    public record Author(long id, String name, List<String> keys) {
        public Author {
            keys = keys == null ? List.of() : List.copyOf(keys);
        }
    }

    public static final AuthorRegistry EMPTY = new AuthorRegistry(Map.of());

    private final Map<Long, Author> authors;

    private AuthorRegistry(Map<Long, Author> authors) {
        this.authors = Collections.unmodifiableMap(new LinkedHashMap<>(authors));
    }

    /** A registry from already trusted entries (tests, adapters). */
    public static AuthorRegistry of(Map<Long, Author> authors) {
        return new AuthorRegistry(authors);
    }

    /** The bundled copy next to {@code anchor}'s classes, verified; empty when missing or wrongly signed. */
    public static AuthorRegistry bundled(Class<?> anchor, SigLog log) {
        String body = readResource(anchor, log);
        if (body == null) {
            log.warn("authors.json: not bundled; known authors list is empty");
            return EMPTY;
        }
        return fromBody(body, log);
    }

    /** The bundled copy in krl-core's jar. */
    public static AuthorRegistry bundled(SigLog log) {
        return bundled(AuthorRegistry.class, log);
    }

    /** A file, verified; empty when unreadable or wrongly signed. */
    public static AuthorRegistry fromFile(Path file, SigLog log) {
        try {
            return fromBody(Files.readString(file, StandardCharsets.UTF_8), log);
        } catch (IOException e) {
            log.warn("Could not read " + file + ": " + e.getMessage());
            return EMPTY;
        }
    }

    /** {@code body} verified against {@link #PUBKEY_HEX}; empty when the signature fails. */
    public static AuthorRegistry fromBody(String body, SigLog log) {
        return fromBody(body, PUBKEY_HEX, log);
    }

    /** As {@link #fromBody(String, SigLog)} with another signing key (tests). */
    static AuthorRegistry fromBody(String body, String pubKeyHex, SigLog log) {
        if (!verifySignature(body, pubKeyHex, log)) {
            log.warn("authors.json: invalid signature, ignoring it");
            return EMPTY;
        }
        return new AuthorRegistry(parse(body, log));
    }

    /** The raw text of the bundled resource next to {@code anchor}, or null. */
    public static String readResource(Class<?> anchor, SigLog log) {
        try (InputStream in = anchor.getResourceAsStream(BUNDLED_RESOURCE)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("Could not read bundled authors.json: " + e.getMessage());
            return null;
        }
    }

    public static boolean verifySignature(String body, SigLog log) {
        return verifySignature(body, PUBKEY_HEX, log);
    }

    /**
     * Canonical form: the raw body with the signature hex value replaced by {@code ""}. Signed payload:
     * {@code "ZBAuthors:" + sha256hex(canonical UTF-8 bytes)}.
     */
    static boolean verifySignature(String body, String pubKeyHex, SigLog log) {
        if (body == null) return false;
        Matcher m = SIG_PATTERN.matcher(body);
        if (!m.find()) {
            log.warn("authors.json: no 'signature' field found");
            return false;
        }
        String sigHex = m.group(2);
        if (sigHex.length() != 128) {
            log.warn("authors.json: signature wrong length (" + sigHex.length() + "), expected 128 hex chars");
            return false;
        }
        String canonical = m.replaceFirst("$1$3");
        try {
            HexFormat hex = HexFormat.of();
            String hashHex = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
            byte[] msg = ("ZBAuthors:" + hashHex).getBytes(StandardCharsets.UTF_8);
            boolean ok = Ed25519.verify(hex.parseHex(pubKeyHex), msg, hex.parseHex(sigHex));
            if (!ok) log.warn("authors.json: signature verification failed");
            return ok;
        } catch (Exception e) {
            log.warn("authors.json: signature verification error: " + e.getMessage());
            return false;
        }
    }

    private static Map<Long, Author> parse(String body, SigLog log) {
        Map<Long, Author> out = new LinkedHashMap<>();
        try {
            Object authors = Json.parseObject(body.startsWith("﻿") ? body.substring(1) : body).get("authors");
            if (!(authors instanceof List<?> list)) return out;
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> a)) continue;
                Long id = asId(a.get("id"));
                if (id == null) continue;
                List<String> keys = new ArrayList<>();
                if (a.get("keys") instanceof List<?> ks) for (Object k : ks) if (k instanceof String s) keys.add(s);
                out.put(id, new Author(id, a.get("name") instanceof String s ? s : null, keys));
            }
        } catch (RuntimeException e) {
            log.warn("Failed to parse authors.json: " + e.getMessage());
        }
        return out;
    }

    private static Long asId(Object o) {
        if (o instanceof Long l) return l;
        if (o instanceof String s && s.trim().matches("\\d{1,19}")) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    public Map<Long, Author> authors() {
        return authors;
    }

    public boolean isEmpty() {
        return authors.isEmpty();
    }

    /** The author's keys, trimmed, lower case, without duplicates or blanks; empty for an unknown author. */
    public List<String> keysFor(long steamId) {
        return normalizeKeys(authors.get(steamId) == null ? null : authors.get(steamId).keys());
    }

    public static List<String> normalizeKeys(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String k : raw) {
            if (k != null && !k.trim().isEmpty()) keys.add(k.trim().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(keys);
    }
}
