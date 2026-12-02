package io.github.karl3uwu.zombud;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.Set;

import io.github.karl3uwu.zombud.core.SigLog;
import io.github.karl3uwu.zombud.core.SteamHttp;
import io.github.karl3uwu.zombud.core.WorkshopDetails;

/**
 * The agent's Steam access: Workshop item details (ban status, uploader) through krl-core's {@link WorkshopDetails}
 * (the launcher uses the same code), author profile keys through {@link SteamHttp}, and an in-memory response cache.
 */
public final class SteamWorkshop {
    public static final String PZ_APP_ID = "108600";

    /** The agent's logger, for the Steam and signature code in krl-core. */
    static final SigLog LOG = new SigLog() {
        @Override
        public void info(String message) {
            Logger.info(message);
        }

        @Override
        public void warn(String message) {
            Logger.warn(message);
        }
    };

    /** Strongly-typed Steam account id. */
    public static record SteamID64(long value) {
        public SteamID64(String s) { this(Long.parseLong(s)); }
        @Override public String toString() { return Long.toString(value); }
    }

    /** Strongly-typed Steam Workshop item id ({@code publishedfileid}). */
    public static record WorkshopItemID(long value) {}

    public static String authorProfileUrl(SteamID64 steamId) {
        return steamId != null
            ? "https://steamcommunity.com/profiles/" + steamId.value() + "/"
            : "";
    }

    public static String authorWorkshopUrl(SteamID64 steamId) {
        return steamId != null
            ? "https://steamcommunity.com/profiles/" + steamId.value() + "/myworkshopfiles/?appid=" + PZ_APP_ID
            : "";
    }

    public static String workshopItemUrl(WorkshopItemID workshopItemId) {
        return workshopItemId != null
            ? "https://steamcommunity.com/sharedfiles/filedetails/?id=" + workshopItemId.value()
            : "";
    }

    private static final int BATCH_SIZE = WorkshopDetails.BATCH_SIZE;
    public  static final int DEFAULT_TIMEOUT = 5;

    private record CachedResponse(String body, long expireAt) {
        boolean isExpired() { return System.currentTimeMillis() > expireAt; }
    }
    static final int HTTP_CACHE_TTL_S = parseHttpCacheTTL();
    private static final ConcurrentHashMap<String, CachedResponse> HTTP_CACHE = new ConcurrentHashMap<>();

    private static int parseHttpCacheTTL() {
        return Math.max(0, Agent.getArgInt("http_cache_ttl", 3600));
    }

    static String getCachedBody(String url, String requestBody) {
        if (HTTP_CACHE_TTL_S <= 0) return null;
        CachedResponse r = HTTP_CACHE.get(url + "\0" + requestBody);
        return (r != null && !r.isExpired()) ? r.body() : null;
    }

    static void putCachedBody(String url, String requestBody, String body) {
        if (HTTP_CACHE_TTL_S <= 0) return;
        HTTP_CACHE.put(url + "\0" + requestBody, new CachedResponse(body, System.currentTimeMillis() + HTTP_CACHE_TTL_S * 1000L));
    }

    static final Duration HTTP_TIMEOUT = parseHttpTimeout();
    private static HttpClient httpClient;

    /**
     * Hard overall deadline for one Steam HTTP exchange (connect, headers and body). The JDK request timeout only
     * covers the time until the response headers arrive, so a stalled body or stuck stream could otherwise block
     * the game thread forever (upstream issue #153). Package-visible so tests can shorten it.
     */
    static volatile Duration requestDeadline = HTTP_TIMEOUT;

    /** Longest total wait spent honouring {@code Retry-After} on HTTP 429/503 (one retry at most). */
    static volatile Duration maxRetryWait = Duration.ofSeconds(3);

    /** Base URL for GetPublishedFileDetails; package-visible for tests. */
    static volatile String publishedFileDetailsUrl = WorkshopDetails.DEFAULT_URL;

    /** Base URL for fetching author profile pages (key lookup); package-visible for tests. */
    static volatile String profileBaseUrl = "https://steamcommunity.com/profiles/";

    /** Built lazily: HttpClient creation opens a Selector, which can fail on some platforms (e.g. Wine/Proton) and must not break class init. */
    static synchronized HttpClient http() throws IOException {
        if (httpClient == null) {
            httpClient = SteamHttp.newClient(HTTP_TIMEOUT); // HTTP/1.1 only: a stuck h2 stream is what hung #153
        }
        return httpClient;
    }

    /** Replaces the shared client (tests); {@code null} rebuilds the default one on next use. */
    static synchronized void setHttpClientForTests(HttpClient client) {
        httpClient = client;
    }

    /** URL of the author profile page that is fetched for {@code JavaModZBS:} keys. */
    static String profileFetchUrl(SteamID64 steamId) {
        return profileBaseUrl + steamId.value() + "/";
    }

    /**
     * Sends {@code req} with a hard overall deadline ({@link #requestDeadline}); see krl-core's {@link SteamHttp}.
     * On timeout the exchange is cancelled and an {@link IOException} is thrown.
     */
    static HttpResponse<String> sendBounded(HttpRequest req, HttpResponse.BodyHandler<String> handler)
            throws IOException, InterruptedException {
        return SteamHttp.sendBounded(http(), req, handler, requestDeadline);
    }

    /** {@link #sendBounded} plus one retry on HTTP 429/503 within {@link #maxRetryWait} (krl-core's {@link SteamHttp}). */
    static HttpResponse<String> sendWithRetry(HttpRequest req, HttpResponse.BodyHandler<String> handler)
            throws IOException, InterruptedException {
        return SteamHttp.sendWithRetry(http(), req, handler, requestDeadline, maxRetryWait, LOG);
    }

    /**
     * The author's {@code JavaModZBS:} keys from their profile page (answers cached like other Steam responses for
     * {@code http_cache_ttl}). Throws on any network problem or non-200 answer.
     */
    static List<String> fetchProfileKeys(SteamID64 sid) throws IOException {
        String url = profileFetchUrl(sid);
        String body = getCachedBody(url, "");
        if (body == null) {
            body = SteamHttp.fetchProfile(http(), url, HTTP_TIMEOUT, requestDeadline, maxRetryWait, LOG);
            putCachedBody(url, "", body);
        }
        return SteamHttp.parseProfileKeys(body);
    }

    private static Duration parseHttpTimeout() {
        return Duration.ofSeconds(Agent.getArgInt("http_client_timeout", DEFAULT_TIMEOUT));
    }

    private SteamWorkshop() {}

    /**
     * Ban status info for a Workshop item.
     * {@code status}: true = banned, false = not banned, null = unknown.
     */
    public record BanInfo(Boolean status, String reason) {
        public BanInfo {
            reason = reason != null ? reason : "";
        }
    }

    /** Details fetched from Steam API for a Workshop item. */
    public record ItemDetails(BanInfo ban, SteamID64 creatorSteamId64) {}

    /**
     * Fetch Workshop item details (ban status, creator) for the given IDs.
     * @return map of workshop ID to details; unknown items get {@code null} ban status
     */
    public static Map<WorkshopItemID, ItemDetails> fetchItemDetails(
        Set<WorkshopItemID> workshopIds
    ) {
        Map<WorkshopItemID, ItemDetails> out = new HashMap<>();
        if (Utils.isBlank(workshopIds)) return out;

        Logger.info("checking mods ban status");
        try {
            List<WorkshopItemID> ids = new ArrayList<>(workshopIds);
            for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
                int to = Math.min(ids.size(), from + BATCH_SIZE);
                fetchChunk(ids.subList(from, to), out);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            setUnknownDetails(out, workshopIds, "Steam API request interrupted");
        } catch (Exception e) {
            setUnknownDetails(out, workshopIds, "Steam API request failed: " + e.getMessage());
        }
        return out;
    }

    private static void fetchChunk(
        List<WorkshopItemID> chunk,
        Map<WorkshopItemID, ItemDetails> out
    ) throws Exception {
        List<Long> ids = new ArrayList<>(chunk.size());
        for (WorkshopItemID id : chunk) ids.add(id.value());
        String requestBody = WorkshopDetails.requestBody(ids);
        String url = publishedFileDetailsUrl;
        String responseBody = getCachedBody(url, requestBody);
        boolean fromCache = responseBody != null;
        if (!fromCache) {
            HttpResponse<String> resp = WorkshopDetails.post(http(), url, requestBody, HTTP_TIMEOUT, requestDeadline,
                maxRetryWait, LOG);
            if (resp.statusCode() != 200) {
                setUnknownDetails(out, new HashSet<>(chunk),
                    "Steam API request failed (HTTP " + resp.statusCode() + ")");
                return;
            }
            responseBody = resp.body();
        }
        Map<Long, WorkshopDetails.Item> items;
        try {
            items = WorkshopDetails.parse(responseBody);
        } catch (IOException e) {
            setUnknownDetails(out, new HashSet<>(chunk), e.getMessage());
            return;
        }
        if (!fromCache) putCachedBody(url, requestBody, responseBody);
        for (WorkshopDetails.Item it : items.values()) {
            out.put(new WorkshopItemID(it.id()), new ItemDetails(
                new BanInfo(it.banned(), it.banReason()),
                it.creator() != null ? new SteamID64(it.creator()) : null
            ));
        }
        for (WorkshopItemID id : chunk) {
            if (!out.containsKey(id)) {
                out.put(id, new ItemDetails(
                    new BanInfo(null, "Steam API response missing mod id"),
                    null
                ));
            }
        }
    }

    private static void setUnknownDetails(
        Map<WorkshopItemID, ItemDetails> out,
        Set<WorkshopItemID> workshopIds,
        String reason
    ) {
        for (WorkshopItemID id : workshopIds) {
            if (id == null) continue;
            out.put(id, new ItemDetails(new BanInfo(null, reason), null));
        }
    }

    /**
     * Get the creator SteamID64 for ZBS verification.
     * @return null if no workshop item or creator unavailable
     */
    public static SteamID64 getUploaderID(
        WorkshopItemID workshopItemId,
        Map<WorkshopItemID, ItemDetails> byId
    ) {
        if (workshopItemId == null) return null;
        ItemDetails d = byId.get(workshopItemId);
        return d != null ? d.creatorSteamId64() : null;
    }

    /** Convert WorkshopItemID to string, or null. */
    public static String idToString(WorkshopItemID wid) {
        return wid != null ? Long.toString(wid.value()) : null;
    }
}
