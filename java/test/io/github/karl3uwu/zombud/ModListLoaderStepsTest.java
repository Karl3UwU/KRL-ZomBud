package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.ModFlags.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.ModApprovals.SignatureGate;
import io.github.karl3uwu.zombud.ModListLoader.Decision;
import io.github.karl3uwu.zombud.ModListLoader.LoadRun;
import io.github.karl3uwu.zombud.ModListLoader.ModCtx;
import io.github.karl3uwu.zombud.ModListLoader.StructuralSkip;
import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;

/**
 * The steps of {@link ModListLoader#loadMods} that run without the game: the skip decision, the status text, the
 * approval-dialog entry and the per-jar status record. A fresh {@link LoaderContext} per test; nothing is saved to the
 * real {@code ~/.krl_zombud}.
 */
class ModListLoaderStepsTest {
    private static final SteamID64 AUTHOR = new SteamID64(76561198000000001L);
    private static final String HASH = "b".repeat(64);

    private static final ZBSVerifier.CheckResult VALID = new ZBSVerifier.CheckResult(new ModFlags(MF_VALID | MF_SIGNED),
        AUTHOR, AUTHOR, "", null, new ZBSVerifier.ValidSignature(AUTHOR));
    private static final ZBSVerifier.CheckResult INVALID = new ZBSVerifier.CheckResult(new ModFlags(MF_SIGNED), AUTHOR,
        AUTHOR, "Invalid signature.", "invalid ZBS: bad", new ZBSVerifier.InvalidSignature(AUTHOR, "bad"));

    @TempDir
    Path tempDir;

    @BeforeEach
    @AfterEach
    void reset() {
        LoaderContext.reset();
    }

    private JavaModInfo info(Path jar, String pkg, String name) {
        return new JavaModInfo(tempDir.resolve("mod.info"), jar, pkg, null, null, name, false);
    }

    private static ModCtx ctx(String modId, Path jar, String hash, SteamWorkshop.BanInfo ban, ZBSVerifier.CheckResult zbs) {
        boolean banned = ban != null && Boolean.TRUE.equals(ban.status());
        return new ModCtx(modId, jar, hash, null, null, ban, banned, zbs);
    }

    private static ModCtx ctx(String modId, Path jar, ZBSVerifier.CheckResult zbs) {
        return ctx(modId, jar, HASH, null, zbs);
    }

    private Path jar(String name) throws Exception {
        Path p = tempDir.resolve(name);
        Files.write(p, new byte[] {1, 2, 3});
        return p;
    }

    // ---- skipReason ----

    @Test
    void skipReason_structural() {
        JarDecisionTable t = new JarDecisionTable();
        assertEquals(" (package a.b is overridden by later mod)", ModListLoader.skipReason(StructuralSkip.OVERRIDDEN_BY_LATER,
            info(null, "a.b", null), ctx("M", null, VALID), SignatureGate.NORMAL, t, "prompt"));
        assertEquals(" (loaded as Java agent, skipping normal mod loading) (null not found)",
            ModListLoader.skipReason(StructuralSkip.SELF_OR_UPSTREAM, info(null, ModIdentity.AGENT_PKG, null),
                ctx(ModIdentity.MOD_ID, null, VALID), SignatureGate.NORMAL, t, "prompt"));
        String upstream = ModListLoader.skipReason(StructuralSkip.SELF_OR_UPSTREAM, info(null, ModIdentity.LEGACY_JAVA_PKG, null),
            ctx(ModIdentity.LEGACY_MOD_ID, null, VALID), SignatureGate.NORMAL, t, "prompt");
        assertTrue(upstream.startsWith(" (upstream ZombieBuddy mod: its Java code is not loaded"), upstream);
    }

    @Test
    void skipReason_steamBan_beforeSignatureAndPolicy() {
        JarDecisionTable t = new JarDecisionTable();
        t.put(HASH, Boolean.TRUE);
        assertEquals(" (Steam Workshop mod is banned: spam, modId=M)", ModListLoader.skipReason(null, info(null, "p", null),
            ctx("M", null, HASH, new SteamWorkshop.BanInfo(true, "spam"), INVALID), SignatureGate.BLOCKED, t, "prompt"));
        assertEquals(" (Steam Workshop mod is banned, modId=M)", ModListLoader.skipReason(null, info(null, "p", null),
            ctx("M", null, HASH, new SteamWorkshop.BanInfo(true, null), VALID), SignatureGate.NORMAL, t, "prompt"));
    }

    @Test
    void skipReason_signatureGates() {
        JarDecisionTable t = new JarDecisionTable();
        t.put(HASH, Boolean.TRUE); // a plain allow does not override an invalid signature
        assertEquals(" (invalid ZBS: bad; block_invalid_signatures=true, modId=M)", ModListLoader.skipReason(null,
            info(null, "p", null), ctx("M", null, INVALID), SignatureGate.BLOCKED, t, "prompt"));
        assertEquals(" (invalid ZBS: bad; not approved to load anyway as unsigned, modId=M)", ModListLoader.skipReason(null,
            info(null, "p", null), ctx("M", null, INVALID), SignatureGate.INVALID_NEEDS_EXPLICIT, t, "prompt"));

        JarDecisionTable unsigned = new JarDecisionTable();
        unsigned.putLoadAsUnsigned(HASH);
        assertNull(ModListLoader.skipReason(null, info(null, "p", null), ctx("M", null, INVALID),
            SignatureGate.INVALID_NEEDS_EXPLICIT, unsigned, "prompt"), "explicit load-anyway-as-unsigned loads");
    }

    @Test
    void skipReason_policy() {
        JarDecisionTable t = new JarDecisionTable();
        LoaderContext.current().jarPolicy = ModApprovals.POLICY_DENY_NEW;
        assertEquals(" (blocked by policy=deny-new, modId=M)", ModListLoader.skipReason(null, info(null, "p", null),
            ctx("M", null, VALID), SignatureGate.NORMAL, t, ModApprovals.POLICY_DENY_NEW));
        t.put(HASH, Boolean.TRUE);
        assertNull(ModListLoader.skipReason(null, info(null, "p", null), ctx("M", null, VALID), SignatureGate.NORMAL, t,
            ModApprovals.POLICY_DENY_NEW), "stored allow");
        t.put(HASH, Boolean.FALSE);
        assertNotNull(ModListLoader.skipReason(null, info(null, "p", null), ctx("M", null, VALID), SignatureGate.NORMAL, t,
            ModApprovals.POLICY_DENY_NEW), "stored deny");
        assertNotNull(ModListLoader.skipReason(null, info(null, "p", null), ctx("M", null, null, null, VALID),
            SignatureGate.NORMAL, new JarDecisionTable(), ModApprovals.POLICY_DENY_NEW), "unreadable jar (no hash)");
    }

    @Test
    void skipReason_allowAll_storesTheAllow() {
        LoaderContext lc = LoaderContext.current();
        lc.jarPolicy = ModApprovals.POLICY_ALLOW_ALL;
        JarDecisionTable t = new JarDecisionTable();
        assertNull(ModListLoader.skipReason(null, info(null, "p", null), ctx("M", null, ZBSVerifier.CheckResult.DISABLED),
            SignatureGate.NORMAL, t, ModApprovals.POLICY_ALLOW_ALL));
        assertEquals(Boolean.TRUE, t.get(HASH));
        assertTrue(lc.modApprovalsDirty);
        assertEquals(1, lc.storedEntries.size());
    }

    // ---- statusReason / modDisplayName ----

    @Test
    void statusReason() {
        assertEquals("(x)", ModListLoader.statusReason(new Decision(true, " (x)", null), SignatureGate.NORMAL));
        assertEquals("loaded", ModListLoader.statusReason(new Decision(false, "", null), SignatureGate.NORMAL));
        assertEquals("loaded as unsigned (INVALID signature, your explicit choice)",
            ModListLoader.statusReason(new Decision(false, "", null), SignatureGate.INVALID_NEEDS_EXPLICIT));
    }

    @Test
    void modDisplayName() {
        assertEquals("Nice", ModListLoader.modDisplayName(info(null, "p", "Nice"), "M"));
        assertEquals("M", ModListLoader.modDisplayName(info(null, "p", "  "), "M"));
        assertEquals("", ModListLoader.modDisplayName(info(null, "p", null), null));
    }

    // ---- LoadRun.pendingEntry ----

    @Test
    void pendingEntry_trustedAuthor_allowedForSessionWithoutDialog() throws Exception {
        LoaderContext lc = LoaderContext.current();
        ModApprovals.storeTrustedAuthor(AUTHOR);
        LoadRun run = new LoadRun(lc);
        Path jar = jar("a.jar");
        assertNull(run.pendingEntry(info(jar, "p", "A"), ctx("A", jar, VALID), new HashSet<>()));
        assertEquals(Boolean.TRUE, run.approvals.get(HASH));
        assertTrue(lc.storedEntries.isEmpty(), "trusted-author approvals are not stored");
    }

    @Test
    void pendingEntry_savedDecision_skipsDialog_unlessForced() throws Exception {
        LoaderContext lc = LoaderContext.current();
        LoadRun run = new LoadRun(lc);
        run.approvals.put(HASH, Boolean.TRUE);
        Path jar = jar("a.jar");
        assertNull(run.pendingEntry(info(jar, "p", "A"), ctx("A", jar, VALID), new HashSet<>()));

        lc.forceApprovalDialog = true;
        JarBatchApprovalProtocol.Entry e = run.pendingEntry(info(jar, "p", "A"), ctx("A", jar, VALID), new HashSet<>());
        assertNotNull(e);
        assertEquals(Boolean.TRUE, e.decision, "pre-filled with the saved decision");
        assertEquals("A", e.modDisplayName);
        assertNotNull(e.date);
    }

    @Test
    void pendingEntry_invalidSignature_defaultsToDeny_andIsRemembered() throws Exception {
        LoadRun run = new LoadRun(LoaderContext.current());
        run.approvals.put(HASH, Boolean.TRUE); // a plain allow does not count for an invalid signature
        Path jar = jar("a.jar");
        Set<String> invalid = new HashSet<>();
        JarBatchApprovalProtocol.Entry e = run.pendingEntry(info(jar, "p", null), ctx("A", jar, INVALID), invalid);
        assertNotNull(e);
        assertEquals(Boolean.FALSE, e.decision);
        assertTrue(e.zbs.signatureInvalid());
        assertEquals(Set.of(HASH), invalid);
    }

    @Test
    void pendingEntry_steamBanned_alwaysAsks() throws Exception {
        ModApprovals.storeTrustedAuthor(AUTHOR);
        LoadRun run = new LoadRun(LoaderContext.current());
        run.approvals.put(HASH, Boolean.TRUE);
        Path jar = jar("a.jar");
        JarBatchApprovalProtocol.Entry e = run.pendingEntry(info(jar, "p", null),
            ctx("A", jar, HASH, new SteamWorkshop.BanInfo(true, "spam"), VALID), new HashSet<>());
        assertNotNull(e);
        assertEquals("spam", e.steamBan.reason());
        assertFalse(e.flags.has(MF_TRUST_AUTHOR));
    }

    // ---- LoadRun.decide / recordStatus ----

    private LoadRun runWith(List<JavaModInfo> infos, List<ModCtx> ctxs) {
        LoadRun run = new LoadRun(LoaderContext.current());
        for (int i = 0; i < infos.size(); i++) {
            run.jModInfos.add(infos.get(i));
            run.jModIds.add(ctxs.get(i).modId());
            run.modContexts.add(ctxs.get(i));
        }
        run.computeStructuralSkips();
        return run;
    }

    @Test
    void decide_recordsStatusByCanonicalPath() throws Exception {
        LoaderContext lc = LoaderContext.current();
        Path loaded = jar("loaded.jar");
        Path denied = jar("denied.jar");
        Path missing = tempDir.resolve("missing.jar");
        String deniedHash = "c".repeat(64);
        LoadRun run = runWith(
            List.of(info(loaded, "p.one", null), info(denied, "p.two", null), info(missing, "p.three", null)),
            List.of(ctx("One", loaded, VALID), ctx("Two", denied, deniedHash, null, VALID), ctx("Three", missing, VALID)));
        run.approvals.put(HASH, Boolean.TRUE);
        run.approvals.put(deniedHash, Boolean.FALSE);
        run.decide();

        assertEquals(3, run.decisions.size());
        assertFalse(run.decisions.get(0).skip());
        assertTrue(run.decisions.get(1).skip());
        assertEquals(" (blocked by policy=prompt, modId=Two)", run.decisions.get(1).skipReason());
        assertTrue(run.decisions.get(2).skip());
        assertEquals(" (cannot resolve JAR path)", run.decisions.get(2).skipReason());
        assertNull(run.decisions.get(2).canonicalJarPath());

        Loader.JavaModLoadState s1 = lc.jarLoadStatus.get(loaded.toRealPath());
        assertEquals("loaded", s1.reason());
        assertTrue(s1.flags().has(MF_ACTIVE));
        assertEquals(Boolean.TRUE, s1.decision());
        assertEquals("One", lc.jarModIds.get(loaded.toRealPath()));

        Loader.JavaModLoadState s2 = lc.jarLoadStatus.get(denied.toRealPath());
        assertEquals("(blocked by policy=prompt, modId=Two)", s2.reason());
        assertFalse(s2.flags().has(MF_ACTIVE));
        assertEquals(2, lc.jarLoadStatus.size(), "an unresolvable jar gets no status");
    }

    @Test
    void decide_patchFailedJarStaysOff() throws Exception {
        LoaderContext lc = LoaderContext.current();
        Path jar = jar("a.jar");
        lc.disabledJars.add(jar.toRealPath());
        LoadRun run = runWith(List.of(info(jar, "p", null)), List.of(ctx("A", jar, VALID)));
        run.approvals.put(HASH, Boolean.TRUE);
        run.decide();
        assertFalse(run.decisions.get(0).skip(), "the decision itself still allows it");
        Loader.JavaModLoadState s = lc.jarLoadStatus.get(jar.toRealPath());
        assertEquals(Loader.STATUS_PATCH_FAILED, s.reason());
        assertFalse(s.flags().has(MF_ACTIVE));
        assertTrue(s.flags().has(MF_PATCH_FAILED));
    }

    @Test
    void decide_laterPackageOverridesEarlier() throws Exception {
        Path a = jar("a.jar");
        Path b = jar("b.jar");
        LoadRun run = runWith(List.of(info(a, "same.pkg", null), info(b, "same.pkg", null)),
            List.of(ctx("A", a, VALID), ctx("B", b, VALID)));
        assertEquals(java.util.Arrays.asList(StructuralSkip.OVERRIDDEN_BY_LATER, null), run.structuralSkips);
        run.approvals.put(HASH, Boolean.TRUE);
        run.decide();
        assertTrue(run.decisions.get(0).skip());
        assertFalse(run.decisions.get(1).skip());
    }
}
