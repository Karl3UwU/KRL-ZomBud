package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.ModFlags.*;
import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.ModApprovals.SignatureGate;

/**
 * "Load anyway as unsigned" for jars with an invalid .zbs signature (Karl3, 2026-11-29): decision logic only. A fresh
 * {@link LoaderContext} per test; nothing is saved to the real {@code ~/.krl_zombud}.
 */
class InvalidSignatureOverrideTest {
    private static final SteamID64 AUTHOR = new SteamID64(76561198000000001L);
    private static final String HASH = "a".repeat(64);

    private static final ZBSVerifier.CheckResult INVALID = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED), AUTHOR,
        AUTHOR, "Invalid signature.", "invalid ZBS: bad", new ZBSVerifier.InvalidSignature(AUTHOR, "bad"));
    private static final ZBSVerifier.CheckResult NO_KEY_ON_PROFILE = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED),
        AUTHOR, AUTHOR, "x", "invalid ZBS: no key", new ZBSVerifier.VerificationError(AUTHOR, "no key on profile"));
    private static final ZBSVerifier.CheckResult TRANSIENT = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED), AUTHOR,
        AUTHOR, ZBSVerifier.UNVERIFIED_NOTICE, null, new ZBSVerifier.VerificationError(AUTHOR, "timeout", List.of(), true));
    private static final ZBSVerifier.CheckResult VALID = new ZBSVerifier.CheckResult(new ModFlags(MF_VALID | MF_SIGNED),
        AUTHOR, AUTHOR, "", null, new ZBSVerifier.ValidSignature(AUTHOR));

    @BeforeEach
    @AfterEach
    void reset() {
        LoaderContext.reset();
    }

    // ---- gate ----

    @Test
    void invalid_settingOff_needsExplicitChoice_notBlocked() {
        assertEquals(SignatureGate.INVALID_NEEDS_EXPLICIT, ModApprovals.signatureGate(INVALID, false));
        assertEquals(SignatureGate.INVALID_NEEDS_EXPLICIT, ModApprovals.signatureGate(NO_KEY_ON_PROFILE, false));
        assertFalse(LoaderContext.current().blockInvalidSignatures, "default is off");
        assertEquals(SignatureGate.INVALID_NEEDS_EXPLICIT, ModApprovals.signatureGate(INVALID));
    }

    @Test
    void invalid_settingOn_isBlocked() {
        assertEquals(SignatureGate.BLOCKED, ModApprovals.signatureGate(INVALID, true));
        LoaderContext.current().blockInvalidSignatures = true;
        assertEquals(SignatureGate.BLOCKED, ModApprovals.signatureGate(INVALID));
    }

    @Test
    void otherStates_unchanged() {
        for (boolean block : new boolean[] {false, true}) {
            assertEquals(SignatureGate.NORMAL, ModApprovals.signatureGate(VALID, block));
            assertEquals(SignatureGate.NORMAL, ModApprovals.signatureGate(TRANSIENT, block), "network problem is not invalid");
            assertEquals(SignatureGate.NORMAL, ModApprovals.signatureGate(ZBSVerifier.CheckResult.DISABLED, block));
            assertEquals(SignatureGate.NORMAL, ModApprovals.signatureGate(ZBSVerifier.CheckResult.unsignedAllowed(null), block));
            assertEquals(SignatureGate.BLOCKED, ModApprovals.signatureGate(ZBSVerifier.CheckResult.missingNotAllowed(null), block),
                "allow_unsigned_mods=false keeps blocking");
        }
        assertFalse(ModApprovals.zbsInvalidSignature(TRANSIENT));
        assertFalse(ModApprovals.zbsInvalidSignature(ZBSVerifier.CheckResult.missingNotAllowed(null)));
    }

    @Test
    void preload_staysStrict() {
        assertTrue(ModApprovals.zbsBlockedStrict(INVALID));
        assertTrue(ModApprovals.zbsBlockedStrict(TRANSIENT));
        assertFalse(ModApprovals.zbsBlockedStrict(VALID));
    }

    // ---- decisions ----

    @Test
    void plainApprovalOfSameHash_doesNotCount_explicitDoes() {
        JarDecisionTable t = new JarDecisionTable();
        t.put(HASH, true);
        assertNull(ModApprovals.effectiveDecision(t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT), "asked again");
        assertEquals(Boolean.TRUE, ModApprovals.effectiveDecision(t, HASH, SignatureGate.NORMAL));
        t.putLoadAsUnsigned(HASH);
        assertEquals(Boolean.TRUE, ModApprovals.effectiveDecision(t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));
        t.put(HASH, false);
        assertFalse(t.isLoadAsUnsigned(HASH), "a later normal decision clears the mark");
        assertEquals(Boolean.FALSE, ModApprovals.effectiveDecision(t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));
    }

    @Test
    void allowAll_doesNotAutoAllowInvalid() {
        ModApprovals.setPolicy("allow-all");
        JarDecisionTable t = new JarDecisionTable();
        assertFalse(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));
        assertNull(t.get(HASH), "and no allow is recorded for it");
        assertTrue(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.NORMAL), "other jars still load");
    }

    @Test
    void denyNew_keepsInvalidBlocked_explicitChoiceStillLoads() {
        ModApprovals.setPolicy("deny-new");
        JarDecisionTable t = new JarDecisionTable();
        t.put(HASH, true);
        assertFalse(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));
        t.putLoadAsUnsigned(HASH);
        assertTrue(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));
    }

    @Test
    void blockedGate_neverLoads_evenWithExplicitChoice() {
        ModApprovals.setPolicy("allow-all");
        JarDecisionTable t = new JarDecisionTable();
        t.putLoadAsUnsigned(HASH);
        assertFalse(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.BLOCKED));
    }

    @Test
    void trustedAuthor_doesNotAutoAllowInvalid_andIsNotTrustedByTheDialog() {
        LoaderContext lc = LoaderContext.current();
        lc.replaceConfig(lc.config.withTrustedAuthor(AUTHOR));
        JarDecisionTable t = new JarDecisionTable();
        assertFalse(ModApprovals.isJarAllowedByPolicy("m", null, t, HASH, SignatureGate.INVALID_NEEDS_EXPLICIT));

        // The dialog answer "allow + trust author + save" for an invalid jar: stored as load-as-unsigned only.
        lc.replaceConfig(lc.config.withoutTrustedAuthor(AUTHOR));
        JarBatchApprovalProtocol.Entry e = entry(true, new ModFlags(MF_PERSIST | MF_TRUST_AUTHOR | MF_PRELOAD));
        ModApprovals.applyBatchApprovalLines(List.of(e), t, Set.of(HASH));
        assertTrue(t.isLoadAsUnsigned(HASH));
        assertTrue(lc.sessionJarDecisions.isLoadAsUnsigned(HASH));
        assertFalse(ModApprovals.isAuthorTrusted(AUTHOR), "author not trusted");
        assertTrue(lc.config.preload_mods().isEmpty(), "no preload");
        ModApprovalsStore.ModEntry stored = lc.storedEntries.get(0);
        assertTrue(stored.isLoadAsUnsigned());
        assertNull(stored.authorId);
    }

    @Test
    void responseThatHidesInvalidFlag_isStillTreatedAsInvalid() {
        JarBatchApprovalProtocol.Entry forged = new JarBatchApprovalProtocol.Entry("m", null, Path.of("m.jar"),
            Path.of("mod.info"), HASH, null, true, new ModFlags(MF_PERSIST | MF_TRUST_AUTHOR), "M",
            new JarBatchApprovalProtocol.Entry.ZBSignature(true, AUTHOR, "Author"), null);
        JarDecisionTable t = new JarDecisionTable();
        ModApprovals.applyBatchApprovalLines(List.of(forged), t, Set.of(HASH));
        assertTrue(t.isLoadAsUnsigned(HASH));
        assertFalse(ModApprovals.isAuthorTrusted(AUTHOR));
    }

    @Test
    void denyOfInvalid_isAPlainDenial() {
        JarDecisionTable t = new JarDecisionTable();
        ModApprovals.applyBatchApprovalLines(List.of(entry(false, new ModFlags(MF_PERSIST))), t, Set.of(HASH));
        assertEquals(Boolean.FALSE, t.get(HASH));
        assertFalse(LoaderContext.current().storedEntries.get(0).isLoadAsUnsigned());
    }

    @Test
    void storedFile_roundTrip_onlyExplicitEntriesCount() throws Exception {
        String json = "{\"formatVersion\":2,\"mods\":["
            + "{\"id\":\"a\",\"jar_hash\":\"" + "1".repeat(64) + "\",\"decision\":true},"
            + "{\"id\":\"b\",\"jar_hash\":\"" + "2".repeat(64) + "\",\"decision\":true,\"load_as_unsigned\":true},"
            + "{\"id\":\"c\",\"jar_hash\":\"" + "3".repeat(64) + "\",\"decision\":false,\"load_as_unsigned\":true}]}";
        ModApprovalsStore.FileData data = ModApprovalsStore.parse(null, json);
        JarDecisionTable t = ModApprovals.buildJarDecisionTable(data.mods);
        assertFalse(t.isLoadAsUnsigned("1".repeat(64)));
        assertTrue(t.isLoadAsUnsigned("2".repeat(64)));
        assertFalse(t.isLoadAsUnsigned("3".repeat(64)), "a denial is never a load-as-unsigned");
        String out = ModApprovalsStore.toJson(data);
        assertEquals(2, out.split("load_as_unsigned", -1).length - 1, "the mark survives a save");

        ModApprovalsStore.FileData plainData = new ModApprovalsStore.FileData();
        plainData.mods.add(new ModApprovalsStore.ModEntry("x", null, HASH, true, null, null));
        assertFalse(ModApprovalsStore.toJson(plainData).contains("load_as_unsigned"), "omitted for normal decisions");
    }

    @Test
    void entryHelpers() {
        JarBatchApprovalProtocol.Entry e = entry(null, ModFlags.EMPTY);
        assertTrue(e.zbs.invalid());
        assertFalse(e.zbs.valid());
        assertTrue(e.invalidSignatureOverridable());
        assertFalse(e.hardBlocked());
        e.flags = e.flags.with(MF_SIG_BLOCKED);
        assertTrue(e.hardBlocked());
        assertFalse(e.invalidSignatureOverridable());

        var unverified = new JarBatchApprovalProtocol.Entry.ZBSignature(false, AUTHOR, ZBSVerifier.UNVERIFIED_NOTICE);
        assertFalse(unverified.invalid(), "a network problem is not shown as invalid");
        assertTrue(unverified.unverified());
    }

    @Test
    void config_settingDefaultsOff_andRoundTrips() {
        Config old = KrlGson.PRETTY.fromJson("{\"trusted_authors\":[],\"preload_mods\":{}}", Config.class);
        assertFalse(old.block_invalid_signatures());
        Config on = KrlGson.PRETTY.fromJson("{\"block_invalid_signatures\":true}", Config.class);
        assertTrue(on.block_invalid_signatures());
        Config back = KrlGson.PRETTY.fromJson(KrlGson.PRETTY.toJson(on.withTrustedAuthor(AUTHOR)), Config.class);
        assertTrue(back.block_invalid_signatures(), "kept when the agent rewrites config.json");
    }

    private static JarBatchApprovalProtocol.Entry entry(Boolean decision, ModFlags flags) {
        return new JarBatchApprovalProtocol.Entry("m", null, Path.of("m.jar"), Path.of("mod.info"), HASH, null, decision,
            flags, "M", new JarBatchApprovalProtocol.Entry.ZBSignature(false, AUTHOR, "Invalid signature.", true), null);
    }
}
