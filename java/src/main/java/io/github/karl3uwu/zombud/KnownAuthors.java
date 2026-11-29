package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.karl3uwu.zombud.core.AuthorRegistry;

/**
 * The known-authors registry, as the agent uses it: a thin adapter over krl-core's {@link AuthorRegistry}, which
 * reads only the bundled copy of {@code authors.json} ({@value #BUNDLED_RESOURCE}, carried by krl-core inside this
 * jar) and verifies its Ed25519 signature. Nothing is fetched from the network. If the copy is missing or wrongly
 * signed, the registry is empty; authors who aren't in it are simply unknown, which never makes a mod trusted.
 */
public final class KnownAuthors {
    /** Classpath location of the bundled registry (copied byte-for-byte from the repo root at build time). */
    public static final String BUNDLED_RESOURCE = AuthorRegistry.BUNDLED_RESOURCE;

    /** Ed25519 public key that signs authors.json. */
    static final String AUTHORS_PUBKEY_HEX = AuthorRegistry.PUBKEY_HEX;

    public static final class AuthorEntry {
        public SteamID64 id;
        public String name;
        public List<String> keys;
    }

    private KnownAuthors() {}

    /** The agent's logger, for the signature code in krl-core. */
    static final io.github.karl3uwu.zombud.core.SigLog LOG = new io.github.karl3uwu.zombud.core.SigLog() {
        @Override
        public void info(String message) {
            Logger.info(message);
        }

        @Override
        public void warn(String message) {
            Logger.warn(message);
        }
    };

    /** The bundled registry, verified (empty when missing, unreadable or wrongly signed). */
    static AuthorRegistry registry() {
        return AuthorRegistry.bundled(KnownAuthors.class, LOG);
    }

    /**
     * Loads the bundled registry and verifies its signature.
     * Returns an empty map if the resource is missing, unreadable or wrongly signed.
     */
    public static Map<SteamID64, AuthorEntry> loadAuthors() {
        return toEntries(registry());
    }

    static Map<SteamID64, AuthorEntry> toEntries(AuthorRegistry registry) {
        Map<SteamID64, AuthorEntry> out = new LinkedHashMap<>();
        for (AuthorRegistry.Author a : registry.authors().values()) {
            AuthorEntry e = new AuthorEntry();
            e.id = new SteamID64(a.id());
            e.name = a.name();
            e.keys = new ArrayList<>(a.keys());
            out.put(e.id, e);
        }
        return out;
    }

    public static Map<SteamID64, String> loadSteamIdToDisplayName() {
        Map<SteamID64, String> out = new LinkedHashMap<>();
        for (Map.Entry<SteamID64, AuthorEntry> entry : loadAuthors().entrySet()) {
            AuthorEntry author = entry.getValue();
            if (author != null && !Utils.isBlank(author.name)) {
                out.put(entry.getKey(), author.name);
            }
        }
        return out;
    }

    public static List<AuthorEntry> loadAuthorEntries() {
        return new ArrayList<>(loadAuthors().values());
    }

    /** Verifies the Ed25519 signature embedded in an authors.json body (see {@link AuthorRegistry}). */
    static boolean verifySignature(String body) {
        return AuthorRegistry.verifySignature(body, LOG);
    }

    static String readBundledBody() {
        return AuthorRegistry.readResource(KnownAuthors.class, LOG);
    }
}
