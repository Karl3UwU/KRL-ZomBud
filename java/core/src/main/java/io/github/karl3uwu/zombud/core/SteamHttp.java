package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bounded HTTP to Steam, shared by the agent ({@code SteamWorkshop}) and the launcher: HTTP/1.1 only, a hard overall
 * deadline per exchange, one retry on HTTP 429/503, and the author profile key lookup ({@code JavaModZBS:<64 hex>}).
 * Workshop item details (uploader, ban) are in {@link WorkshopDetails}.
 */
public final class SteamHttp {
    private SteamHttp() {}

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_MAX_RETRY_WAIT = Duration.ofSeconds(3);
    public static final String PROFILE_BASE_URL = "https://steamcommunity.com/profiles/";
    public static final String USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /** The public key may appear anywhere in the profile HTML (summary, etc.). */
    private static final Pattern JAVA_MOD_ZBS_IN_HTML = Pattern.compile("JavaModZBS:([0-9a-fA-F]{64})");

    /**
     * A client for Steam: no HTTP/2 (a stuck h2 stream is what hung upstream #153), redirects followed. Creating one
     * opens a Selector, which can fail on some platforms (Wine/Proton): that is reported as an IOException.
     */
    public static HttpClient newClient(Duration connectTimeout) throws IOException {
        try {
            return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        } catch (RuntimeException | Error e) {
            throw new IOException("Could not create HTTP client: " + e, e);
        }
    }

    /**
     * Sends {@code req} with a hard overall deadline (connect, headers and body). The JDK request timeout only covers
     * the time until the response headers arrive, so a stalled body could otherwise block forever. On timeout the
     * exchange is cancelled and an {@link IOException} is thrown.
     */
    public static <T> HttpResponse<T> sendBounded(HttpClient client, HttpRequest req, HttpResponse.BodyHandler<T> handler,
                                                  Duration deadline) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<T>> f = client.sendAsync(req, handler);
        try {
            return f.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IOException("Steam request timed out after " + deadline.toMillis() + " ms: " + req.uri().getHost());
        } catch (InterruptedException e) {
            f.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            if (c instanceof IOException io) throw io;
            throw new IOException(c.toString(), c);
        }
    }

    /**
     * {@link #sendBounded} plus one retry on HTTP 429/503, honouring {@code Retry-After} (seconds) when it fits in
     * {@code maxRetryWait}; without the header it waits one second. Otherwise the first response is returned.
     */
    public static <T> HttpResponse<T> sendWithRetry(HttpClient client, HttpRequest req, HttpResponse.BodyHandler<T> handler,
                                                    Duration deadline, Duration maxRetryWait, SigLog log)
            throws IOException, InterruptedException {
        HttpResponse<T> resp = sendBounded(client, req, handler, deadline);
        int code = resp.statusCode();
        if (code != 429 && code != 503) return resp;
        long waitMs = 1000;
        String ra = resp.headers().firstValue("Retry-After").orElse(null);
        if (ra != null) {
            try {
                waitMs = Math.max(0, Long.parseLong(ra.trim())) * 1000L;
            } catch (NumberFormatException e) {
                return resp; // HTTP-date form: don't bother
            }
        }
        if (waitMs > maxRetryWait.toMillis()) return resp;
        log.info("Steam returned HTTP " + code + " for " + req.uri().getHost() + ", retrying once in " + waitMs + " ms");
        if (waitMs > 0) Thread.sleep(waitMs);
        return sendBounded(client, req, handler, deadline);
    }

    /** The {@code JavaModZBS:} keys in a profile page, lower case, in page order, without duplicates. */
    public static List<String> parseProfileKeys(String html) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (html == null) return List.of();
        Matcher m = JAVA_MOD_ZBS_IN_HTML.matcher(html);
        while (m.find()) keys.add(m.group(1).toLowerCase(Locale.ROOT));
        return new ArrayList<>(keys);
    }

    /**
     * GETs a profile page (bounded, one retry on 429/503). Anything but HTTP 200 is an IOException, and so is a
     * network problem: the verifier counts both as "could not be verified (transient)".
     */
    public static String fetchProfile(HttpClient client, String url, Duration timeout, Duration deadline,
                                      Duration maxRetryWait, SigLog log) throws IOException {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("User-Agent", USER_AGENT)
            .GET()
            .build();
        HttpResponse<String> resp;
        try {
            resp = sendWithRetry(client, req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), deadline, maxRetryWait, log);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching Steam profile.", e);
        }
        int code = resp.statusCode();
        if (code != 200) throw new IOException("Could not load Steam profile (HTTP " + code + ").");
        return resp.body();
    }

    /**
     * A {@link ZbsVerifier.KeyFetcher} for the launcher: profile pages under {@code baseUrl}, answers kept in memory
     * for {@code cacheTtl}. The client is built on first use.
     */
    public static final class ProfileKeys implements ZbsVerifier.KeyFetcher {
        private final String baseUrl;
        private final Duration timeout, deadline, maxRetryWait, cacheTtl;
        private final SigLog log;
        private final Map<Long, Object[]> cache = new ConcurrentHashMap<>();
        private HttpClient client;

        public ProfileKeys(String baseUrl, Duration timeout, Duration deadline, Duration maxRetryWait, Duration cacheTtl, SigLog log) {
            this.baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
            this.timeout = timeout;
            this.deadline = deadline;
            this.maxRetryWait = maxRetryWait;
            this.cacheTtl = cacheTtl;
            this.log = log != null ? log : SigLog.NONE;
        }

        /** steamcommunity.com, 5 s timeout and deadline, 3 s retry wait, one hour in memory. */
        public static ProfileKeys steam(SigLog log) {
            return new ProfileKeys(PROFILE_BASE_URL, DEFAULT_TIMEOUT, DEFAULT_TIMEOUT, DEFAULT_MAX_RETRY_WAIT, Duration.ofHours(1), log);
        }

        private synchronized HttpClient client() throws IOException {
            if (client == null) client = newClient(timeout);
            return client;
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<String> fetch(long steamId) throws IOException {
            Object[] hit = cache.get(steamId);
            if (hit != null && System.currentTimeMillis() < (long) hit[0]) return (List<String>) hit[1];
            String body = fetchProfile(client(), baseUrl + steamId + "/", timeout, deadline, maxRetryWait, log);
            List<String> keys = List.copyOf(parseProfileKeys(body));
            if (!cacheTtl.isZero()) cache.put(steamId, new Object[] {System.currentTimeMillis() + cacheTtl.toMillis(), keys});
            return keys;
        }
    }
}
