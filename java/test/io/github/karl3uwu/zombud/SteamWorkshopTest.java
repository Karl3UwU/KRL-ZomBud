package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Steam HTTP calls must be bounded by a hard deadline even when the server stalls mid-body (upstream #153). */
class SteamWorkshopTest {

    private static final Duration DEADLINE = Duration.ofMillis(1500);
    private static final long MAX_ELAPSED_MS = 5000;

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService executor;
    private final AtomicInteger hits = new AtomicInteger();
    private String base;
    private String savedDetailsUrl;
    private String savedProfileBase;
    private Duration savedDeadline;

    @BeforeEach
    void setUp() throws Exception {
        executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "stall-server");
            t.setDaemon(true);
            return t;
        });
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // Sends 200 + headers and a few bytes, then never finishes the body.
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, 0); // chunked
            OutputStream os = ex.getResponseBody();
            os.write("{\"response\":".getBytes(StandardCharsets.UTF_8));
            os.flush();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException ignored) {
            }
            ex.close();
        });
        server.setExecutor(executor);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();

        savedDetailsUrl = SteamWorkshop.publishedFileDetailsUrl;
        savedProfileBase = SteamWorkshop.profileBaseUrl;
        savedDeadline = SteamWorkshop.requestDeadline;
        SteamWorkshop.requestDeadline = DEADLINE;
        VerifiedAuthorKeys.pathOverride = tempDir.resolve(VerifiedAuthorKeys.JSON_FILE_NAME);
        VerifiedAuthorKeys.resetForTests();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        executor.shutdownNow();
        SteamWorkshop.publishedFileDetailsUrl = savedDetailsUrl;
        SteamWorkshop.profileBaseUrl = savedProfileBase;
        SteamWorkshop.requestDeadline = savedDeadline;
        VerifiedAuthorKeys.pathOverride = null;
        VerifiedAuthorKeys.resetForTests();
    }

    @Test
    void fetchItemDetails_stalledBody_returnsUnknownWithinDeadline() {
        SteamWorkshop.publishedFileDetailsUrl = base + "/details-stall/";
        WorkshopItemID id = new WorkshopItemID(3709229404L);

        long t0 = System.nanoTime();
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> out = SteamWorkshop.fetchItemDetails(Set.of(id));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertTrue(elapsedMs < MAX_ELAPSED_MS, "took " + elapsedMs + " ms");
        assertTrue(elapsedMs >= DEADLINE.toMillis() - 100, "returned before the deadline: " + elapsedMs + " ms");
        SteamWorkshop.ItemDetails d = out.get(id);
        assertNotNull(d);
        assertNull(d.ban().status(), "ban status must be unknown");
        assertTrue(d.ban().reason().contains("timed out"), d.ban().reason());
        assertNull(d.creatorSteamId64());
        assertEquals(1, hits.get());
    }

    @Test
    void zbsProfileFetch_stalledBody_isTransientErrorWithinDeadline() throws Exception {
        SteamWorkshop.profileBaseUrl = base + "/profile-stall/";
        SteamID64 sid = new SteamID64(76561198000000002L);
        Path jar = tempDir.resolve("mod.jar");
        Files.writeString(jar, "jar");
        Path zbs = tempDir.resolve("mod.jar.zbs");
        Files.writeString(zbs, "ZBS\nSteamID64:" + sid.value() + "\nSignature:" + "ab".repeat(64) + "\n");

        long t0 = System.nanoTime();
        ZBSVerifier.Verification v = ZBSVerifier.verify(jar, zbs, "0".repeat(64), sid, Map.of());
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertTrue(elapsedMs < MAX_ELAPSED_MS, "took " + elapsedMs + " ms");
        ZBSVerifier.VerificationError err = assertInstanceOf(ZBSVerifier.VerificationError.class, v);
        assertTrue(err.transientFailure);
        assertTrue(err.detailedMessage.contains("timed out"), err.detailedMessage);
    }

    @Test
    void httpClient_usesHttp11() throws Exception {
        assertEquals(java.net.http.HttpClient.Version.HTTP_1_1, SteamWorkshop.http().version());
    }
}
