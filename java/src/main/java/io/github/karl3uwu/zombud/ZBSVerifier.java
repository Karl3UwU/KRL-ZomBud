package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import static io.github.karl3uwu.zombud.ModFlags.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import io.github.karl3uwu.zombud.core.ZbsVerifier;

/**
 * Verifies {@code .jar.zbs} sidecars signed with Ed25519 (see ZModUnbork Gradle {@code signJarZBS}). The verification
 * itself (parsing, Ed25519, registry, verified-key cache, Steam profile lookup) is krl-core's {@link ZbsVerifier},
 * shared with the launcher; this class adds the loader policy (unsigned mods, Workshop uploader binding, UI notices,
 * block reasons) and keeps the agent's result types.
 */
public final class ZBSVerifier {

    private ZBSVerifier() {}

    /** UI/log notice for a signed jar whose signature could not be checked because of a network problem. */
    static final String UNVERIFIED_NOTICE = "Signature could not be verified (offline / Steam rate limit).";

    /** Loader-facing ZBS check result, including policy/UI information. */
    record CheckResult(
        ModFlags flags,
        SteamID64 sid,              // signer ID or null
        SteamID64 uploaderID,       // Workshop uploader ID or null
        String notice,              // UI notice text
        String blockReason,         // reason for blocking (if blocked)
        Verification verification   // the raw verification result, or null
    ) {
        static final CheckResult DISABLED = new CheckResult(ModFlags.EMPTY, null, null, "", null, null);

        static CheckResult unsignedAllowed(SteamID64 uploaderID) {
            return new CheckResult(new ModFlags(MF_VALID), null, uploaderID, "", null, null);
        }

        /**
         * True when the jar is signed but the signature could not be checked because of a temporary network
         * problem (offline, timeout, Steam HTTP 429). Such a jar is not hard-blocked: it goes through the normal
         * approval flow instead (see {@link ModApprovals#zbsBlocked}).
         */
        boolean unverifiedTransient() {
            return verification instanceof VerificationError ve && ve.transientFailure;
        }

        static CheckResult missingNotAllowed(SteamID64 uploaderID) {
            return new CheckResult(ModFlags.EMPTY, null, uploaderID, "Missing .zbs file (allow_unsigned_mods=false)",
                "missing .zbs file; allow_unsigned_mods=false", null);
        }
    }

    /**
     * Perform a loader-facing ZBS check for a JAR file. This wraps the raw
     * signature verification with unsigned-mod policy, Workshop uploader binding,
     * UI notice text, and load-blocking decisions.
     */
    public static CheckResult check(
            Path jarPath,
            String jarHash,
            WorkshopItemID workshopItemId,
            boolean steamModeEnabled,
            boolean allowUnsignedMods,
            Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetailsById
    ) {
        return check(jarPath, jarHash, workshopItemId, steamModeEnabled, allowUnsignedMods, workshopDetailsById, null);
    }

    public static CheckResult check(
            Path jarPath,
            String jarHash,
            WorkshopItemID workshopItemId,
            boolean steamModeEnabled,
            boolean allowUnsignedMods,
            Map<WorkshopItemID, SteamWorkshop.ItemDetails> workshopDetailsById,
            Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthors
    ) {
        SteamID64 uploaderID = steamModeEnabled ? SteamWorkshop.getUploaderID(workshopItemId, workshopDetailsById) : null;
        Path zbsPath = jarPath.resolveSibling(jarPath.getFileName().toString() + ".zbs");

        if (!Files.isRegularFile(zbsPath)) {
            return allowUnsignedMods
                ? CheckResult.unsignedAllowed(uploaderID)
                : CheckResult.missingNotAllowed(uploaderID);
        }

        Verification zbs = verify(jarPath, zbsPath, jarHash, uploaderID, knownAuthors);

        boolean valid = zbs instanceof ValidSignature;
        String notice = noticeForUi(zbs);

        Logger.info("ZBS verification " + (valid ? "valid" : "invalid") + " for " + jarPath + ": " +
            "uploaderID=" + (uploaderID != null ? uploaderID : "N/A") +
            ", shortMessage=" + (zbs.shortMessage != null ? zbs.shortMessage.trim() : "null") +
            ", detailedMessage=" + (zbs.detailedMessage != null ? zbs.detailedMessage.trim() : "null"));

        if (valid) {
            return new CheckResult(new ModFlags(MF_VALID | MF_SIGNED), zbs.sid, uploaderID, notice, null, zbs);
        } else if (zbs instanceof VerificationError ve && ve.transientFailure) {
            Logger.warn("ZBS: signature could not be verified (offline / Steam rate limit) for " + jarPath
                + "; not blocking it, the normal approval rules apply (" + ve.detailedMessage.trim() + ")");
            return new CheckResult(new ModFlags(MF_SIGNED), zbs.sid, uploaderID,
                UNVERIFIED_NOTICE + "\n" + ve.detailedMessage.trim(), null, zbs);
        } else {
            return new CheckResult(new ModFlags(MF_SIGNED), zbs.sid, uploaderID, notice, "invalid ZBS: " + zbs.detailedMessage, zbs);
        }
    }


    /**
     * Format a raw ZBS verification result for UI display.
     */
    public static String noticeForUi(Verification zbs) {
        if (zbs == null) return "";
        String shortMsg = zbs.shortMessage != null ? zbs.shortMessage.trim() : "";
        String detail = zbs.detailedMessage != null ? zbs.detailedMessage.trim() : "";
        if (shortMsg.isEmpty()) return detail;
        if (detail.isEmpty() || shortMsg.equals(detail)) return shortMsg;
        return shortMsg + "\n" + detail;
    }

    /**
     * @param jarSha256Hex lowercase hex SHA-256 of the JAR (same as Loader uses)
     */
    public static Verification verify(Path jarPath, Path zbsPath, String jarSha256Hex) {
        return verify(jarPath, zbsPath, jarSha256Hex, null);
    }

    public static Verification verify(
        Path jarPath,
        Path zbsPath,
        String jarSha256Hex,
        SteamID64 uploaderID
    ) {
        return verify(jarPath, zbsPath, jarSha256Hex, uploaderID, Collections.emptyMap());
    }

    /**
     * @param uploaderID Workshop item {@code creator} (SteamID64) when the mod is installed from the Workshop content path;
     *        {@code null} to skip uploader binding (e.g. no workshop id in path).
     */
    public static Verification verify(
        Path jarPath,
        Path zbsPath,
        String jarSha256Hex,
        SteamID64 uploaderID,
        Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthors
    ) {
        // The logic lives in krl-core (shared with the launcher); this adapts the agent's types.
        ZbsVerifier.Result r = ZbsVerifier.verify(
            zbsPath,
            jarSha256Hex,
            uploaderID != null ? uploaderID.value() : null,
            sid -> registryKeys(sid, knownAuthors),
            VerifiedAuthorKeys.cache(),
            sid -> SteamWorkshop.fetchProfileKeys(new SteamID64(sid)));
        return fromCore(r);
    }

    private static List<String> registryKeys(long sid, Map<SteamID64, KnownAuthors.AuthorEntry> knownAuthors) {
        if (knownAuthors == null) return Collections.emptyList();
        KnownAuthors.AuthorEntry author = knownAuthors.get(new SteamID64(sid));
        return author == null || author.keys == null ? Collections.emptyList() : author.keys;
    }

    /** krl-core's result as the agent's {@link Verification} (same classes, messages and keys). */
    static Verification fromCore(ZbsVerifier.Result r) {
        SteamID64 sid = r.sid() != null ? new SteamID64(r.sid()) : null;
        return switch (r.kind()) {
            case VALID -> new ValidSignature(sid, r.keys());
            case MISSING -> new MissingSignature(sid, r.detailedMessage());
            case INVALID -> new InvalidSignature(sid, r.detailedMessage(), r.keys());
            case ERROR -> new VerificationError(sid, r.detailedMessage(), r.keys(), r.transientFailure());
        };
    }

    public abstract static class Verification {
        /** Typed SteamID64 from .zbs when available; null on missing/unreadable signature files. */
        public final SteamID64 sid;
        /** Short human-readable message for compact UI cells. */
        public final String shortMessage;
        /** Extended human-readable message for tooltips/logging. */
        public final String detailedMessage;
        /** JavaModZBS keys used for verification (lowercase hex). */
        public final List<String> profileKeys;

        protected Verification(SteamID64 sid, String shortMessage, String detailedMessage) {
            this(sid, shortMessage, detailedMessage, Collections.emptyList());
        }

        protected Verification(SteamID64 sid, String shortMessage, String detailedMessage, List<String> profileKeys) {
            this.sid = sid;
            this.shortMessage = shortMessage != null ? shortMessage : "";
            this.detailedMessage = detailedMessage != null ? detailedMessage : "";
            this.profileKeys = profileKeys == null ? Collections.emptyList() : List.copyOf(profileKeys);
        }
    }

    /** Signature is valid for this JAR hash and Steam author key. */
    public static final class ValidSignature extends Verification {
        public ValidSignature(SteamID64 sid) {
            super(sid, "", "");
        }

        public ValidSignature(SteamID64 sid, List<String> profileKeys) {
            super(sid, "", "", profileKeys);
        }
    }

    /** Missing .zbs sidecar file (caller may allow this as unsigned). */
    public static final class MissingSignature extends Verification {
        public MissingSignature(SteamID64 sid, String message) {
            super(sid, "Missing signature file.", message);
        }
    }

    /** .zbs exists but signature does not validate or is malformed. */
    public static final class InvalidSignature extends Verification {
        public InvalidSignature(SteamID64 sid, String message) {
            super(sid, "Invalid signature.", message);
        }

        public InvalidSignature(SteamID64 sid, String message, List<String> profileKeys) {
            super(sid, "Invalid signature.", message, profileKeys);
        }
    }

    /** Verification failed due to external/operational problems (Steam API/profile/key fetch, etc.). */
    public static final class VerificationError extends Verification {
        /** True when the cause is temporary (network error, timeout, HTTP 429/5xx), not bad data. */
        public final boolean transientFailure;

        public VerificationError(SteamID64 sid, String message) {
            this(sid, message, Collections.emptyList(), false);
        }

        public VerificationError(SteamID64 sid, String message, List<String> profileKeys) {
            this(sid, message, profileKeys, false);
        }

        public VerificationError(SteamID64 sid, String message, List<String> profileKeys, boolean transientFailure) {
            super(sid, "Could not verify signature.", message, profileKeys);
            this.transientFailure = transientFailure;
        }
    }
}
