package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Arrays;
import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.Approvals;
import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.LoaderConfig;
import io.github.karl3uwu.zombud.core.ModScanner;
import io.github.karl3uwu.zombud.core.Resolver;
import io.github.karl3uwu.zombud.core.SigLog;
import io.github.karl3uwu.zombud.core.VerifiedKeyCache;
import io.github.karl3uwu.zombud.core.ZbsVerifier;

/**
 * The launcher's own .zbs checks and "Allow Java mods?" decisions (in game 2026-11-29: launcher sessions have no
 * in-game prompt, so "Load anyway as unsigned" has to be offered by the launcher). No network, no windows.
 */
class LauncherSignaturesTest {
    static final long AUTHOR = 76561198000000001L;
    static final HexFormat HEX = HexFormat.of();

    @TempDir
    Path tmp;

    Path user, approvalsFile, steamLib;
    PrivateKey priv;
    String pubHex;

    @BeforeEach
    void setUp() throws Exception {
        user = tmp.resolve("Zomboid");
        steamLib = tmp.resolve("Steam");
        approvalsFile = tmp.resolve(".krl_zombud").resolve("mod_approvals.json");
        Files.createDirectories(approvalsFile.getParent());
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        priv = kp.getPrivate();
        byte[] der = kp.getPublic().getEncoded();
        pubHex = HEX.formatHex(Arrays.copyOfRange(der, der.length - 32, der.length));
    }

    /** A mod with one jar; its .zbs is signed with the author's key, or garbage when {@code goodSignature} is false. */
    Path mod(String id, String content, boolean goodSignature) throws Exception {
        return modIn(user.resolve("mods").resolve(id).resolve("42"), id, content, goodSignature);
    }

    /** The same, installed from Workshop item {@code workshopId} (a Steam library under tmp). */
    Path workshopMod(long workshopId, String id, String content, boolean goodSignature) throws Exception {
        Path dir = steamLib.resolve("steamapps/workshop/content/108600").resolve(Long.toString(workshopId))
            .resolve("mods").resolve(id).resolve("42");
        return modIn(dir, id, content, goodSignature);
    }

    Path modIn(Path dir, String id, String content, boolean goodSignature) throws Exception {
        Files.createDirectories(dir.resolve("media/java"));
        Files.writeString(dir.resolve("mod.info"), "name=" + id + "\nid=" + id + "\njavaJarFile=media/java/" + id + ".jar\n"
            + "javaPkgName=com.example." + id.toLowerCase() + "\nKRLVersionMin=0.1.0-alpha\n");
        Path jar = dir.resolve("media/java/" + id + ".jar");
        Files.writeString(jar, content);
        String sha = HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        String sig;
        if (goodSignature) {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(priv);
            s.update(ZbsVerifier.canonicalMessage(AUTHOR, sha));
            sig = HEX.formatHex(s.sign());
        } else {
            sig = "ab".repeat(64);
        }
        Files.writeString(ZbsVerifier.zbsPathFor(jar), "ZBS\nSteamID64:" + AUTHOR + "\nSignature:" + sig + "\n", StandardCharsets.UTF_8);
        return jar;
    }

    /** The author's key, as an earlier successful check left it in verified_author_keys.json. */
    VerifiedKeyCache knownKey() {
        VerifiedKeyCache cache = new VerifiedKeyCache(approvalsFile.resolveSibling(VerifiedKeyCache.FILE_NAME), SigLog.NONE);
        cache.remember(AUTHOR, pubHex);
        return cache;
    }

    ModCatalog bare() {
        Map<String, InstalledMod> installed = ModScanner.scan(ModScanner.roots(user, List.of(steamLib)), "42.22.2", null);
        return ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "0.1.0-alpha", installed, approvalsFile);
    }

    ModCatalog catalog() {
        ModCatalog c = bare();
        c.setSignatures(JarSignatures.offline(knownKey()));
        return c;
    }

    /** What LaunchFlow.prepare does around the dialog: resolve, verify off the EDT, resolve again. */
    static Resolver.Resolution checked(ModCatalog c, String... ids) {
        Resolver.Resolution r = c.resolve(List.of(ids));
        c.verifySignatures(r);
        return c.resolve(List.of(ids));
    }

    static Resolver.Jar jarOf(Resolver.Resolution r, String id) {
        return r.entries().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow().jars().get(0);
    }

    static boolean has(Resolver.Resolution r, String id, Resolver.Kind kind) {
        return r.entries().stream().filter(e -> e.id().equals(id))
            .anyMatch(e -> e.problems().stream().anyMatch(p -> p.kind() == kind));
    }

    @Test
    void validSignatureIsAnOrdinaryRow() throws Exception {
        mod("Good", "good jar", true);
        Resolver.Resolution r = checked(catalog(), "Good");
        Resolver.Jar j = jarOf(r, "Good");
        assertEquals(Resolver.SigState.VALID, j.sig().state());
        assertEquals("Signed by Steam user " + AUTHOR, j.sig().detail());
        ApprovalPrompt p = ApprovalPrompt.of(r);
        assertEquals(1, p.rows().size());
        assertFalse(p.rows().get(0).invalid());
        ApprovalPrompt.Outcome o = p.decide(ApprovalPrompt.Choice.ALLOW, Set.of(), false);
        assertEquals(List.of(j), o.allow());
    }

    @Test
    void invalidSignatureNeedsTheExplicitChoiceAndSavesLoadAsUnsigned() throws Exception {
        mod("Bad", "bad jar", false);
        ModCatalog c = catalog();
        Resolver.Resolution r = checked(c, "Bad");
        Resolver.Jar j = jarOf(r, "Bad");
        assertTrue(j.signatureInvalid());
        assertNull(j.approved());
        assertTrue(has(r, "Bad", Resolver.Kind.SIGNATURE_INVALID));

        ApprovalPrompt p = ApprovalPrompt.of(r);
        assertEquals(1, p.invalidRows().size());
        // "Allow" alone never allows it: the row stays undecided, nothing is written, the session leaves it out
        ApprovalPrompt.Outcome plain = p.decide(ApprovalPrompt.Choice.ALLOW, Set.of(), false);
        assertTrue(plain.isEmpty());
        // ticked but the second confirmation refused: still nothing
        assertTrue(ApprovalPrompt.needsConfirmation(ApprovalPrompt.Choice.ALLOW, Set.of(j)));
        assertTrue(p.decide(ApprovalPrompt.Choice.ALLOW, Set.of(j), false).isEmpty());

        ApprovalPrompt.Outcome yes = p.decide(ApprovalPrompt.Choice.ALLOW, Set.of(j), true);
        assertEquals(List.of(j), yes.loadAsUnsigned());
        assertTrue(yes.allow().isEmpty());
        c.apply(r, yes);

        Approvals a = Approvals.load(approvalsFile);
        assertEquals(Boolean.TRUE, a.decision(j.sha256()));
        assertTrue(a.loadAsUnsigned(j.sha256()), "the agent's session mode honours only load_as_unsigned");

        // a fresh catalog (next launcher start) now lets it into the session as approved
        Resolver.Resolution again = checked(catalog(), "Bad");
        assertEquals(Boolean.TRUE, jarOf(again, "Bad").approved());
        assertTrue(ApprovalPrompt.of(again).isEmpty());
    }

    @Test
    void aPlainEarlierAllowDoesNotCountForAnInvalidJar() throws Exception {
        Path jar = mod("Bad", "bad jar", false);
        String sha = HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        Approvals a = Approvals.load(approvalsFile);
        a.decide("Bad", null, sha, true); // e.g. from the v2 build, before the launcher checked signatures
        a.save();
        Resolver.Jar j = jarOf(checked(catalog(), "Bad"), "Bad");
        assertNull(j.approved(), "only an explicit Load anyway as unsigned counts");
    }

    @Test
    void hardBlockSettingBlocksAndOffersNoChoice() throws Exception {
        mod("Bad", "bad jar", false);
        LoaderConfig cfg = LoaderConfig.load(approvalsFile.resolveSibling(LoaderConfig.FILE_NAME));
        cfg.setBlockInvalidSignatures(true);
        cfg.save();
        ModCatalog c = catalog();
        assertTrue(c.blockInvalidSignatures());
        Resolver.Resolution r = checked(c, "Bad");
        assertTrue(has(r, "Bad", Resolver.Kind.SIGNATURE_BLOCKED));
        assertTrue(r.entries().stream().filter(e -> e.id().equals("Bad")).findFirst().orElseThrow().jars().isEmpty());
        ApprovalPrompt p = ApprovalPrompt.of(r);
        assertTrue(p.rows().isEmpty());
        assertEquals(1, p.blocked().size());
        assertTrue(p.blocked().get(0).blocked());
    }

    @Test
    void unknownAuthorOfflineReadsNotVerifiedAndIsAnOrdinaryRow() throws Exception {
        mod("Other", "other jar", true);
        ModCatalog c = bare();
        c.setSignatures(JarSignatures.offline(ZbsVerifier.KeyCache.NONE)); // no key anywhere
        Resolver.Resolution r = checked(c, "Other");
        Resolver.Jar j = jarOf(r, "Other");
        assertEquals(Resolver.SigState.UNVERIFIED, j.sig().state());
        assertTrue(j.sig().detail().startsWith(JarSignatures.NOT_VERIFIED_OFFLINE), j.sig().detail());
        ApprovalPrompt p = ApprovalPrompt.of(r);
        assertFalse(p.rows().get(0).invalid());
        assertEquals(List.of(j), p.decide(ApprovalPrompt.Choice.ALLOW, Set.of(), false).allow());
    }

    @Test
    void denyDeniesEveryRowIncludingInvalidOnes() throws Exception {
        mod("Good", "good jar", true);
        mod("Bad", "bad jar", false);
        ModCatalog c = catalog();
        Resolver.Resolution r = checked(c, "Good", "Bad");
        ApprovalPrompt p = ApprovalPrompt.of(r);
        ApprovalPrompt.Outcome o = p.decide(ApprovalPrompt.Choice.DENY, Set.of(jarOf(r, "Bad")), true);
        assertEquals(2, o.deny().size());
        assertTrue(o.loadAsUnsigned().isEmpty());
        assertNull(p.decide(ApprovalPrompt.Choice.CANCEL, Set.of(), false));
    }

    @Test
    void invalidRowIsRedWithTheWarning() throws Exception {
        mod("Bad", "bad jar", false);
        ApprovalPrompt p = ApprovalPrompt.of(checked(catalog(), "Bad"));
        String label = ApprovalPrompt.rowLabel(p.rows().get(0));
        assertTrue(label.contains("SIGNATURE INVALID"), label);
        assertTrue(p.intro().contains("Load anyway as unsigned"), p.intro());
    }

    // ---- Workshop uploader binding (the agent's check, now in the launcher too) -----------------------------------

    static final long ITEM = 3709229404L;

    /** Signatures with the author's key cached, no profile fetch, and {@code lookup} for uploaders. */
    ModCatalog workshopCatalog(JarSignatures.UploaderLookup lookup) {
        ModCatalog c = bare();
        c.setSignatures(new JarSignatures(knownKey(), null, lookup));
        return c;
    }

    @Test
    void workshopJarSignedByTheUploaderIsValid() throws Exception {
        workshopMod(ITEM, "Ws", "ws jar", true);
        AtomicInteger calls = new AtomicInteger();
        ModCatalog c = workshopCatalog(ids -> {
            calls.incrementAndGet();
            assertEquals(Set.of(ITEM), Set.copyOf(ids));
            return Map.of(ITEM, AUTHOR);
        });
        Resolver.Jar j = jarOf(checked(c, "Ws"), "Ws");
        assertEquals(Resolver.SigState.VALID, j.sig().state());
        assertEquals("Signed by Steam user " + AUTHOR, j.sig().detail());
        checked(c, "Ws");
        assertEquals(1, calls.get(), "uploaders and results are kept for the launcher's lifetime");
    }

    @Test
    void workshopJarSignedBySomeoneElseThanTheUploaderIsInvalid() throws Exception {
        workshopMod(ITEM, "Ws", "ws jar", true);
        ModCatalog c = workshopCatalog(ids -> Map.of(ITEM, AUTHOR + 7));
        Resolver.Resolution r = checked(c, "Ws");
        Resolver.Jar j = jarOf(r, "Ws");
        assertEquals(Resolver.SigState.INVALID, j.sig().state());
        assertTrue(j.signatureInvalid());
        assertTrue(j.sig().detail().contains("does not match Workshop item uploader"), j.sig().detail());
        assertTrue(has(r, "Ws", Resolver.Kind.SIGNATURE_INVALID));
        assertEquals(1, ApprovalPrompt.of(r).invalidRows().size());
    }

    @Test
    void uploaderLookupOfflineSkipsTheBindingAndSaysSo_thenRetries() throws Exception {
        workshopMod(ITEM, "Ws", "ws jar", true);
        AtomicInteger calls = new AtomicInteger();
        ModCatalog c = workshopCatalog(ids -> {
            if (calls.incrementAndGet() == 1) throw new IOException("Steam request timed out");
            return Map.of(ITEM, AUTHOR + 7);
        });
        Resolver.Jar j = jarOf(checked(c, "Ws"), "Ws");
        assertEquals(Resolver.SigState.VALID, j.sig().state(), "like the agent: binding skipped, the key still verifies");
        assertEquals("Signed by Steam user " + AUTHOR + "; " + JarSignatures.UPLOADER_NOT_CHECKED, j.sig().detail());
        assertFalse(j.signatureInvalid());
        assertEquals(1, calls.get());

        // the next launch asks again, and now the uploader is known (and isn't the signer)
        Resolver.Jar again = jarOf(checked(c, "Ws"), "Ws");
        assertEquals(2, calls.get());
        assertEquals(Resolver.SigState.INVALID, again.sig().state());
    }

    @Test
    void unsignedAndLocalJarsNeedNoUploaderLookup() throws Exception {
        Path jar = workshopMod(ITEM, "Plain", "plain jar", true);
        Files.delete(ZbsVerifier.zbsPathFor(jar)); // unsigned Workshop jar
        mod("Good", "good jar", true);            // signed local jar: no Workshop item
        ModCatalog c = workshopCatalog(ids -> {
            throw new AssertionError("no uploader lookup needed for " + ids);
        });
        Resolver.Resolution r = checked(c, "Plain", "Good");
        assertEquals(Resolver.SigState.UNSIGNED, jarOf(r, "Plain").sig().state());
        assertEquals(Resolver.SigState.VALID, jarOf(r, "Good").sig().state());
        assertEquals("Signed by Steam user " + AUTHOR, jarOf(r, "Good").sig().detail());
    }

    @Test
    void offlineSignaturesSayTheUploaderWasNotChecked() throws Exception {
        workshopMod(ITEM, "Ws", "ws jar", true);
        ModCatalog c = bare();
        c.setSignatures(JarSignatures.offline(knownKey()));
        Resolver.Jar j = jarOf(checked(c, "Ws"), "Ws");
        assertEquals(Resolver.SigState.VALID, j.sig().state());
        assertTrue(j.sig().detail().endsWith(JarSignatures.UPLOADER_NOT_CHECKED), j.sig().detail());
    }
}
