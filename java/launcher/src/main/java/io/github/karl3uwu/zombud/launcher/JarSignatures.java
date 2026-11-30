package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.karl3uwu.zombud.core.Resolver;
import io.github.karl3uwu.zombud.core.SigLog;
import io.github.karl3uwu.zombud.core.SteamHttp;
import io.github.karl3uwu.zombud.core.VerifiedKeyCache;
import io.github.karl3uwu.zombud.core.WorkshopDetails;
import io.github.karl3uwu.zombud.core.ZbsVerifier;

/**
 * The launcher's {@code .zbs} checks, with krl-core's {@link ZbsVerifier} (the agent uses the same code). There is no
 * author registry: the author's key comes from the verified-key cache shared with the agent, then from their Steam
 * profile ({@code JavaModZBS:<hex>}). For a Workshop mod, the signer must be the item's uploader, looked up with
 * krl-core's {@link WorkshopDetails} (one batched request per {@link #verifyAll}, answers kept for the launcher's
 * lifetime). When the uploader can't be looked up because of a network problem, the binding is skipped, as the agent
 * does, and the note says so.
 *
 * <p>{@link #verifyAll} may use the network: call it off the EDT. Results are kept per jar path and SHA-256 for the
 * launcher's lifetime, except "couldn't be checked" ones (key or uploader), which are tried again on the next launch.
 */
public final class JarSignatures {
    /** Workshop item id to uploader SteamID64; an id missing from the answer (or null) means Steam didn't say. */
    @FunctionalInterface
    public interface UploaderLookup {
        Map<Long, Long> uploaders(Collection<Long> workshopIds) throws IOException;
    }

    /** One jar to check and the Workshop item it was installed from (null for a local mod). */
    public record Target(Resolver.Jar jar, Long workshopId) {}

    /** Text shown for a signature that couldn't be checked because of a network problem. */
    public static final String NOT_VERIFIED_OFFLINE = "Not verified (offline)";
    /** Added to the note when the Workshop uploader couldn't be looked up, so the binding wasn't checked. */
    public static final String UPLOADER_NOT_CHECKED = "uploader not checked (offline)";

    private final ZbsVerifier.KeyCache cache;
    private final ZbsVerifier.KeyFetcher fetcher;
    private final UploaderLookup uploaderLookup;
    private final Map<String, Resolver.SigInfo> results = new ConcurrentHashMap<>();
    /** Workshop id to uploader (empty: Steam answered without one). Only definite answers are kept. */
    private final Map<Long, Optional<Long>> uploaders = new ConcurrentHashMap<>();

    public JarSignatures(ZbsVerifier.KeyCache cache, ZbsVerifier.KeyFetcher fetcher, UploaderLookup uploaderLookup) {
        this.cache = cache != null ? cache : ZbsVerifier.KeyCache.NONE;
        this.fetcher = fetcher;
        this.uploaderLookup = uploaderLookup;
    }

    /** The real thing: {@code verifiedKeys} file, steamcommunity.com profiles, the Steam Workshop API. */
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
        WorkshopDetails.Fetcher details = WorkshopDetails.Fetcher.steam(sl);
        return new JarSignatures(new VerifiedKeyCache(verifiedKeysFile, sl), SteamHttp.ProfileKeys.steam(sl),
            ids -> creators(details.fetch(ids)));
    }

    /** No network: the cache only; anything else reads "Not verified (offline)", uploaders "not checked". */
    public static JarSignatures offline(ZbsVerifier.KeyCache cache) {
        return new JarSignatures(cache, null, null);
    }

    /** Uploader per item from a Workshop details answer (items without a creator are left out). */
    static Map<Long, Long> creators(Map<Long, WorkshopDetails.Item> items) {
        Map<Long, Long> out = new HashMap<>();
        for (WorkshopDetails.Item it : items.values()) {
            if (it.creator() != null) out.put(it.id(), it.creator());
        }
        return out;
    }

    /** Checks the jars that haven't a result yet. May block on the network (bounded): not on the EDT. */
    public void verifyAll(Collection<Target> targets) {
        List<Target> todo = new ArrayList<>();
        for (Target t : targets) {
            if (!results.containsKey(key(t.jar().path(), t.jar().sha256()))) todo.add(t);
        }
        if (todo.isEmpty()) return;
        boolean uploadersReachable = lookUpUploaders(todo);
        for (Target t : todo) {
            Resolver.Jar j = t.jar();
            Long uploader = null;
            boolean uploaderUnchecked = false;
            if (t.workshopId() != null) {
                Optional<Long> u = uploaders.get(t.workshopId());
                if (u != null) uploader = u.orElse(null);
                else uploaderUnchecked = !uploadersReachable; // a signed jar's item is known after a good lookup
            }
            ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(j.path()), j.sha256(), uploader, cache, fetcher);
            Resolver.SigInfo info = toSigInfo(r, uploaderUnchecked);
            String key = key(j.path(), j.sha256());
            // "couldn't be checked" (key or uploader) is kept apart: shown now, checked again by the next verifyAll
            if (info.state() == Resolver.SigState.UNVERIFIED || (uploaderUnchecked && r.valid())) {
                results.put(key + "|transient", info);
            } else {
                results.remove(key + "|transient");
                results.put(key, info);
            }
        }
    }

    /**
     * One batched lookup of the uploaders not known yet, for the signed jars among {@code todo} (unsigned jars need
     * none). False when the lookup failed (offline, timeout, HTTP error); nothing is remembered then.
     */
    private boolean lookUpUploaders(List<Target> todo) {
        if (uploaderLookup == null) return false;
        Set<Long> wanted = new LinkedHashSet<>();
        for (Target t : todo) {
            Long wid = t.workshopId();
            if (wid != null && !uploaders.containsKey(wid) && Files.isRegularFile(ZbsVerifier.zbsPathFor(t.jar().path()))) {
                wanted.add(wid);
            }
        }
        if (wanted.isEmpty()) return true;
        Map<Long, Long> found;
        try {
            found = uploaderLookup.uploaders(wanted);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        for (Long wid : wanted) uploaders.put(wid, Optional.ofNullable(found == null ? null : found.get(wid)));
        return true;
    }

    /** What was found for the jar (NOT_CHECKED when {@link #verifyAll} didn't see it). */
    public Resolver.SigInfo lookup(Path jar, String sha256) {
        String key = key(jar, sha256);
        Resolver.SigInfo r = results.get(key);
        if (r == null) r = results.get(key + "|transient");
        return r != null ? r : Resolver.SigInfo.NOT_CHECKED;
    }

    static Resolver.SigInfo toSigInfo(ZbsVerifier.Result r, boolean uploaderUnchecked) {
        String uploaderNote = uploaderUnchecked ? "; " + UPLOADER_NOT_CHECKED : "";
        return switch (r.kind()) {
            case MISSING -> new Resolver.SigInfo(Resolver.SigState.UNSIGNED, "");
            case VALID -> new Resolver.SigInfo(Resolver.SigState.VALID, "Signed by Steam user " + r.sid() + uploaderNote);
            case INVALID, ERROR -> r.unverifiedTransient()
                ? new Resolver.SigInfo(Resolver.SigState.UNVERIFIED,
                    NOT_VERIFIED_OFFLINE + uploaderNote + ": " + r.detailedMessage().trim())
                : new Resolver.SigInfo(Resolver.SigState.INVALID, r.notice());
        };
    }

    private static String key(Path jar, String sha256) {
        return jar.toAbsolutePath().normalize() + "|" + (sha256 == null ? "" : sha256.toLowerCase(Locale.ROOT));
    }
}
