package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.ModFlags.MF_PERSIST;
import static io.github.karl3uwu.zombud.ModFlags.MF_PRELOAD;
import static io.github.karl3uwu.zombud.ModFlags.MF_SIGNED;
import static io.github.karl3uwu.zombud.ModFlags.MF_TRUST_AUTHOR;
import static io.github.karl3uwu.zombud.ModFlags.MF_VALID;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.lwjgl.glfw.GLFW;
import org.lwjglx.opengl.Display;

import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import io.github.karl3uwu.zombud.frontend.ModApprovalFrontend;
import io.github.karl3uwu.zombud.frontend.ModApprovalFrontends;

/**
 * Jar policy, ZBS signature checks, stored and session approval decisions, trusted authors and the approval
 * frontend. State lives in {@link LoaderContext}.
 */
final class ModApprovals {
    private ModApprovals() {}

    static final String POLICY_PROMPT       = "prompt";
    static final String POLICY_DENY_NEW     = "deny-new";
    static final String POLICY_ALLOW_ALL    = "allow-all";
    static final Set<String> VALID_POLICIES = Set.of(POLICY_PROMPT, POLICY_DENY_NEW, POLICY_ALLOW_ALL);

    // ---- policy --------------------------------------------------------------------------------------------

    /**
     * Write-once policy: must be set during Agent.premain, before any other Java mod is on the classpath.
     * Later attempts are logged and ignored, so a later-loading Java mod cannot switch to allow-all.
     * (Reflection/bytecode redefinition can still bypass this: same threat model as the approvals file.)
     */
    static void setPolicy(String value) {
        LoaderContext lc = LoaderContext.current();
        synchronized (lc) {
            if (lc.jarPolicyLocked) {
                Logger.warn("Ignoring attempt to change policy (already locked at '" + lc.jarPolicy + "')");
                return;
            }
            String v = value == null ? "" : value.trim().toLowerCase();
            if (!VALID_POLICIES.contains(v)) {
                Logger.warn("Invalid policy '" + value + "', keeping '" + lc.jarPolicy + "'. Valid: " + VALID_POLICIES);
                return;
            }
            lc.jarPolicy = v;
            lc.jarPolicyLocked = true;
            Logger.info("Policy set to '" + lc.jarPolicy + "' (locked)");
        }
    }

    static String getPolicy() {
        return LoaderContext.current().jarPolicy;
    }

    /** ZBS verification applies for every policy except {@code allow-all}. */
    private static boolean zbsSignatureChecksEnabled() {
        return !POLICY_ALLOW_ALL.equals(getPolicy());
    }

    // ---- ZBS -----------------------------------------------------------------------------------------------

    record ZBSContext(
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetailsById,
        Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthorsBySteamId
    ) {}

    static ZBSContext loadZBSContext(Iterable<WorkshopItemID> workshopIds) {
        Set<WorkshopItemID> ids = new HashSet<>();
        for (WorkshopItemID id : workshopIds) {
            if (id != null) ids.add(id);
        }
        return new ZBSContext(SteamWorkshop.fetchItemDetails(ids), KnownAuthors.loadAuthors());
    }

    /**
     * Signature check for one jar. With {@code policy=allow-all} the check still runs, but only a genuinely invalid
     * signature is reported (everything else, including a missing .zbs with {@code allow_unsigned_mods=false} and
     * an unverifiable one, reads as {@link ZBSVerifier.CheckResult#DISABLED}): an invalid signature is never
     * auto-allowed, not even by allow-all.
     */
    static ZBSVerifier.CheckResult zbsCheck(Path jarPath, String hash, WorkshopItemID workshopItemId, ZBSContext ctx) {
        if (jarPath == null || hash == null) {
            return ZBSVerifier.CheckResult.DISABLED;
        }
        boolean allowAll = !zbsSignatureChecksEnabled();
        ZBSVerifier.CheckResult r = ZBSVerifier.check(jarPath, hash, workshopItemId, workshopItemId != null,
            allowAll || LoaderContext.current().allowUnsignedMods, ctx.workshopDetailsById(), ctx.knownAuthorsBySteamId());
        if (allowAll && !zbsInvalidSignature(r)) {
            return ZBSVerifier.CheckResult.DISABLED;
        }
        return r;
    }

    /**
     * Loads only what signature checks need: skips the Steam ban/creator fetch when policy is {@code allow-all}
     * (ZBS checks are disabled then, so the result would be unused). For callers that ignore ban status
     * (preload, session mode). {@link #loadZBSContext} still fetches, since mod-list loading skips banned mods.
     */
    static ZBSContext loadZBSContextForSignatures(Iterable<WorkshopItemID> workshopIds) {
        if (!zbsSignatureChecksEnabled()) {
            // allow-all only looks for invalid signatures; the bundled registry keeps registry authors from being
            // checked against their Steam profile (which may carry no key) and so wrongly reading as invalid.
            return new ZBSContext(Map.of(), KnownAuthors.loadAuthors());
        }
        return loadZBSContext(workshopIds);
    }

    /**
     * True for a genuinely invalid {@code .zbs} signature: the jar is signed but the signature does not verify
     * (changed jar, wrong key, signer is not the Workshop uploader, malformed file, profile without a key). False
     * for valid, unsigned and only-temporarily-unverifiable signatures and for {@code allow_unsigned_mods=false}
     * blocks of unsigned jars.
     */
    static boolean zbsInvalidSignature(ZBSVerifier.CheckResult r) {
        return r != null && r != ZBSVerifier.CheckResult.DISABLED
            && r.flags().has(MF_SIGNED) && !r.flags().has(MF_VALID) && !r.unverifiedTransient();
    }

    /** What a jar's signature state allows, before any stored or session decision is looked at. */
    enum SignatureGate {
        /** No signature problem that changes the normal approval rules. */
        NORMAL,
        /** Never loads (invalid signature with block_invalid_signatures=true, or a missing .zbs not allowed). */
        BLOCKED,
        /**
         * Invalid signature, block_invalid_signatures=false: loads only after an explicit "load anyway as unsigned"
         * choice for its exact SHA-256. No trusted-author shortcut, no plain saved approval, no allow-all.
         */
        INVALID_NEEDS_EXPLICIT
    }

    static SignatureGate signatureGate(ZBSVerifier.CheckResult r, boolean blockInvalidSignatures) {
        if (zbsInvalidSignature(r)) {
            return blockInvalidSignatures ? SignatureGate.BLOCKED : SignatureGate.INVALID_NEEDS_EXPLICIT;
        }
        return zbsBlocked(r) ? SignatureGate.BLOCKED : SignatureGate.NORMAL;
    }

    static SignatureGate signatureGate(ZBSVerifier.CheckResult r) {
        return signatureGate(r, LoaderContext.current().blockInvalidSignatures);
    }

    /**
     * True when the signature state is a failure: a real invalid signature, or a missing one with
     * {@code allow_unsigned_mods=false}. Whether an invalid signature blocks outright or can be overridden with
     * "load anyway as unsigned" is decided by {@link #signatureGate}; loading paths use that. A signature that
     * could not be checked because of a
     * temporary network problem (offline, timeout, Steam HTTP 429) does not: the jar is not marked valid, so it
     * gets no trusted-author shortcut, and the normal approval rules decide (a saved approval for the exact SHA-256
     * still applies, unknown jars are still asked about).
     */
    static boolean zbsBlocked(ZBSVerifier.CheckResult r) {
        if (r == ZBSVerifier.CheckResult.DISABLED || r.flags().has(MF_VALID)) {
            return false;
        }
        return !r.unverifiedTransient();
    }

    /**
     * Strict variant for paths that load a jar without consulting stored approvals afterwards (preload): a
     * signature that could not be verified blocks there too.
     */
    static boolean zbsBlockedStrict(ZBSVerifier.CheckResult r) {
        return r != ZBSVerifier.CheckResult.DISABLED && !r.flags().has(MF_VALID);
    }

    // ---- approval frontend ---------------------------------------------------------------------------------

    /** Called from {@link Agent#premain} with {@code frontend=...} (default {@code auto}). */
    static void configureApprovalFrontend(String value) {
        LoaderContext lc = LoaderContext.current();
        String v = value == null ? "" : value.trim();
        synchronized (lc.approvalFrontendLock) {
            lc.approvalFrontendConfig = v.isEmpty() ? ModApprovalFrontends.ARG_AUTO : v;
            lc.approvalFrontend = null;
        }
        Logger.info("Java mod approval frontend: " + lc.approvalFrontendConfig);
    }

    static ModApprovalFrontend approvalFrontend() {
        LoaderContext lc = LoaderContext.current();
        ModApprovalFrontend f = lc.approvalFrontend;
        if (f != null) {
            return f;
        }
        synchronized (lc.approvalFrontendLock) {
            if (lc.approvalFrontend == null) {
                lc.approvalFrontend = ModApprovalFrontends.resolve(lc.approvalFrontendConfig);
            }
            return lc.approvalFrontend;
        }
    }

    /** Sets {@link LoaderContext#forceApprovalDialog} while Shift is held (needs the game window). */
    static void checkShiftKey() {
        try {
            long window = Display.getWindow();
            if (window == 0) {
                return;
            }
            if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
                    || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS) {
                LoaderContext.current().forceApprovalDialog = true;
            }
        } catch (Throwable t) {
        }
    }

    // ---- decisions -----------------------------------------------------------------------------------------

    static Boolean lookupJarDecision(JarDecisionTable disk, String sha256) {
        if (sha256 == null) return null;
        return disk.get(sha256);
    }

    /**
     * The decision that applies to a jar given its signature gate. For an invalid signature that may be overridden,
     * only a denial or an explicit "load anyway as unsigned" allow counts: a plain allow of the same hash (made
     * before the signature was known to be invalid, or by the launcher, which cannot check signatures) reads as
     * no decision, so the user is asked again.
     */
    static Boolean effectiveDecision(JarDecisionTable table, String sha256, SignatureGate gate) {
        Boolean d = lookupJarDecision(table, sha256);
        if (gate == SignatureGate.INVALID_NEEDS_EXPLICIT && Boolean.TRUE.equals(d) && !table.isLoadAsUnsigned(sha256)) {
            return null;
        }
        return d;
    }

    static void applySessionDecisions(JarDecisionTable approvals) {
        JarDecisionTable session = LoaderContext.current().sessionJarDecisions;
        for (String hash : session.hashes()) {
            if (session.isLoadAsUnsigned(hash)) {
                approvals.putLoadAsUnsigned(hash);
            } else {
                approvals.put(hash, session.get(hash));
            }
        }
    }

    static JarDecisionTable buildJarDecisionTable(List<ModApprovalsStore.ModEntry> mods) {
        JarDecisionTable table = new JarDecisionTable();
        for (ModApprovalsStore.ModEntry entry : mods) {
            if (entry.jarHash != null) {
                if (entry.isLoadAsUnsigned()) {
                    table.putLoadAsUnsigned(entry.jarHash);
                } else {
                    table.put(entry.jarHash, entry.decision);
                }
            }
        }
        return table;
    }

    static boolean isDecisionStored(String jarHash, Boolean decision) {
        if (jarHash == null || decision == null) return false;
        for (ModApprovalsStore.ModEntry entry : LoaderContext.current().storedEntries) {
            if (jarHash.equalsIgnoreCase(entry.jarHash) && decision.equals(entry.decision)) {
                return true;
            }
        }
        return false;
    }

    static List<ModApprovalsStore.ModEntry> copyStoredEntries(List<ModApprovalsStore.ModEntry> entries) {
        List<ModApprovalsStore.ModEntry> copy = new ArrayList<>();
        if (entries == null) return copy;
        for (ModApprovalsStore.ModEntry entry : entries) {
            if (entry == null) continue;
            ModApprovalsStore.ModEntry c = new ModApprovalsStore.ModEntry(
                entry.id,
                entry.workshopId,
                entry.jarHash,
                entry.decision,
                entry.time,
                entry.authorId
            );
            c.loadAsUnsigned = entry.loadAsUnsigned;
            copy.add(c);
        }
        return copy;
    }

    /** Adds or updates a decision in the stored entries (for persistence), matched by jar hash. */
    static void storeDecision(String jarHash, boolean allow, String modId, WorkshopItemID workshopId, SteamID64 authorId) {
        storeDecision(jarHash, allow, modId, workshopId, authorId, false);
    }

    /**
     * As above; {@code loadAsUnsigned} marks an allow as the explicit "load anyway as unsigned" choice for a jar
     * with an invalid signature (stored as {@code "load_as_unsigned": true}). A normal decision clears the mark.
     */
    static void storeDecision(String jarHash, boolean allow, String modId, WorkshopItemID workshopId, SteamID64 authorId,
                              boolean loadAsUnsigned) {
        if (jarHash == null) return;
        LoaderContext lc = LoaderContext.current();
        Boolean mark = allow && loadAsUnsigned ? Boolean.TRUE : null;
        String time = io.github.karl3uwu.zombud.core.Approvals.now();
        // the last entry for the hash is the one that decides (core Approvals); hashes compare case-insensitively
        ModApprovalsStore.ModEntry last = null;
        for (ModApprovalsStore.ModEntry e : lc.storedEntries) {
            if (jarHash.equalsIgnoreCase(e.jarHash)) last = e;
        }
        if (last != null) {
            last.decision = allow;
            last.loadAsUnsigned = mark;
            last.time = time;
            if (!Utils.isBlank(modId)) last.id = modId;
            if (workshopId != null) last.workshopId = workshopId;
            if (authorId != null) last.authorId = authorId;
            lc.modApprovalsDirty = true;
            return;
        }
        ModApprovalsStore.ModEntry added = new ModApprovalsStore.ModEntry(
            modId != null ? modId : "",
            workshopId,
            jarHash,
            allow,
            time,
            authorId
        );
        added.loadAsUnsigned = mark;
        lc.storedEntries.add(added);
        lc.modApprovalsDirty = true;
    }

    static boolean isJarAllowedByPolicy(String modId, JavaModInfo jModInfo, JarDecisionTable disk, String hash) {
        return isJarAllowedByPolicy(modId, jModInfo, disk, hash, SignatureGate.NORMAL);
    }

    /**
     * Final allow/deny for a jar. A {@link SignatureGate#BLOCKED} jar never loads. An
     * {@link SignatureGate#INVALID_NEEDS_EXPLICIT} jar loads only with an explicit "load anyway as unsigned" allow
     * for its hash, under every policy (allow-all does not auto-allow it, deny-new keeps it blocked).
     */
    static boolean isJarAllowedByPolicy(String modId, JavaModInfo jModInfo, JarDecisionTable disk, String hash,
                                        SignatureGate gate) {
        Path jarPath = jModInfo != null ? jModInfo.jarPath() : null;
        if (hash == null) return false;
        if (gate == SignatureGate.BLOCKED) {
            Logger.warn("Blocking Java mod because of its signature: " + modId + " (" + jarPath + ")");
            return false;
        }
        if (gate == SignatureGate.INVALID_NEEDS_EXPLICIT) {
            if (disk.isLoadAsUnsigned(hash)) {
                Logger.warn("Loading Java mod with an INVALID signature as unsigned, because you chose \"Load anyway"
                    + " as unsigned\" for this exact jar: " + modId + " (" + jarPath + ", sha256 " + hash + ")");
                return true;
            }
            Logger.warn("Blocking Java mod with an invalid signature (not approved to load anyway as unsigned): "
                + modId + " (" + jarPath + ")");
            return false;
        }

        String policy = getPolicy();
        Boolean decision = lookupJarDecision(disk, hash);
        if (Boolean.TRUE.equals(decision)) return true;
        if (Boolean.FALSE.equals(decision)) {
            Logger.warn("Blocking Java mod by stored denial: " + modId + " (" + jarPath + ")");
            return false;
        }

        if (POLICY_ALLOW_ALL.equals(policy)) {
            disk.put(hash, Boolean.TRUE);
            storeDecision(hash, true, modId, jModInfo != null ? jModInfo.getWorkshopItemID() : null, null);
            return true;
        }
        if (POLICY_DENY_NEW.equals(policy)) {
            Logger.warn("Blocking Java mod by policy=deny-new: " + modId + " (" + jarPath + ")");
            return false;
        }

        // policy=prompt: decisions come from approvePendingMods() in loadMods(); should not reach here.
        Logger.warn("No approval decision for " + modId + " (hash " + hash + ") — denying.");
        return false;
    }

    static void applyBatchApprovalLines(List<JarBatchApprovalProtocol.Entry> entries, JarDecisionTable disk) {
        applyBatchApprovalLines(entries, disk, Set.of());
    }

    /**
     * Applies the decisions a frontend returned. {@code invalidSignatureHashes} are the hashes the loader itself
     * found to have an invalid signature (so a frontend response cannot hide that): for them, an allow is stored as
     * an explicit "load anyway as unsigned" choice, and trusting the author and preload registration are ignored.
     */
    static void applyBatchApprovalLines(List<JarBatchApprovalProtocol.Entry> entries, JarDecisionTable disk,
                                        Set<String> invalidSignatureHashes) {
        if (entries == null) return;
        JarDecisionTable session = LoaderContext.current().sessionJarDecisions;
        for (JarBatchApprovalProtocol.Entry entry : entries) {
            if (entry == null || entry.decision == null || Utils.isBlank(entry.sha256)) continue;
            boolean allow = entry.decision;
            boolean invalidSig = entry.zbs.invalid()
                || (invalidSignatureHashes != null && invalidSignatureHashes.contains(entry.sha256));
            if (invalidSig) {
                if (allow) {
                    disk.putLoadAsUnsigned(entry.sha256);
                    session.putLoadAsUnsigned(entry.sha256);
                    Logger.warn("User chose \"Load anyway as unsigned\" for " + entry.modId + " (invalid signature, sha256 "
                        + entry.sha256 + ")");
                } else {
                    disk.put(entry.sha256, false);
                    session.put(entry.sha256, false);
                }
                if (entry.flags.has(MF_PERSIST)) {
                    storeDecision(entry.sha256, allow, entry.modId, entry.workshopItemId, null, allow);
                }
                continue; // never trust the author or register a preload for an invalid signature
            }
            disk.put(entry.sha256, allow);
            session.put(entry.sha256, allow);
            if (entry.flags.has(MF_PERSIST)) {
                storeDecision(entry.sha256, allow, entry.modId, entry.workshopItemId,
                    entry.zbs.valid() ? entry.zbs.authorSteamId() : null);
            }
            if (entry.flags.has(MF_PERSIST) && entry.zbs.valid() && entry.zbs.authorSteamId() != null) {
                if (entry.flags.has(MF_TRUST_AUTHOR)) {
                    storeTrustedAuthor(entry.zbs.authorSteamId());
                } else if (isAuthorTrusted(entry.zbs.authorSteamId())) {
                    // 'trust author' checkbox unchecked
                    removeTrustedAuthor(entry.zbs.authorSteamId());
                }
            }
            if (entry.flags.has(MF_PRELOAD) && !Utils.isBlank(entry.modId) && !Utils.isBlank(entry.infAbsolutePath) && !Utils.isBlank(entry.jarAbsolutePath)) {
                if (allow) {
                    PreloadMods.add(entry.modId, entry.infAbsolutePath, entry.jarAbsolutePath);
                } else {
                    PreloadMods.remove(entry.modId);
                }
            }
        }
    }

    // ---- trusted authors -----------------------------------------------------------------------------------

    static boolean isAuthorTrusted(SteamID64 sid) {
        return sid != null && LoaderContext.current().config.trustsAuthor(sid);
    }

    static void storeTrustedAuthor(SteamID64 sid) {
        if (sid == null) return;
        LoaderContext lc = LoaderContext.current();
        lc.replaceConfig(lc.config.withTrustedAuthor(sid));
    }

    static void removeTrustedAuthor(SteamID64 sid) {
        if (sid == null) return;
        LoaderContext lc = LoaderContext.current();
        lc.replaceConfig(lc.config.withoutTrustedAuthor(sid));
    }

    static void untrustAuthorForBannedMod(
        String modId,
        Path jarPath,
        String hash,
        WorkshopItemID workshopItemId,
        boolean steamBanned,
        Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetailsById
    ) {
        if (!steamBanned || jarPath == null || hash == null) {
            return;
        }
        SteamID64 uploaderID = SteamWorkshop.getUploaderID(workshopItemId, workshopDetailsById);
        if (uploaderID != null && isAuthorTrusted(uploaderID)) {
            removeTrustedAuthor(uploaderID);
            Logger.warn("Removed trusted-author flag for " + uploaderID + " because banned mod was detected: " + modId);
        }
    }

    static String authorDisplayName(SteamID64 sid, Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthors) {
        if (sid == null) {
            return "";
        }
        KnownAuthors.AuthorEntry known = knownAuthors != null ? knownAuthors.get(sid) : null;
        return known != null && !Utils.isBlank(known.name) ? known.name : sid.toString();
    }
}
