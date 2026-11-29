package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

/** krl-core's .zbs verification, shared by the agent and the launcher (keys made with the JDK, no network). */
class ZbsVerifierTest {
    static final long AUTHOR = 76561198000000000L;
    static final HexFormat HEX = HexFormat.of();

    @TempDir
    Path tmp;

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) server.stop(0);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    record Key(PrivateKey priv, String pubHex) {}

    static Key newKey() throws Exception {
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] der = kp.getPublic().getEncoded(); // X.509: the raw 32-byte key is at the end
        return new Key(kp.getPrivate(), HEX.formatHex(Arrays.copyOfRange(der, der.length - 32, der.length)));
    }

    static String sign(Key k, byte[] msg) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(k.priv());
        s.update(msg);
        return HEX.formatHex(s.sign());
    }

    static String sha256(Path f) throws Exception {
        return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f)));
    }

    /** A jar and its .zbs naming {@code sid}, signed with {@code k}. */
    static Path signedJar(Path dir, String name, long sid, Key k) throws Exception {
        Path jar = Files.writeString(dir.resolve(name), "jar " + name, StandardCharsets.UTF_8);
        String sig = sign(k, ZbsVerifier.canonicalMessage(sid, sha256(jar)));
        Files.writeString(ZbsVerifier.zbsPathFor(jar), "ZBS\nSteamID64:" + sid + "\nSignature:" + sig + "\n", StandardCharsets.UTF_8);
        return jar;
    }

    /** An authors.json listing {@code sid} with {@code authorKey}, signed with {@code registryKey}. */
    static String registryBody(Key registryKey, long sid, String authorKey) throws Exception {
        String unsigned = "{\n  \"updated_at\": \"2026-11-30T00:00:00Z\",\n  \"authors\": [\n    {\"name\":\"Tester\",\"id\":" + sid
            + ",\"keys\":[\"" + authorKey + "\"]}\n  ],\n  \"signature\": \"\"\n}\n";
        String hash = HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(unsigned.getBytes(StandardCharsets.UTF_8)));
        String sig = sign(registryKey, ("ZBAuthors:" + hash).getBytes(StandardCharsets.UTF_8));
        return unsigned.replace("\"signature\": \"\"", "\"signature\": \"" + sig + "\"");
    }

    static final ZbsVerifier.KeyFetcher NO_FETCH = sid -> {
        throw new AssertionError("must not fetch for " + sid);
    };

    // ---- tests ---------------------------------------------------------------------------------------------------

    @Test
    void validWithRegistryKey() throws Exception {
        Key author = newKey(), reg = newKey();
        AuthorRegistry registry = AuthorRegistry.fromBody(registryBody(reg, AUTHOR, author.pubHex()), reg.pubHex(), SigLog.NONE);
        assertEquals(List.of(author.pubHex()), registry.keysFor(AUTHOR));
        Path jar = signedJar(tmp, "a.jar", AUTHOR, author);
        VerifiedKeyCache cache = new VerifiedKeyCache(tmp.resolve("keys.json"), SigLog.NONE);

        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar).toUpperCase(), null,
            registry::keysFor, cache, NO_FETCH);
        assertEquals(ZbsVerifier.Kind.VALID, r.kind());
        assertEquals(AUTHOR, r.sid());
        assertFalse(Files.exists(cache.file()), "registry keys are not cached");
    }

    @Test
    void invalidWithRegistryKey() throws Exception {
        Key author = newKey(), other = newKey(), reg = newKey();
        AuthorRegistry registry = AuthorRegistry.fromBody(registryBody(reg, AUTHOR, author.pubHex()), reg.pubHex(), SigLog.NONE);
        Path jar = signedJar(tmp, "a.jar", AUTHOR, other); // claims the registry author, signed by someone else

        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, registry::keysFor,
            ZbsVerifier.KeyCache.NONE, NO_FETCH);
        assertEquals(ZbsVerifier.Kind.INVALID, r.kind());
        assertTrue(r.signatureInvalid());
        assertFalse(r.unverifiedTransient());
        assertEquals("Invalid signature — JAR may have been tampered with.", r.detailedMessage());
        assertEquals("Invalid signature.\nInvalid signature — JAR may have been tampered with.", r.notice());

        // a changed jar under the right key is invalid too
        Path good = signedJar(tmp, "b.jar", AUTHOR, author);
        assertEquals(ZbsVerifier.Kind.INVALID, ZbsVerifier.verify(ZbsVerifier.zbsPathFor(good), "0".repeat(64), null,
            registry::keysFor, ZbsVerifier.KeyCache.NONE, NO_FETCH).kind());
        // the signer must be the Workshop uploader when one is known
        ZbsVerifier.Result wrongUploader = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(good), sha256(good), AUTHOR + 1,
            registry::keysFor, ZbsVerifier.KeyCache.NONE, NO_FETCH);
        assertEquals("Declared SteamID64 does not match Workshop item uploader.", wrongUploader.detailedMessage());
    }

    @Test
    void cachedKeyVerifiesWithoutNetwork_andProfileKeyIsRemembered() throws Exception {
        Key author = newKey();
        Path jar = signedJar(tmp, "a.jar", AUTHOR, author);
        Path keys = tmp.resolve("cfg").resolve(VerifiedKeyCache.FILE_NAME);

        // first time: the key comes from the profile and is remembered
        VerifiedKeyCache cache = new VerifiedKeyCache(keys, SigLog.NONE);
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, sid -> List.of(), cache,
            sid -> List.of(author.pubHex()));
        assertEquals(ZbsVerifier.Kind.VALID, r.kind());
        assertTrue(Files.readString(keys).contains(author.pubHex()));

        // later, from the file (a fresh instance, as another process would read it), without the network
        VerifiedKeyCache again = new VerifiedKeyCache(keys, SigLog.NONE);
        assertEquals(List.of(author.pubHex()), again.get(AUTHOR));
        assertEquals(ZbsVerifier.Kind.VALID, ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null,
            sid -> List.of(), again, NO_FETCH).kind());

        // a cached key that doesn't match while Steam is unreachable: invalid, not "offline"
        Path tampered = signedJar(tmp, "t.jar", AUTHOR, newKey());
        ZbsVerifier.Result bad = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(tampered), sha256(tampered), null, sid -> List.of(),
            again, sid -> {
                throw new IOException("offline");
            });
        assertEquals(ZbsVerifier.Kind.INVALID, bad.kind());
        assertEquals(List.of(author.pubHex()), again.get(AUTHOR), "nothing added");
    }

    @Test
    void stalledSteamServer_isTransient_notInvalid() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/profiles/", ex -> {
            hits.incrementAndGet();
            ex.sendResponseHeaders(200, 1000); // headers, then the body never comes
            try {
                release.await();
            } catch (InterruptedException ignored) {
                // test over
            }
            ex.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/profiles/";
        SteamHttp.ProfileKeys fetcher = new SteamHttp.ProfileKeys(base, Duration.ofSeconds(2), Duration.ofMillis(400),
            Duration.ZERO, Duration.ZERO, SigLog.NONE);
        Path jar = signedJar(tmp, "a.jar", AUTHOR, newKey());

        long t0 = System.nanoTime();
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, sid -> List.of(),
            ZbsVerifier.KeyCache.NONE, fetcher);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(ZbsVerifier.Kind.ERROR, r.kind());
        assertTrue(r.unverifiedTransient());
        assertFalse(r.signatureInvalid(), "a network problem is not an invalid signature");
        assertTrue(r.detailedMessage().contains("timed out"), r.detailedMessage());
        assertTrue(ms < 5000, "the hard deadline holds: " + ms + " ms");
        assertEquals(1, hits.get());
    }

    @Test
    void rateLimitedOnce_retries_thenTransient() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/profiles/", ex -> {
            hits.incrementAndGet();
            ex.getResponseHeaders().add("Retry-After", "0");
            ex.sendResponseHeaders(429, -1);
            ex.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/profiles/";
        SteamHttp.ProfileKeys fetcher = new SteamHttp.ProfileKeys(base, Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ofSeconds(3), Duration.ZERO, SigLog.NONE);
        Path jar = signedJar(tmp, "a.jar", AUTHOR, newKey());
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, sid -> List.of(),
            ZbsVerifier.KeyCache.NONE, fetcher);
        assertTrue(r.unverifiedTransient());
        assertTrue(r.detailedMessage().contains("HTTP 429"), r.detailedMessage());
        assertEquals(2, hits.get(), "one retry after Retry-After: 0");
    }

    @Test
    void profileWithoutKey_countsAsInvalid() throws Exception {
        Path jar = signedJar(tmp, "a.jar", AUTHOR, newKey());
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, sid -> List.of(),
            ZbsVerifier.KeyCache.NONE, sid -> SteamHttp.parseProfileKeys("<html>no key here</html>"));
        assertEquals(ZbsVerifier.Kind.ERROR, r.kind());
        assertFalse(r.transientFailure());
        assertTrue(r.signatureInvalid(), "same as the agent: a reachable profile without a key is invalid");
    }

    @Test
    void tamperedRegistry_isIgnored() throws Exception {
        Key author = newKey(), reg = newKey();
        String body = registryBody(reg, AUTHOR, author.pubHex());
        String tampered = body.replace("\"Tester\"", "\"Tester2\"");
        assertTrue(AuthorRegistry.verifySignature(body, reg.pubHex(), SigLog.NONE));
        assertFalse(AuthorRegistry.verifySignature(tampered, reg.pubHex(), SigLog.NONE));
        AuthorRegistry ignored = AuthorRegistry.fromBody(tampered, reg.pubHex(), SigLog.NONE);
        assertTrue(ignored.isEmpty());
        assertTrue(AuthorRegistry.fromBody(body, SigLog.NONE).isEmpty(), "signed with another key than the real one");

        // without the registry, a correctly signed jar has to go to the network: offline it is only "not verified"
        Path jar = signedJar(tmp, "a.jar", AUTHOR, author);
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, ignored::keysFor,
            ZbsVerifier.KeyCache.NONE, null);
        assertTrue(r.unverifiedTransient());
    }

    @Test
    void bundledRegistry_isTheRepoFileByteForByte_andVerifies() throws Exception {
        String bundled = AuthorRegistry.readResource(AuthorRegistry.class, SigLog.NONE);
        assertNotNull(bundled, "krl-core bundles authors.json");
        assertArrayEquals(Files.readAllBytes(Path.of("..", "..", "authors.json")), bundled.getBytes(StandardCharsets.UTF_8));
        assertTrue(AuthorRegistry.verifySignature(bundled, SigLog.NONE));
        assertFalse(AuthorRegistry.bundled(SigLog.NONE).isEmpty());
        assertTrue(AuthorRegistry.fromBody(bundled.replaceFirst("\"name\":\"", "\"name\":\"X"), SigLog.NONE).isEmpty());
    }

    @Test
    void missingAndMalformedSidecars() throws Exception {
        Path jar = Files.writeString(tmp.resolve("u.jar"), "u");
        assertEquals(ZbsVerifier.Kind.MISSING, ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null,
            sid -> List.of(), null, NO_FETCH).kind());
        Files.writeString(ZbsVerifier.zbsPathFor(jar), "ZBS\nSteamID64:nope\nSignature:00\n");
        ZbsVerifier.Result r = ZbsVerifier.verify(ZbsVerifier.zbsPathFor(jar), sha256(jar), null, sid -> List.of(), null, NO_FETCH);
        assertEquals(ZbsVerifier.Kind.INVALID, r.kind());
        assertNull(r.sid());
        assertTrue(r.detailedMessage().contains("Second line must be SteamID64"));
    }
}
