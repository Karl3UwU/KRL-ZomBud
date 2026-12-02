package io.github.karl3uwu.zombud.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies {@code <jar>.zbs} sidecars (Ed25519, see {@code doc/ModSigning.md}). Shared by the agent and the launcher
 * so both classify a jar the same way.
 *
 * <pre>
 * ZBS
 * SteamID64:&lt;17 digits&gt;
 * Signature:&lt;128 hex&gt;      over "ZBS:" + steamId + ":" + lowercase sha256 of the jar
 * </pre>
 *
 * <p>There is no central author registry. Where the author's key comes from, in order: keys that verified this
 * author's jars before ({@link KeyCache}, {@code verified_author_keys.json}), then the author's Steam profile
 * ({@code JavaModZBS:<64 hex>}, {@link KeyFetcher}). A key from the profile that verifies is remembered in the cache.
 * For a Workshop mod whose uploader is known, the signer must be that uploader.
 */
public final class ZbsVerifier {
    private ZbsVerifier() {}

    private static final Pattern LINE_STEAM_ID = Pattern.compile("^SteamID64:(\\d{17})$");
    private static final Pattern LINE_SIGNATURE = Pattern.compile("^Signature:([0-9a-fA-F]{128})$");

    /** Fetches an author's {@code JavaModZBS:} keys (lower case hex); throws on any network problem. */
    public interface KeyFetcher {
        List<String> fetch(long steamId) throws IOException;
    }

    /** Keys that verified a jar of this author before. */
    public interface KeyCache {
        List<String> get(long steamId);

        void remember(long steamId, String keyHex);

        KeyCache NONE = new KeyCache() {
            @Override
            public List<String> get(long steamId) {
                return List.of();
            }

            @Override
            public void remember(long steamId, String keyHex) {}
        };
    }

    public enum Kind {
        /** Verifies against the author's key. */
        VALID,
        /** No {@code .zbs} next to the jar (unsigned). */
        MISSING,
        /** The signature does not verify or the {@code .zbs} is malformed. */
        INVALID,
        /** Could not be checked: see {@link Result#transientFailure()}. */
        ERROR
    }

    /**
     * @param sid              the signer from the {@code .zbs}, null when it couldn't be read
     * @param shortMessage     short text for compact UI cells
     * @param detailedMessage  longer text for tooltips and logs
     * @param keys             the keys that were tried (lower case hex)
     * @param transientFailure {@link Kind#ERROR} only: a temporary network problem (offline, timeout, HTTP 429/5xx),
     *                         not bad data
     */
    public record Result(Kind kind, Long sid, String shortMessage, String detailedMessage, List<String> keys,
                         boolean transientFailure) {
        public Result {
            shortMessage = shortMessage != null ? shortMessage : "";
            detailedMessage = detailedMessage != null ? detailedMessage : "";
            keys = keys == null ? List.of() : List.copyOf(keys);
        }

        static Result valid(Long sid, List<String> keys) {
            return new Result(Kind.VALID, sid, "", "", keys, false);
        }

        static Result missing(String message) {
            return new Result(Kind.MISSING, null, "Missing signature file.", message, List.of(), false);
        }

        static Result invalid(Long sid, String message, List<String> keys) {
            return new Result(Kind.INVALID, sid, "Invalid signature.", message, keys, false);
        }

        static Result error(Long sid, String message, List<String> keys, boolean transientFailure) {
            return new Result(Kind.ERROR, sid, "Could not verify signature.", message, keys, transientFailure);
        }

        public boolean valid() {
            return kind == Kind.VALID;
        }

        /** Could not be checked because of a temporary network problem: the normal approval rules apply. */
        public boolean unverifiedTransient() {
            return kind == Kind.ERROR && transientFailure;
        }

        /**
         * A signed jar whose signature is genuinely invalid: it does not verify, the {@code .zbs} is malformed, the
         * signer isn't the uploader, or the author's profile loads but has no key. Same rule as the agent's
         * {@code ModApprovals.zbsInvalidSignature}.
         */
        public boolean signatureInvalid() {
            return kind == Kind.INVALID || (kind == Kind.ERROR && !transientFailure);
        }

        /** Short and detailed message on two lines (or one when they are the same / one is empty). */
        public String notice() {
            String s = shortMessage.trim(), d = detailedMessage.trim();
            if (s.isEmpty()) return d;
            if (d.isEmpty() || s.equals(d)) return s;
            return s + "\n" + d;
        }
    }

    /** {@code <jar>.zbs}. */
    public static Path zbsPathFor(Path jar) {
        return jar.resolveSibling(jar.getFileName().toString() + ".zbs");
    }

    /** What a {@code .zbs} says. */
    public record Parsed(long sid, byte[] signature) {}

    public static Parsed parse(Path zbsPath) throws IOException {
        try (BufferedReader r = Files.newBufferedReader(zbsPath, StandardCharsets.UTF_8)) {
            String l1 = r.readLine(), l2 = r.readLine(), l3 = r.readLine();
            if (l1 == null || l2 == null || l3 == null) {
                throw new IOException("Expected at least 3 lines (ZBS, SteamID64, Signature)");
            }
            if (!"ZBS".equals(l1.trim())) throw new IOException("First line must be ZBS");
            Matcher m2 = LINE_STEAM_ID.matcher(l2.trim());
            if (!m2.matches()) throw new IOException("Second line must be SteamID64:<17 dec>");
            Matcher m3 = LINE_SIGNATURE.matcher(l3.trim());
            if (!m3.matches()) throw new IOException("Third line must be Signature:<128 hex>");
            try {
                return new Parsed(Long.parseLong(m2.group(1)), HexFormat.of().parseHex(m3.group(1)));
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid signature hex: " + e.getMessage());
            }
        }
    }

    /** The signed message: {@code "ZBS:" + steamId + ":" + lowercase sha256 hex}. */
    public static byte[] canonicalMessage(long sid, String jarSha256Hex) {
        return ("ZBS:" + sid + ":" + jarSha256Hex.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @param zbsPath      the sidecar (missing: {@link Kind#MISSING})
     * @param jarSha256Hex the jar's SHA-256 (any case)
     * @param uploaderId   the Workshop item's uploader when known; the signer must be them. Null skips the check.
     * @param cache        keys that verified this author before (null: none)
     * @param fetcher      the author's Steam profile keys (null: no network, counts as a temporary failure)
     */
    public static Result verify(Path zbsPath, String jarSha256Hex, Long uploaderId, KeyCache cache, KeyFetcher fetcher) {
        if (zbsPath == null || !Files.isRegularFile(zbsPath)) {
            return Result.missing("Missing .zbs file next to JAR: " + zbsPath);
        }
        Parsed p;
        try {
            p = parse(zbsPath);
        } catch (IOException e) {
            return Result.invalid(null, "Could not read .zbs: " + e.getMessage(), List.of());
        }
        long sid = p.sid();
        if (uploaderId != null && uploaderId != sid) {
            return Result.invalid(sid, "Declared SteamID64 does not match Workshop item uploader.", List.of());
        }
        byte[] msg = canonicalMessage(sid, jarSha256Hex);
        if (cache == null) cache = KeyCache.NONE;

        // Keys that verified a jar from this author before: lets signed mods load offline / under Steam 429.
        List<String> cached = normalizeKeys(cache.get(sid));
        if (!cached.isEmpty()) {
            Result r = verifyWithKeys(sid, p.signature(), msg, cached, "verified key cache", null);
            if (r.valid()) return r;
        }

        List<String> profile;
        try {
            if (fetcher == null) throw new IOException("no network lookup available");
            profile = fetcher.fetch(sid);
        } catch (Exception e) {
            if (!cached.isEmpty()) {
                // We hold a key known to be this author's, and the signature does not match it.
                return Result.invalid(sid, "Invalid signature — JAR may have been tampered with "
                    + "(does not match the author's previously verified key; Steam profile unavailable: "
                    + e.getMessage() + ").", cached);
            }
            return Result.error(sid, "Could not load the author's key from Steam: " + e.getMessage(), List.of(), true);
        }
        if (profile == null || profile.isEmpty()) {
            return Result.error(sid, "Could not find JavaModZBS:<64 hex> on Steam profile — add it to your profile summary.",
                List.of(), false);
        }
        return verifyWithKeys(sid, p.signature(), msg, normalizeKeys(profile), "Steam profile", cache);
    }

    /** Trimmed, lower case, without duplicates or blanks. */
    static List<String> normalizeKeys(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String k : raw) {
            if (k != null && !k.trim().isEmpty()) keys.add(k.trim().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(keys);
    }

    /** Ed25519-verifies {@code msg} against each key; on success records the matching key in {@code remember}. */
    private static Result verifyWithKeys(long sid, byte[] sig, byte[] msg, List<String> pubHexes, String keySource,
                                         KeyCache remember) {
        try {
            HexFormat hex = HexFormat.of();
            for (String pubHex : pubHexes) {
                byte[] pubRaw;
                try {
                    pubRaw = hex.parseHex(pubHex);
                } catch (Exception e) {
                    return Result.error(sid, "Invalid JavaModZBS hex in " + keySource + ".", pubHexes, false);
                }
                if (pubRaw.length != 32) {
                    return Result.error(sid, "JavaModZBS in " + keySource + " must be 64 hex chars (32-byte Ed25519 public key).",
                        pubHexes, false);
                }
                if (Ed25519.verify(pubRaw, msg, sig)) {
                    if (remember != null) remember.remember(sid, pubHex);
                    return Result.valid(sid, pubHexes);
                }
            }
            return Result.invalid(sid, "Invalid signature — JAR may have been tampered with.", pubHexes);
        } catch (Exception e) {
            return Result.error(sid, e.getMessage(), pubHexes, false);
        }
    }
}
