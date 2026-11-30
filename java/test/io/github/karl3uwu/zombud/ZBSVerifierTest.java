package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import static io.github.karl3uwu.zombud.ModFlags.*;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

class ZBSVerifierTest {

    private static final SteamID64 AUTHOR_ID = new SteamID64(76561198000000000L);
    private static final SteamID64 OTHER_ID = new SteamID64(76561198000000001L);
    private static final WorkshopItemID WORKSHOP_ID = new WorkshopItemID(3709229404L);

    @TempDir
    Path tempDir;

    @Test
    void verify_acceptsValidSignatureFromVerifiedKeyCache() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, fixture.publicKeyHex);

        ZBSVerifier.Verification result = ZBSVerifier.verify(
            fixture.jarPath,
            fixture.zbsPath,
            fixture.jarHash,
            AUTHOR_ID
        );

        assertInstanceOf(ZBSVerifier.ValidSignature.class, result);
        assertEquals(AUTHOR_ID, result.sid);
        assertEquals(List.of(fixture.publicKeyHex), result.profileKeys);
        assertEquals(0, profileHits.get(), "a cached key needs no Steam profile");
    }

    @Test
    void verify_rejectsUploaderMismatchBeforeCheckingSignature() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, fixture.publicKeyHex);

        ZBSVerifier.Verification result = ZBSVerifier.verify(
            fixture.jarPath,
            fixture.zbsPath,
            fixture.jarHash,
            OTHER_ID
        );

        assertInstanceOf(ZBSVerifier.InvalidSignature.class, result);
        assertEquals(AUTHOR_ID, result.sid);
        assertEquals("Declared SteamID64 does not match Workshop item uploader.", result.detailedMessage);
    }

    @Test
    void verify_rejectsTamperedJarHash() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        profileStatus = 200; // the author's real key is on their profile
        profileBody = "<div>JavaModZBS:" + fixture.publicKeyHex + "</div>";

        ZBSVerifier.Verification result = ZBSVerifier.verify(
            fixture.jarPath,
            fixture.zbsPath,
            "0".repeat(64),
            AUTHOR_ID
        );

        assertInstanceOf(ZBSVerifier.InvalidSignature.class, result);
        assertEquals("Invalid signature — JAR may have been tampered with.", result.detailedMessage);
    }

    @Test
    void verify_reportsMalformedSidecar() throws Exception {
        Path jarPath = writeJar("malformed jar");
        Path zbsPath = tempDir.resolve("malformed.jar.zbs");
        Files.writeString(zbsPath, "ZBS\nSteamID64:not-a-steamid\nSignature:00\n");

        ZBSVerifier.Verification result = ZBSVerifier.verify(
            jarPath,
            zbsPath,
            sha256Hex(jarPath),
            AUTHOR_ID
        );

        assertInstanceOf(ZBSVerifier.InvalidSignature.class, result);
        assertNull(result.sid);
        assertTrue(result.detailedMessage.contains("Second line must be SteamID64"));
    }

    @Test
    void verify_reportsMissingSidecar() throws Exception {
        Path jarPath = writeJar("missing zbs");
        Path missingZBS = tempDir.resolve("missing.jar.zbs");

        ZBSVerifier.Verification result = ZBSVerifier.verify(jarPath, missingZBS, sha256Hex(jarPath));

        assertInstanceOf(ZBSVerifier.MissingSignature.class, result);
        assertNull(result.sid);
        assertTrue(result.detailedMessage.contains("Missing .zbs file next to JAR"));
    }

    @Test
    void check_treatsMissingSidecarAsUnsignedWhenAllowed() throws Exception {
        Path jarPath = writeJar("unsigned allowed");
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetails = workshopDetails(AUTHOR_ID);

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            jarPath,
            sha256Hex(jarPath),
            WORKSHOP_ID,
            true,
            true,
            workshopDetails
        );

        assertFalse(result.flags().has(MF_SIGNED));
        assertEquals(AUTHOR_ID, result.uploaderID());
        assertTrue(result.flags().has(MF_VALID));
        assertNull(result.verification());
    }

    @Test
    void check_blocksMissingSidecarWhenUnsignedNotAllowed() throws Exception {
        Path jarPath = writeJar("unsigned blocked");
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetails = workshopDetails(AUTHOR_ID);

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            jarPath,
            sha256Hex(jarPath),
            WORKSHOP_ID,
            true,
            false,
            workshopDetails
        );

        assertFalse(result.flags().has(MF_SIGNED));
        assertEquals(AUTHOR_ID, result.uploaderID());
        assertFalse(result.flags().has(MF_VALID));
        assertEquals("missing .zbs file; allow_unsigned_mods=false", result.blockReason());
    }

    @Test
    void check_bindsSignatureToWorkshopUploader() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, fixture.publicKeyHex);

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            fixture.jarPath,
            fixture.jarHash,
            WORKSHOP_ID,
            true,
            true,
            workshopDetails(AUTHOR_ID)
        );

        assertTrue(result.flags().hasAll(MF_VALID, MF_SIGNED));
        assertEquals(AUTHOR_ID, result.uploaderID());
        assertInstanceOf(ZBSVerifier.ValidSignature.class, result.verification());

        // uploaded by someone else: invalid even though the key is right
        ZBSVerifier.CheckResult wrong = ZBSVerifier.check(
            fixture.jarPath, fixture.jarHash, WORKSHOP_ID, true, true, workshopDetails(OTHER_ID));
        assertInstanceOf(ZBSVerifier.InvalidSignature.class, wrong.verification());
        assertTrue(ModApprovals.zbsInvalidSignature(wrong));
    }

    @Test
    void noticeForUi_combinesShortAndDetailedMessages() {
        ZBSVerifier.Verification result = new ZBSVerifier.InvalidSignature(AUTHOR_ID, "Long explanation.");

        assertEquals("Invalid signature.\nLong explanation.", ZBSVerifier.noticeForUi(result));
    }

    // ---- Steam unavailable (429 / offline) and the verified key cache ------------------------------------------

    private HttpServer server;
    private final AtomicInteger profileHits = new AtomicInteger();
    private volatile int profileStatus = 429;
    private volatile String profileBody = "";
    private String savedProfileBase;
    private Duration savedDeadline;

    @BeforeEach
    void setUpSteamStub() throws Exception {
        VerifiedAuthorKeys.pathOverride = tempDir.resolve("cfg").resolve(VerifiedAuthorKeys.JSON_FILE_NAME);
        VerifiedAuthorKeys.resetForTests();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/profiles/", ex -> {
            profileHits.incrementAndGet();
            byte[] body = profileBody.getBytes(StandardCharsets.UTF_8);
            if (profileStatus == 429) ex.getResponseHeaders().add("Retry-After", "0");
            ex.sendResponseHeaders(profileStatus, body.length == 0 ? -1 : body.length);
            if (body.length > 0) ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        savedProfileBase = SteamWorkshop.profileBaseUrl;
        savedDeadline = SteamWorkshop.requestDeadline;
        SteamWorkshop.profileBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/profiles/";
        SteamWorkshop.requestDeadline = Duration.ofSeconds(3);
    }

    @AfterEach
    void tearDownSteamStub() {
        server.stop(0);
        SteamWorkshop.profileBaseUrl = savedProfileBase;
        SteamWorkshop.requestDeadline = savedDeadline;
        VerifiedAuthorKeys.pathOverride = null;
        VerifiedAuthorKeys.resetForTests();
    }

    @Test
    void steam429_withCachedKey_isValidWithoutFetching() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, fixture.publicKeyHex);

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            fixture.jarPath, fixture.jarHash, WORKSHOP_ID, true, true, workshopDetails(AUTHOR_ID));

        assertTrue(result.flags().hasAll(MF_VALID, MF_SIGNED));
        assertInstanceOf(ZBSVerifier.ValidSignature.class, result.verification());
        assertFalse(ModApprovals.zbsBlocked(result));
        assertEquals(0, profileHits.get());
    }

    @Test
    void steam429_withoutCache_isNotBlockedButNotValid() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            fixture.jarPath, fixture.jarHash, WORKSHOP_ID, true, true, workshopDetails(AUTHOR_ID));

        assertTrue(result.flags().has(MF_SIGNED));
        assertFalse(result.flags().has(MF_VALID));
        ZBSVerifier.VerificationError err = assertInstanceOf(ZBSVerifier.VerificationError.class, result.verification());
        assertTrue(err.transientFailure);
        assertTrue(err.detailedMessage.contains("HTTP 429"), err.detailedMessage);
        assertTrue(result.unverifiedTransient());
        assertNull(result.blockReason());
        assertTrue(result.notice().startsWith(ZBSVerifier.UNVERIFIED_NOTICE));
        assertFalse(ModApprovals.zbsBlocked(result));
        assertTrue(ModApprovals.zbsBlockedStrict(result));
        assertEquals(2, profileHits.get(), "one retry after Retry-After: 0");
        assertTrue(VerifiedAuthorKeys.get(AUTHOR_ID).isEmpty());
    }

    @Test
    void badSignature_withCachedKey_andSteam429_isInvalidAndBlocked() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, otherPublicKeyHex());

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            fixture.jarPath, fixture.jarHash, WORKSHOP_ID, true, true, workshopDetails(AUTHOR_ID));

        assertInstanceOf(ZBSVerifier.InvalidSignature.class, result.verification());
        assertFalse(result.flags().has(MF_VALID));
        assertFalse(result.unverifiedTransient());
        assertTrue(ModApprovals.zbsBlocked(result));
    }

    @Test
    void tamperedJar_withCachedKey_isInvalidAndBlocked() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        VerifiedAuthorKeys.remember(AUTHOR_ID, fixture.publicKeyHex);

        ZBSVerifier.Verification v = ZBSVerifier.verify(
            fixture.jarPath, fixture.zbsPath, "0".repeat(64), AUTHOR_ID);

        assertInstanceOf(ZBSVerifier.InvalidSignature.class, v);
    }

    @Test
    void cacheIsWrittenOnlyAfterSuccessfulVerify() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        Path cacheFile = VerifiedAuthorKeys.pathOverride;

        // Profile reachable but carries a key that does not match: invalid, nothing cached.
        profileStatus = 200;
        profileBody = "<div>JavaModZBS:" + otherPublicKeyHex() + "</div>";
        ZBSVerifier.Verification bad = ZBSVerifier.verify(fixture.jarPath, fixture.zbsPath, fixture.jarHash, AUTHOR_ID);
        assertInstanceOf(ZBSVerifier.InvalidSignature.class, bad);
        assertFalse(Files.exists(cacheFile));

        // Correct key on the profile (new URL, so the HTTP response cache doesn't answer): valid and cached.
        SteamWorkshop.profileBaseUrl = SteamWorkshop.profileBaseUrl + "v2/";
        profileBody = "<div>JavaModZBS:" + fixture.publicKeyHex + "</div>";
        ZBSVerifier.Verification good = ZBSVerifier.verify(fixture.jarPath, fixture.zbsPath, fixture.jarHash, AUTHOR_ID);
        assertInstanceOf(ZBSVerifier.ValidSignature.class, good);
        assertTrue(Files.exists(cacheFile));
        assertTrue(Files.readString(cacheFile).contains(fixture.publicKeyHex));
        assertFalse(Files.readString(cacheFile).contains(otherPublicKeyHex()));

        VerifiedAuthorKeys.resetForTests(); // re-read from disk
        assertEquals(List.of(fixture.publicKeyHex), VerifiedAuthorKeys.get(AUTHOR_ID));
    }

    @Test
    void profileWithoutKey_isInvalidAndBlocked_andNothingCached() throws Exception {
        SignedFixture fixture = signedFixture(AUTHOR_ID);
        profileStatus = 200;
        profileBody = "<div>no key here</div>";

        ZBSVerifier.CheckResult result = ZBSVerifier.check(
            fixture.jarPath, fixture.jarHash, WORKSHOP_ID, true, true, workshopDetails(AUTHOR_ID));

        ZBSVerifier.VerificationError err = assertInstanceOf(ZBSVerifier.VerificationError.class, result.verification());
        assertFalse(err.transientFailure);
        assertTrue(ModApprovals.zbsInvalidSignature(result));
        assertTrue(ModApprovals.zbsBlocked(result));
        assertFalse(Files.exists(VerifiedAuthorKeys.pathOverride));
    }

    @Test
    void zbsBlocked_stillBlocksInvalidAndMissingNotAllowed() {
        ZBSVerifier.CheckResult invalid = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED), AUTHOR_ID, AUTHOR_ID,
            "", "invalid ZBS", new ZBSVerifier.InvalidSignature(AUTHOR_ID, "bad"));
        ZBSVerifier.CheckResult nonTransientError = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED), AUTHOR_ID, AUTHOR_ID,
            "", "invalid ZBS", new ZBSVerifier.VerificationError(AUTHOR_ID, "no key on profile"));
        assertTrue(ModApprovals.zbsBlocked(invalid));
        assertTrue(ModApprovals.zbsBlocked(nonTransientError));
        assertTrue(ModApprovals.zbsBlocked(ZBSVerifier.CheckResult.missingNotAllowed(AUTHOR_ID)));
        assertFalse(ModApprovals.zbsBlocked(ZBSVerifier.CheckResult.DISABLED));
        assertFalse(ModApprovals.zbsBlocked(ZBSVerifier.CheckResult.unsignedAllowed(AUTHOR_ID)));
    }

    private static String otherPublicKeyHex() {
        byte[] seed = new byte[32];
        for (int i = 0; i < seed.length; i++) {
            seed[i] = (byte) (100 + i);
        }
        return hex(new Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().getEncoded());
    }

    private SignedFixture signedFixture(SteamID64 sid) throws Exception {
        Path jarPath = writeJar("jar contents for " + sid);
        String jarHash = sha256Hex(jarPath);

        byte[] seed = new byte[32];
        for (int i = 0; i < seed.length; i++) {
            seed[i] = (byte) (i + 1);
        }
        Ed25519PrivateKeyParameters privateKey = new Ed25519PrivateKeyParameters(seed, 0);
        String publicKeyHex = hex(privateKey.generatePublicKey().getEncoded());

        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, privateKey);
        byte[] message = ("ZBS:" + sid.value() + ":" + jarHash).getBytes(StandardCharsets.UTF_8);
        signer.update(message, 0, message.length);
        String signatureHex = hex(signer.generateSignature());

        Path zbsPath = jarPath.resolveSibling(jarPath.getFileName().toString() + ".zbs");
        Files.writeString(
            zbsPath,
            "ZBS\nSteamID64:" + sid.value() + "\nSignature:" + signatureHex + "\n",
            StandardCharsets.UTF_8
        );

        return new SignedFixture(jarPath, zbsPath, jarHash, publicKeyHex);
    }

    private Path writeJar(String content) throws Exception {
        Path jar = tempDir.resolve("test-" + Math.abs(content.hashCode()) + ".jar");
        Files.writeString(jar, content, StandardCharsets.UTF_8);
        return jar;
    }

    private static Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetails(SteamID64 uploaderID) {
        return Map.of(
            WORKSHOP_ID,
            new SteamWorkshop.ItemDetails(
                new SteamWorkshop.BanInfo(false, ""),
                uploaderID
            )
        );
    }

    private static String sha256Hex(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return hex(digest.digest(bytes));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private record SignedFixture(Path jarPath, Path zbsPath, String jarHash, String publicKeyHex) {}
}
