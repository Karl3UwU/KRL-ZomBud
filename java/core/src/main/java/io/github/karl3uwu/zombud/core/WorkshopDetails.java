package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Steam Workshop item details from {@code ISteamRemoteStorage/GetPublishedFileDetails}: who uploaded an item (its
 * {@code creator}, used to bind a {@code .zbs} signer to the uploader) and whether it is banned. Shared by the agent
 * ({@code SteamWorkshop}: ban check and uploader binding) and the launcher (uploader binding). Same HTTP rules as
 * {@link SteamHttp}: HTTP/1.1, a hard deadline per exchange, one capped retry on HTTP 429/503.
 */
public final class WorkshopDetails {
    private WorkshopDetails() {}

    public static final String DEFAULT_URL = "https://api.steampowered.com/ISteamRemoteStorage/GetPublishedFileDetails/v1/";
    /** Items per request. */
    public static final int BATCH_SIZE = 100;

    /**
     * One item as Steam described it.
     *
     * @param creator   the uploader's SteamID64, null when Steam didn't say (hidden or removed item)
     * @param banned    {@code banned} was non-zero
     * @param banReason {@code ban_reason}, empty when none
     */
    public record Item(long id, Long creator, boolean banned, String banReason) {
        public Item {
            banReason = banReason != null ? banReason : "";
        }
    }

    /** The form body for one request: {@code itemcount=N&publishedfileids[0]=...}. */
    public static String requestBody(List<Long> ids) {
        StringBuilder sb = new StringBuilder("itemcount=").append(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            sb.append("&publishedfileids[").append(i).append("]=")
                .append(URLEncoder.encode(Long.toString(ids.get(i)), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    /** POSTs one request body (bounded, one retry on 429/503); the caller looks at the status code. */
    public static HttpResponse<String> post(HttpClient client, String url, String body, Duration timeout, Duration deadline,
                                            Duration maxRetryWait, SigLog log) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return SteamHttp.sendWithRetry(client, req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), deadline,
            maxRetryWait, log != null ? log : SigLog.NONE);
    }

    /**
     * The items in a GetPublishedFileDetails answer, by id. Items Steam left out are simply missing.
     *
     * @throws IOException the body isn't JSON or has no {@code response.publishedfiledetails} array
     */
    public static Map<Long, Item> parse(String body) throws IOException {
        Object root;
        try {
            root = Json.parse(body == null ? "" : body);
        } catch (Json.ParseException e) {
            throw new IOException("Steam API response is not JSON: " + e.getMessage(), e);
        }
        Object response = root instanceof Map<?, ?> m ? m.get("response") : null;
        Object details = response instanceof Map<?, ?> m ? m.get("publishedfiledetails") : null;
        if (!(details instanceof List<?> list)) throw new IOException("Steam API response missing publishedfiledetails");
        Map<Long, Item> out = new LinkedHashMap<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> it)) continue;
            Long id = asId(it.get("publishedfileid"));
            if (id == null) continue;
            boolean banned = it.get("banned") instanceof Number n && n.longValue() != 0;
            String reason = it.get("ban_reason") instanceof String s ? s : "";
            out.put(id, new Item(id, asId(it.get("creator")), banned, reason));
        }
        return out;
    }

    /** A positive id given as a JSON string or integer, else null. */
    static Long asId(Object o) {
        if (o instanceof Long l) return l > 0 ? l : null;
        if (o instanceof String s && s.trim().matches("\\d{1,19}")) {
            try {
                long v = Long.parseLong(s.trim());
                return v > 0 ? v : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Fetches the details of {@code ids} in batches of {@link #BATCH_SIZE}. Any network problem, non-200 answer or
     * unreadable body is an {@link IOException} (callers treat it as "unknown for now", not as bad data).
     */
    public static Map<Long, Item> fetch(HttpClient client, String url, Collection<Long> ids, Duration timeout, Duration deadline,
                                        Duration maxRetryWait, SigLog log) throws IOException {
        List<Long> all = new ArrayList<>(new LinkedHashSet<>(ids));
        Map<Long, Item> out = new LinkedHashMap<>();
        for (int from = 0; from < all.size(); from += BATCH_SIZE) {
            List<Long> chunk = all.subList(from, Math.min(all.size(), from + BATCH_SIZE));
            HttpResponse<String> resp;
            try {
                resp = post(client, url, requestBody(chunk), timeout, deadline, maxRetryWait, log);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while asking Steam for Workshop item details.", e);
            }
            if (resp.statusCode() != 200) throw new IOException("Steam API request failed (HTTP " + resp.statusCode() + ")");
            out.putAll(parse(resp.body()));
        }
        return out;
    }

    /** A reusable fetcher (the launcher's): a URL, timeouts and a client built on first use. */
    public static final class Fetcher {
        private final String url;
        private final Duration timeout, deadline, maxRetryWait;
        private final SigLog log;
        private HttpClient client;

        public Fetcher(String url, Duration timeout, Duration deadline, Duration maxRetryWait, SigLog log) {
            this.url = url;
            this.timeout = timeout;
            this.deadline = deadline;
            this.maxRetryWait = maxRetryWait;
            this.log = log != null ? log : SigLog.NONE;
        }

        /** api.steampowered.com, 5 s timeout and deadline, 3 s retry wait. */
        public static Fetcher steam(SigLog log) {
            return new Fetcher(DEFAULT_URL, SteamHttp.DEFAULT_TIMEOUT, SteamHttp.DEFAULT_TIMEOUT, SteamHttp.DEFAULT_MAX_RETRY_WAIT, log);
        }

        private synchronized HttpClient client() throws IOException {
            if (client == null) client = SteamHttp.newClient(timeout);
            return client;
        }

        public Map<Long, Item> fetch(Collection<Long> ids) throws IOException {
            if (ids.isEmpty()) return Map.of();
            return WorkshopDetails.fetch(client(), url, ids, timeout, deadline, maxRetryWait, log);
        }
    }
}
