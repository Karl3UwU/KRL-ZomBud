package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** krl-core's GetPublishedFileDetails client (uploader and ban), shared by the agent and the launcher. No network. */
class WorkshopDetailsTest {
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    static final String ANSWER = """
        {"response": {"result": 1, "resultcount": 4, "publishedfiledetails": [
          {"publishedfileid": "3709229404", "result": 1, "creator": "76561198000000001", "banned": 0, "ban_reason": ""},
          {"publishedfileid": 3709229405, "result": 1, "creator": 76561198000000002, "banned": 1, "ban_reason": "spam"},
          {"publishedfileid": "3709229406", "result": 9},
          {"publishedfileid": "nope", "creator": "76561198000000003"},
          "garbage"
        ]}}
        """;

    @Test
    void parse_readsCreatorAndBan_fromStringsOrNumbers() throws Exception {
        Map<Long, WorkshopDetails.Item> items = WorkshopDetails.parse(ANSWER);
        assertEquals(List.of(3709229404L, 3709229405L, 3709229406L), new ArrayList<>(items.keySet()));

        WorkshopDetails.Item a = items.get(3709229404L);
        assertEquals(76561198000000001L, a.creator());
        assertFalse(a.banned());
        assertEquals("", a.banReason());

        WorkshopDetails.Item b = items.get(3709229405L);
        assertEquals(76561198000000002L, b.creator(), "a numeric creator works too");
        assertTrue(b.banned());
        assertEquals("spam", b.banReason());

        WorkshopDetails.Item hidden = items.get(3709229406L);
        assertNull(hidden.creator(), "a hidden or removed item has no creator");
        assertFalse(hidden.banned());
    }

    @Test
    void parse_rejectsBodiesWithoutTheDetailsArray() {
        IOException missing = assertThrows(IOException.class, () -> WorkshopDetails.parse("{\"response\": {}}"));
        assertEquals("Steam API response missing publishedfiledetails", missing.getMessage());
        assertThrows(IOException.class, () -> WorkshopDetails.parse("<html>Service Unavailable</html>"));
        assertThrows(IOException.class, () -> WorkshopDetails.parse(""));
    }

    @Test
    void requestBody_listsTheIds() {
        assertEquals("itemcount=2&publishedfileids[0]=11&publishedfileids[1]=22", WorkshopDetails.requestBody(List.of(11L, 22L)));
    }

    @Test
    void fetch_postsInBatches_andRetriesOnce_on429() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        AtomicInteger hits = new AtomicInteger();
        List<String> bodies = new CopyOnWriteArrayList<>();
        server.createContext("/details/", ex -> {
            int n = hits.incrementAndGet();
            if (n == 1) {
                ex.getResponseHeaders().add("Retry-After", "0");
                ex.sendResponseHeaders(429, -1);
                ex.close();
                return;
            }
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            // echo the first id of the request with a creator
            String id = body.replaceAll(".*publishedfileids\\[0\\]=(\\d+).*", "$1");
            byte[] out = ("{\"response\":{\"publishedfiledetails\":[{\"publishedfileid\":\"" + id
                + "\",\"creator\":\"76561198000000009\"}]}}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/details/";
        WorkshopDetails.Fetcher f = new WorkshopDetails.Fetcher(url, Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ofSeconds(3), SigLog.NONE);

        List<Long> ids = Stream.iterate(1L, i -> i + 1).limit(WorkshopDetails.BATCH_SIZE + 1).toList();
        Map<Long, WorkshopDetails.Item> items = f.fetch(ids);
        assertEquals(3, hits.get(), "a 429, its retry, then the second batch");
        assertEquals(2, bodies.size());
        assertTrue(bodies.get(0).startsWith("itemcount=" + WorkshopDetails.BATCH_SIZE + "&"), bodies.get(0));
        assertTrue(bodies.get(1).startsWith("itemcount=1&publishedfileids[0]=" + (WorkshopDetails.BATCH_SIZE + 1)), bodies.get(1));
        assertEquals(76561198000000009L, items.get(1L).creator());
        assertEquals(76561198000000009L, items.get((long) WorkshopDetails.BATCH_SIZE + 1).creator());
    }

    @Test
    void fetch_httpErrorIsAnIOException() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/details/", ex -> {
            ex.sendResponseHeaders(500, -1);
            ex.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/details/";
        WorkshopDetails.Fetcher f = new WorkshopDetails.Fetcher(url, Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ZERO, SigLog.NONE);
        IOException e = assertThrows(IOException.class, () -> f.fetch(List.of(5L)));
        assertTrue(e.getMessage().contains("HTTP 500"), e.getMessage());
        assertEquals(Map.of(), f.fetch(List.of()), "nothing to ask: no request");
    }
}
