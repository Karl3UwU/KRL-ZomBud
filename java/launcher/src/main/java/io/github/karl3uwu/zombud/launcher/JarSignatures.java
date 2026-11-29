package io.github.karl3uwu.zombud.launcher;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.karl3uwu.zombud.core.AuthorRegistry;
import io.github.karl3uwu.zombud.core.Resolver;
import io.github.karl3uwu.zombud.core.SigLog;
import io.github.karl3uwu.zombud.core.SteamHttp;
import io.github.karl3uwu.zombud.core.VerifiedKeyCache;
import io.github.karl3uwu.zombud.core.ZbsVerifier;

/**
 * The launcher's {@code .zbs} checks, with krl-core's {@link ZbsVerifier} (the agent uses the same code): the bundled
 * author registry (krl-core carries {@code authors.json} inside KRLLauncher.jar; its own signature is verified), the
 * verified-key cache shared with the agent, and the author's Steam profile. {@link #verifyAll} may use the network:
 * call it off the EDT. Results are kept per jar path and SHA-256 for the launcher's lifetime, except "couldn't be
 * checked" ones, which are tried again on the next launch.
 *
 * <p>Not checked here: the Workshop uploader binding (the agent asks Steam's Workshop API for the uploader; a jar
 * signed by someone other than its uploader still reads as invalid in the game).
 */
public final class JarSignatures {
    private final AuthorRegistry registry;
    private final ZbsVerifier.KeyCache cache;
    private final ZbsVerifier.KeyFetcher fetcher;
    private final Map<String, Resolver.SigInfo> results = new ConcurrentHashMap<>();

    public JarSignatures(AuthorRegistry registry, ZbsVerifier.KeyCache cache, ZbsVerifier.KeyFetcher fetcher) {
        this.registry = registry != null ? registry : AuthorRegistry.EMPTY;
        this.cache = cache != null ? cache : ZbsVerifier.KeyCache.NONE;
        this.fetcher = fetcher;
    }

    /** The real thing: bundled registry, {@code verifiedKeys} file, steamcommunity.com profiles. */
    public static JarSignatures standard(Path verifiedKeysFile, LauncherLog log) {
        SigLog sl = log == null ? SigLog.NONE : new SigLog() {
            @Override
            public void info(String message) {
                log.log(message);
            }

            @Override
            public void warn(String message) {
                log.log("warning: " + message);
            }
        };
        return new JarSignatures(AuthorRegistry.bundled(JarSignatures.class, sl), new VerifiedKeyCache(verifiedKeysFile, sl),
            SteamHttp.ProfileKeys.steam(sl));
    }

    /** No network: registry and cache only; anything else reads "Not verified (offline)". */
    public static JarSignatures offline(AuthorRegistry registry, ZbsVerifier.KeyCache cache) {
        return new JarSignatures(registry, cache, null);
    }

    /** Checks the jars that haven't a result yet. May block on the network (bounded): not on the EDT. */
    public void verifyAll(Collection<Resolver.Jar> jars) {
        for (Resolver.Jar j : jars) {
            String key = key(j.path(), j.sha256());
            if (results.containsKey(key)) continue;
            ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(j.path()), j.sha256(), null,
                registry::keysFor, cache, fetcher);
            Resolver.SigInfo info = toSigInfo(r, registry);
            // a "couldn't be checked" result is kept apart: shown now, checked again by the next verifyAll
            if (info.state() != Resolver.SigState.UNVERIFIED) results.put(key, info);
            else results.put(key + "|transient", info);
        }
    }

    /** What was found for the jar (NOT_CHECKED when {@link #verifyAll} didn't see it). */
    public Resolver.SigInfo lookup(Path jar, String sha256) {
        String key = key(jar, sha256);
        Resolver.SigInfo r = results.get(key);
        if (r == null) r = results.get(key + "|transient");
        return r != null ? r : Resolver.SigInfo.NOT_CHECKED;
    }

    /** Text shown for a signature that couldn't be checked because of a network problem. */
    public static final String NOT_VERIFIED_OFFLINE = "Not verified (offline)";

    static Resolver.SigInfo toSigInfo(ZbsVerifier.Result r, AuthorRegistry registry) {
        return switch (r.kind()) {
            case MISSING -> new Resolver.SigInfo(Resolver.SigState.UNSIGNED, "");
            case VALID -> {
                AuthorRegistry.Author a = r.sid() != null ? registry.authors().get(r.sid()) : null;
                yield new Resolver.SigInfo(Resolver.SigState.VALID, "Signed by " + (a != null && a.name() != null
                    ? a.name() + " (" + r.sid() + ")" : "Steam user " + r.sid()));
            }
            case INVALID, ERROR -> r.unverifiedTransient()
                ? new Resolver.SigInfo(Resolver.SigState.UNVERIFIED, NOT_VERIFIED_OFFLINE + ": " + r.detailedMessage().trim())
                : new Resolver.SigInfo(Resolver.SigState.INVALID, r.notice());
        };
    }

    private static String key(Path jar, String sha256) {
        return jar.toAbsolutePath().normalize() + "|" + (sha256 == null ? "" : sha256.toLowerCase(java.util.Locale.ROOT));
    }
}
