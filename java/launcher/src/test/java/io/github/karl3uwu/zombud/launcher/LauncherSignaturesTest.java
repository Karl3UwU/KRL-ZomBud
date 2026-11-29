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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.Approvals;
import io.github.karl3uwu.zombud.core.AuthorRegistry;
import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.LoaderConfig;
import io.github.karl3uwu.zombud.core.ModScanner;
import io.github.karl3uwu.zombud.core.Resolver;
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

    Path user, approvalsFile;
    PrivateKey priv;
    String pubHex;

    @BeforeEach
    void setUp() throws Exception {
        user = tmp.resolve("Zomboid");
        approvalsFile = tmp.resolve(".krl_zombud").resolve("mod_approvals.json");
        Files.createDirectories(approvalsFile.getParent());
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        priv = kp.getPrivate();
        byte[] der = kp.getPublic().getEncoded();
        pubHex = HEX.formatHex(Arrays.copyOfRange(der, der.length - 32, der.length));
    }

    /** A mod with one jar; its .zbs is signed with the author's key, or garbage when {@code goodSignature} is false. */
    Path mod(String id, String content, boolean goodSignature) throws Exception {
        Path dir = user.resolve("mods").resolve(id).resolve("42");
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

    ModCatalog catalog() {
        Map<String, InstalledMod> installed = ModScanner.scan(ModScanner.roots(user, List.of()), "42.22.2", null);
        ModCatalog c = ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "0.1.0-alpha", installed, approvalsFile);
        AuthorRegistry registry = AuthorRegistry.of(Map.of(AUTHOR, new AuthorRegistry.Author(AUTHOR, "Test Author", List.of(pubHex))));
        c.setSignatures(JarSignatures.offline(registry, ZbsVerifier.KeyCache.NONE));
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
        assertTrue(j.sig().detail().contains("Test Author"), j.sig().detail());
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
        Map<String, InstalledMod> installed = ModScanner.scan(ModScanner.roots(user, List.of()), "42.22.2", null);
        ModCatalog c = ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "0.1.0-alpha", installed, approvalsFile);
        c.setSignatures(JarSignatures.offline(AuthorRegistry.EMPTY, ZbsVerifier.KeyCache.NONE)); // no key anywhere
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
}
