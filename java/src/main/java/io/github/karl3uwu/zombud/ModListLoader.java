package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.ModFlags.MF_ACTIVE;
import static io.github.karl3uwu.zombud.ModFlags.MF_NONE;
import static io.github.karl3uwu.zombud.ModFlags.MF_PERSIST;
import static io.github.karl3uwu.zombud.ModFlags.MF_PRELOAD;
import static io.github.karl3uwu.zombud.ModFlags.MF_SIGNED;
import static io.github.karl3uwu.zombud.ModFlags.MF_TRUST_AUTHOR;
import static io.github.karl3uwu.zombud.ModFlags.MF_VALID;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import io.github.karl3uwu.zombud.api.Reflect;
import zombie.GameWindow;
import zombie.gameStates.ChooseGameInfo;

/**
 * The in-game mod list path ({@code ZomboidFileSystem.loadMods}): pinned mod order, finding Java mods in the
 * active mod list, approval prompts, and loading the approved jars.
 */
final class ModListLoader {
    private ModListLoader() {}

    private static final List<String> PINNED_MOD_ORDER = List.of(
        ModIdentity.MOD_ID,
        ModIdentity.LEGACY_MOD_ID,
        "zdk",
        "ZModUnbork"
    );

    /** Why a mod's jar is skipped before any policy or signature check, or null when it isn't. */
    enum StructuralSkip {
        /** Our own mod.info (loaded as the agent) or upstream ZombieBuddy's: never loaded as an ordinary mod. */
        SELF_OR_UPSTREAM,
        /** A later mod in the list declares the same package. */
        OVERRIDDEN_BY_LATER
    }

    /**
     * The structural reason to skip {@code jModInfos.get(i)}, or null. Shared by the prompt batch and the load
     * loop so both always agree.
     */
    static StructuralSkip structuralSkip(String javaPkgName, int i, Map<String, Integer> lastPkgNameIndex) {
        if (ModIdentity.isNeverLoadedAsMod(javaPkgName)) {
            return StructuralSkip.SELF_OR_UPSTREAM;
        }
        Integer lastIdx = lastPkgNameIndex.get(javaPkgName);
        if (lastIdx != null && lastIdx > i) {
            return StructuralSkip.OVERRIDDEN_BY_LATER;
        }
        return null;
    }

    static void onEnterLoadMods(String activeMods) {
        LoaderContext.current().currModSetID = activeMods;
    }

    static void onExitLoadMods(String activeMods) {
        LoaderContext lc = LoaderContext.current();
        lc.prevModSetID = lc.currModSetID;
        lc.prevModSet = lc.currModSet;
        lc.currModSetID = null;
        lc.currModSet = null;
    }

    static void maybeReorderMods(List<String> mods) {
        if (!LoaderContext.current().config.auto_fix_mod_order()) return;
        if (Utils.isBlank(mods)) return;

        Map<String, Integer> before = pinnedModIndices(mods);
        int targetIndex = 0;
        for (String modId : before.keySet()) {
            moveModToIndex(mods, modId, targetIndex);
            targetIndex++;
        }
        for (Map.Entry<String, Integer> entry : before.entrySet()) {
            String modId = entry.getKey();
            int oldIndex = entry.getValue();
            int newIndex = mods.indexOf(modId);
            if (newIndex != oldIndex) {
                Logger.info("Auto-fix mod order: " + oldIndex + " -> " + newIndex + " " + modId);
            }
        }
    }

    private static Map<String, Integer> pinnedModIndices(List<String> mods) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String modId : PINNED_MOD_ORDER) {
            int index = mods.indexOf(modId);
            if (index >= 0) {
                out.put(modId, index);
            }
        }
        return out;
    }

    private static void moveModToIndex(List<String> mods, String modId, int index) {
        int oldIndex = mods.indexOf(modId);
        if (oldIndex < 0) return;
        mods.remove(oldIndex);
        mods.add(Math.min(index, mods.size()), modId);
    }

    /** The mod set id the game uses for the main-menu (default) mod list. */
    static final String DEFAULT_MOD_SET_ID = "default";

    /**
     * When the default mod list is loaded (that is, saved by the player), drops every registered preload mod that
     * is no longer in it. Needs no earlier snapshot of the list, so it also works on the first load of a run.
     *
     * @return the ids removed from the preload list
     */
    static List<String> dropPreloadsMissingFromDefaultList(String modSetId, java.util.Set<String> currentMods) {
        List<String> removed = new ArrayList<>();
        if (!DEFAULT_MOD_SET_ID.equals(modSetId) || currentMods == null) return removed;
        for (String modId : PreloadMods.getIds()) {
            if (currentMods.contains(modId)) continue;
            Logger.info("Preload mod '" + modId + "' is not in the default mod list; removing from preload.");
            PreloadMods.remove(modId);
            Watermark.setMidLine("Preload mod \"" + modId + "\" disabled. Restart the game to deactivate it.");
            removed.add(modId);
        }
        return removed;
    }

    /**
     * The ids to look at for Java parts: registered preload mods first (only those in {@code mods}), then
     * {@code mods} in order. Duplicates are left in; the caller skips ids it has seen.
     */
    static List<String> mergePreloadIds(List<String> preloadIds, List<String> mods) {
        HashSet<String> inList = new HashSet<>(mods);
        ArrayList<String> merged = new ArrayList<>();
        for (String id : preloadIds) {
            if (inList.contains(id)) merged.add(id);
        }
        merged.addAll(mods);
        return merged;
    }

    /**
     * Registers (or updates the jar path of) a preload mod after it was allowed: only when mod.info has
     * {@code javaPreload=true}, the jar manifest has {@code KRL-Preload: true}, and the signature check passed.
     *
     * @return true when the mod is (now) registered for preload
     */
    static boolean registerPreloadOnAllow(String modId, JavaModInfo jModInfo, Path jarPath, boolean signatureOk) {
        if (!signatureOk || jModInfo == null || !jModInfo.javaPreload()) return false;
        if (!PreloadMods.hasManifestPreload(jarPath)) {
            Logger.warn(modId + ": javaPreload=true but the jar manifest has no '" + PreloadMods.MANIFEST_ATTR
                + ": true'; not preloading.");
            return false;
        }
        PreloadMods.add(modId, jModInfo.infPath(), jarPath);
        return true;
    }

    static void loadMods(List<String> mods) {
        LoaderContext lc = LoaderContext.current();
        ArrayList<JavaModInfo> jModInfos = new ArrayList<>();
        ArrayList<String> jModIds = new ArrayList<>();
        HashSet<String> processedIds = new HashSet<>();

        lc.currModSet = new HashSet<>(mods);
        dropPreloadsMissingFromDefaultList(lc.currModSetID, lc.currModSet);

        // Preloaded mods go first, but only the ones that are in this mod list.
        List<String> mergedIds = mergePreloadIds(PreloadMods.getIds(), mods);
        JavaModInfo.resetMadeForZombieBuddy();

        Boolean isB42 = null;
        for (String mod_id : mergedIds) {
            if (Utils.isBlank(mod_id)) continue;
            if (processedIds.contains(mod_id)) continue;
            processedIds.add(mod_id);

            var mod = ChooseGameInfo.getAvailableModDetails(mod_id);
            if (mod == null) continue;

            if (isB42 == null) {
                Reflect r = Reflect.on(mod);
                isB42 = (r.getMethodHandle(String.class, "getVersionDir") != null)
                     && (r.getMethodHandle(String.class, "getCommonDir")  != null);
            }

            JavaModInfo jModInfo = isB42
                ? Utils.firstNonNull(
                        () -> JavaModInfo.parse( mod.getVersionDir() ),
                        () -> JavaModInfo.parse( mod.getCommonDir() ),
                        () -> JavaModInfo.parseMerged( mod.getCommonDir(), mod.getVersionDir() )
                        )
                : JavaModInfo.parse(mod.getDir()); // B41

            if (jModInfo != null) {
                jModInfos.add(jModInfo);
                jModIds.add(mod_id);
            }
        }

        String zbSummary = JavaModInfo.madeForZombieBuddySummary(JavaModInfo.madeForZombieBuddyMods().size());
        if (zbSummary != null) {
            Logger.warn(zbSummary);
        }

        Logger.info("java mod list to load:");
        JarLoader.printModList(jModInfos);

        // Find the last occurrence index for each package name
        Map<String, Integer> lastPkgNameIndex = new HashMap<>();
        for (int i = 0; i < jModInfos.size(); i++) {
            JavaModInfo jModInfo = jModInfos.get(i);
            lastPkgNameIndex.put(jModInfo.javaPkgName(), i);
        }

        // Process the list to determine which mods should be skipped
        ArrayList<Boolean> shouldSkipList = new ArrayList<>();
        ArrayList<String> skipReasons = new ArrayList<>();
        ArrayList<Path> canonicalJarPaths = new ArrayList<>();
        ModApprovalsStore.FileData fileData = ModApprovalsStore.load();
        // Store entries for persistence and build lookup table
        lc.storedEntries = new ArrayList<>(fileData.mods);
        lc.modApprovalsDirty = false;
        List<ModApprovalsStore.ModEntry> storedEntriesBefore = ModApprovals.copyStoredEntries(lc.storedEntries);
        JarDecisionTable approvals = ModApprovals.buildJarDecisionTable(lc.storedEntries);
        if (!lc.forceApprovalDialog) {
            ModApprovals.checkShiftKey();
        }
        if (!lc.forceApprovalDialog) {
            ModApprovals.applySessionDecisions(approvals);
        }
        if (lc.forceApprovalDialog) {
            Logger.info("Shift held during game load; forcing Java mod approval dialog.");
        }
        // Structural-only skip reasons (also used by the load loop below) — used to batch all PROMPT dialogs.
        ArrayList<StructuralSkip> structuralSkips = new ArrayList<>();
        for (int i = 0; i < jModInfos.size(); i++) {
            structuralSkips.add(structuralSkip(jModInfos.get(i).javaPkgName(), i, lastPkgNameIndex));
        }
        ModApprovals.ZBSContext zbsCtx = ModApprovals.loadZBSContext(jModInfos.stream().map(JavaModInfo::getWorkshopItemID).toList());
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetailsById = zbsCtx.workshopDetailsById();
        Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthorsBySteamId = zbsCtx.knownAuthorsBySteamId();

        // Pre-compute per-mod context to avoid duplicate work in prompt and load loops
        record ModCtx(String modId, Path jarPath, String hash, WorkshopItemID workshopItemId,
                      SteamWorkshop.ItemDetails workshopDetails, SteamWorkshop.BanInfo banInfo, boolean steamBanned,
                      ZBSVerifier.CheckResult zbsResult) {}
        List<ModCtx> modContexts = new ArrayList<>();

        for (int i = 0; i < jModInfos.size(); i++) {
            JavaModInfo jModInfo = jModInfos.get(i);
            String modId = jModIds.get(i); // filled together with jModInfos
            Path jarPath = jModInfo.jarPath();
            String hash = Utils.sha256Hex(jarPath);
            WorkshopItemID workshopItemId = jModInfo.getWorkshopItemID();
            SteamWorkshop.ItemDetails workshopDetails = workshopItemId != null ? workshopDetailsById.get(workshopItemId) : null;
            SteamWorkshop.BanInfo banInfo = workshopItemId == null
                ? new SteamWorkshop.BanInfo(null, "Workshop id not found in mod path.")
                : (workshopDetails != null ? workshopDetails.ban() : null);
            boolean steamBanned = banInfo != null && Boolean.TRUE.equals(banInfo.status());
            modContexts.add(new ModCtx(modId, jarPath, hash, workshopItemId, workshopDetails, banInfo, steamBanned,
                ModApprovals.zbsCheck(jarPath, hash, workshopItemId, zbsCtx)));
        }
        for (ModCtx ctx : modContexts) {
            ModApprovals.untrustAuthorForBannedMod(
                ctx.modId,
                ctx.jarPath,
                ctx.hash,
                ctx.workshopItemId,
                ctx.steamBanned,
                workshopDetailsById
            );
        }

        if (ModApprovals.POLICY_PROMPT.equals(lc.jarPolicy)) {
            // Late Shift re-check: on first boot the display window may not exist when
            // checkShiftKey() runs above (before workshop/ZBS work). By the time we reach
            // here the window is more likely to be ready, so try once more.
            if (!lc.forceApprovalDialog) {
                ModApprovals.checkShiftKey();
                if (lc.forceApprovalDialog) {
                    Logger.info("Shift held during game load (late detection); forcing Java mod approval dialog.");
                }
            }
            ArrayList<JarBatchApprovalProtocol.Entry> batchEntries = new ArrayList<>();
            Set<String> invalidSignatureHashes = new HashSet<>();
            for (int i = 0; i < jModInfos.size(); i++) {
                if (structuralSkips.get(i) != null) continue;

                ModCtx ctx = modContexts.get(i);
                if (ctx.hash == null) continue;

                JavaModInfo jModInfo = jModInfos.get(i);
                Date date = null; // ctx.jarPath is a readable file here: its hash is not null
                try { date = new Date(Files.getLastModifiedTime(ctx.jarPath).toMillis()); } catch (IOException ignored) {}
                String modDisplay = jModInfo.displayName();
                if (modDisplay == null || modDisplay.trim().isEmpty()) {
                    modDisplay = ctx.modId != null ? ctx.modId : "";
                }
                JarBatchApprovalProtocol.Entry.SteamBan steamBan = ctx.steamBanned
                    ? new JarBatchApprovalProtocol.Entry.SteamBan(ctx.banInfo != null ? ctx.banInfo.reason() : "")
                    : null;
                SteamID64 authorID = ctx.zbsResult.sid();
                ModFlags flags = ctx.zbsResult.flags();
                ModApprovals.SignatureGate gate = ModApprovals.signatureGate(ctx.zbsResult);
                boolean invalidSig = ModApprovals.zbsInvalidSignature(ctx.zbsResult);
                if (invalidSig) {
                    invalidSignatureHashes.add(ctx.hash);
                }
                JarBatchApprovalProtocol.Entry.ZBSignature zbs = new JarBatchApprovalProtocol.Entry.ZBSignature(
                    flags.hasAll(MF_SIGNED, MF_VALID),
                    authorID,
                    flags.hasAll(MF_SIGNED, MF_VALID) ? ModApprovals.authorDisplayName(authorID, knownAuthorsBySteamId) : ctx.zbsResult.notice(),
                    invalidSig
                );
                // For an invalid signature only a denial or an explicit "load anyway as unsigned" counts.
                Boolean decision = ModApprovals.effectiveDecision(approvals, ctx.hash, gate);
                if (decision == null) {
                    // When force-dialog skips applySessionDecisions, still surface session decisions
                    // so the user sees their earlier choices pre-filled in the dialog.
                    decision = ModApprovals.effectiveDecision(lc.sessionJarDecisions, ctx.hash, gate);
                }
                if (!lc.forceApprovalDialog && !ctx.steamBanned && zbs.valid() && ModApprovals.isAuthorTrusted(authorID)) {
                    // Auto-approve for this session only — trusted-author approvals are not persisted
                    // because the trust comes from the author record, not the specific JAR hash.
                    approvals.put(ctx.hash, Boolean.TRUE);
                    registerPreloadOnAllow(ctx.modId, jModInfo, ctx.jarPath, true);
                    continue;
                }
                if (!lc.forceApprovalDialog && !ctx.steamBanned) {
                    if (decision != null) {
                        // A saved (or this-session) decision skips the dialog, so register the preload here:
                        // otherwise only the trusted-author and dialog paths ever add it, and a moved jar stays stale.
                        if (Boolean.TRUE.equals(decision)) {
                            registerPreloadOnAllow(ctx.modId, jModInfo, ctx.jarPath,
                                zbs.valid() && !ModApprovals.zbsBlocked(ctx.zbsResult));
                        }
                        continue;
                    }
                }
                ModFlags entryFlags = new ModFlags(ModApprovals.isDecisionStored(ctx.hash, decision) ? MF_PERSIST : MF_NONE);
                if (gate == ModApprovals.SignatureGate.BLOCKED) {
                    entryFlags = entryFlags.with(ModFlags.MF_SIG_BLOCKED);
                }
                if (gate == ModApprovals.SignatureGate.INVALID_NEEDS_EXPLICIT && decision == null) {
                    decision = Boolean.FALSE; // default choice for an invalid signature is Deny
                }
                if (zbs.valid() && authorID != null && ModApprovals.isAuthorTrusted(authorID) && !ctx.steamBanned) {
                    entryFlags = entryFlags.with(MF_TRUST_AUTHOR);
                }
                final boolean bHasManifestPreload = PreloadMods.hasManifestPreload(ctx.jarPath);
                if (jModInfo.javaPreload() && zbs.valid() && bHasManifestPreload) {
                    entryFlags = entryFlags.with(MF_PRELOAD);
                } else if (jModInfo.javaPreload() || bHasManifestPreload) {
                    Logger.warn(ctx.modId + ": javaPreload=" + jModInfo.javaPreload() + ", hasManifestPreload=" + bHasManifestPreload
                        + ", zbs.valid()=" + zbs.valid());
                }
                batchEntries.add(new JarBatchApprovalProtocol.Entry(
                    ctx.modId,
                    ctx.workshopItemId,
                    ctx.jarPath,
                    jModInfo.infPath(),
                    ctx.hash,
                    date,
                    decision,
                    entryFlags,
                    modDisplay,
                    zbs,
                    steamBan
                ));
            }
            if (!batchEntries.isEmpty()) {
                if (lc.hasDoLoadingText) {
                    GameWindow.DoLoadingText("Waiting for Java mods approval…");
                }
                List<JarBatchApprovalProtocol.Entry> decided = batchEntries;
                try {
                    decided = ModApprovals.approvalFrontend().approvePendingMods(batchEntries);
                } finally {
                    if (lc.hasDoLoadingText) {
                        GameWindow.DoLoadingText("Loading Mods");
                    }
                }
                ModApprovals.applyBatchApprovalLines(decided, approvals, invalidSignatureHashes);
                lc.forceApprovalDialog = false; // reset after one batch, can be re-triggered by holding Shift on next load
            }
        }

        for (int i = 0; i < jModInfos.size(); i++) {
            JavaModInfo jModInfo = jModInfos.get(i);
            ModCtx ctx = modContexts.get(i);
            boolean shouldSkip = false;
            String skipReason = "";

            // Skip ourselves - we're loaded as a Java agent, not through normal mod loading.
            // Upstream ZombieBuddy's mod (javaPkgName me.zed_0xff.zombie_buddy) lands here too: its jar is never loaded.
            StructuralSkip structural = structuralSkips.get(i);
            if (structural == StructuralSkip.SELF_OR_UPSTREAM) {
                shouldSkip = true;
                skipReason = " (loaded as Java agent, skipping normal mod loading)" + SelfUpdater.getExclusionReasonSuffix(ctx.jarPath);
                if (ModIdentity.isLegacyModId(ctx.modId) || ModIdentity.LEGACY_JAVA_PKG.equals(jModInfo.javaPkgName())) {
                    skipReason = " (upstream ZombieBuddy mod: its Java code is not loaded, " + ModIdentity.DISPLAY_NAME + " is the active agent)";
                    Logger.warn("Upstream ZombieBuddy mod is enabled together with " + ModIdentity.DISPLAY_NAME
                        + ". Its Java code is not loaded. " + ModIdentity.DISPLAY_NAME + " is a separate fork: mods must"
                        + " require " + ModIdentity.MOD_ID + ". Disable or unsubscribe ZombieBuddy.");
                }
            }

            // Check if this mod's package name appears in a later mod
            if (structural == StructuralSkip.OVERRIDDEN_BY_LATER) {
                shouldSkip = true;
                skipReason = " (package " + jModInfo.javaPkgName() + " is overridden by later mod)";
            }

            if (!shouldSkip && ctx.steamBanned) {
                shouldSkip = true;
                skipReason = " (Steam Workshop mod is banned" + (!Utils.isBlank(ctx.banInfo.reason()) ? ": " + ctx.banInfo.reason() : "") + ", modId=" + ctx.modId + ")";
            }

            ModFlags flags = ctx.zbsResult == ZBSVerifier.CheckResult.DISABLED ? ModFlags.EMPTY : ctx.zbsResult.flags();
            ModApprovals.SignatureGate gate = ModApprovals.signatureGate(ctx.zbsResult);
            if (!shouldSkip && gate == ModApprovals.SignatureGate.BLOCKED) {
                shouldSkip = true;
                skipReason = " (" + ctx.zbsResult.blockReason()
                    + (ModApprovals.zbsInvalidSignature(ctx.zbsResult) ? "; block_invalid_signatures=true" : "")
                    + ", modId=" + ctx.modId + ")";
            }
            if (!shouldSkip && gate == ModApprovals.SignatureGate.INVALID_NEEDS_EXPLICIT
                    && !approvals.isLoadAsUnsigned(ctx.hash)) {
                shouldSkip = true;
                skipReason = " (" + ctx.zbsResult.blockReason() + "; not approved to load anyway as unsigned, modId="
                    + ctx.modId + ")";
            }

            if (flags.hasAll(MF_VALID, MF_SIGNED) && ModApprovals.isAuthorTrusted(ctx.zbsResult.uploaderID())) {
                flags = flags.with(MF_TRUST_AUTHOR);
            }

            // Enforce Java JAR policy for new/changed binaries.
            if (!shouldSkip && !ModApprovals.isJarAllowedByPolicy(ctx.modId, jModInfo, approvals, ctx.hash, gate)) {
                shouldSkip = true;
                skipReason = " (blocked by policy=" + lc.jarPolicy + ", modId=" + ctx.modId + ")";
            }

            Path canonicalJarPath = null;
            if (ctx.jarPath != null) {
                try {
                    canonicalJarPath = ctx.jarPath.toRealPath();
                } catch (IOException e) {
                    Logger.error("Cannot resolve canonical path for " + ctx.jarPath + ": " + e);
                    shouldSkip = true;
                    skipReason = " (cannot resolve JAR path)";
                }
            }

            shouldSkipList.add(shouldSkip);
            skipReasons.add(skipReason);
            canonicalJarPaths.add(canonicalJarPath);

            if (canonicalJarPath != null) {
                Boolean decision = null;
                if (ctx.hash != null) {
                    decision = approvals.get(ctx.hash);
                    if (ModApprovals.isDecisionStored(ctx.hash, decision)) {
                        flags = flags.with(MF_PERSIST);
                    }
                }
                if (!shouldSkip) {
                    flags = flags.with(MF_ACTIVE);
                }

                // merge in "sticky" flags like MF_ACTIVE or MF_PRELOAD
                Loader.JavaModLoadState prev = lc.jarLoadStatus.get(canonicalJarPath);
                if (prev != null) {
                    flags = flags.merge(prev.flags().getSticky());
                }
                String reason = shouldSkip ? skipReason.trim()
                    : (gate == ModApprovals.SignatureGate.INVALID_NEEDS_EXPLICIT ? "loaded as unsigned (INVALID signature, your explicit choice)" : "loaded");
                if (lc.disabledJars.contains(canonicalJarPath)) {
                    // turned off earlier this run by a failed patch check; it stays off until restart
                    flags = flags.without(MF_ACTIVE).with(ModFlags.MF_PATCH_FAILED);
                    reason = Loader.STATUS_PATCH_FAILED;
                }
                lc.jarModIds.put(canonicalJarPath, ctx.modId);

                lc.jarLoadStatus.put(canonicalJarPath, new Loader.JavaModLoadState(
                    ctx.modId,
                    canonicalJarPath,
                    flags,
                    reason,
                    ctx.hash,
                    decision
                ));
            }
        }

        // Save if anything changed
        if (lc.modApprovalsDirty
            && (!storedEntriesBefore.equals(lc.storedEntries)
                || lc.storedEntries.size() != storedEntriesBefore.size())) {
            ModApprovalsStore.FileData dataToSave = new ModApprovalsStore.FileData();
            dataToSave.mods = new ArrayList<>(lc.storedEntries);
            ModApprovalsStore.save(dataToSave);
        }
        lc.saveConfigIfDirty();

        if (!shouldSkipList.isEmpty()) {
            // Print excluded mods first
            for (int i = 0; i < jModInfos.size(); i++) {
                if (shouldSkipList.get(i)) {
                    JavaModInfo jModInfo = jModInfos.get(i);
                    String reason = skipReasons.get(i);
                    Logger.info("Excluded: " + jModInfo.infPath().toAbsolutePath() + reason);
                }
            }

            // Build list of mods that will be loaded
            ArrayList<JavaModInfo> modsToLoad = new ArrayList<>();
            for (int i = 0; i < jModInfos.size(); i++) {
                if (!shouldSkipList.get(i)) {
                    modsToLoad.add(jModInfos.get(i));
                }
            }
            Logger.info("java mod list after processing:");
            JarLoader.printModList(modsToLoad);
        }

        // Load only the mods that should be loaded
        for (int i = 0; i < jModInfos.size(); i++) {
            if (!shouldSkipList.get(i)) {
                // the status (MF_ACTIVE) is keyed by the canonical path; loadModJar marks it failed on false
                Path jar = canonicalJarPaths.get(i) != null ? canonicalJarPaths.get(i) : jModInfos.get(i).jarPath();
                JarLoader.loadModJar(jar, jModInfos.get(i).javaPkgName(), modContexts.get(i).hash,
                    Loader.Phase.MAIN, modContexts.get(i).modId);
            }
        }
        lc.patchReport.publish();
    }
}
