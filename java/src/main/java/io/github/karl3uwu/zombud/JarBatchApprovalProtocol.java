package io.github.karl3uwu.zombud;

import static io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;
import static io.github.karl3uwu.zombud.SteamWorkshop.WorkshopItemID;
import io.github.karl3uwu.zombud.ModFlags;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

/**
 * JSON file protocol between {@link Loader} (game process) and
 * {@link io.github.karl3uwu.zombud.frontend.SwingApprovalMain} (non-headless child JVM with Swing UI).
 */
public final class JarBatchApprovalProtocol {

    static final String HDR_REQ  = "ZB_BATCH_V8";
    static final String HDR_RESP = "ZB_BATCH_V8_OUT";
    private static final Gson JSON = KrlGson.PRETTY;

    public static final class Entry {
        public final String modId;
        public final WorkshopItemID workshopItemId;
        public final Path jarAbsolutePath;
        public final Path infAbsolutePath;
        public final String sha256;
        public final Date date;
        public Boolean decision;
        public ModFlags flags = ModFlags.EMPTY;
        public final String modDisplayName;
        public final ZBSignature zbs;
        public final SteamBan steamBan;

        public Entry(
            String modId,
            WorkshopItemID workshopItemId,
            Path jarAbsolutePath,
            Path infAbsolutePath,
            String sha256,
            Date date,
            Boolean decision,
            ModFlags flags,
            String modDisplayName,
            ZBSignature zbs,
            SteamBan steamBan
        ) {
            this.modId = modId;
            this.workshopItemId = workshopItemId;
            this.jarAbsolutePath = jarAbsolutePath;
            this.infAbsolutePath = infAbsolutePath;
            this.sha256 = sha256 != null ? sha256 : "";
            this.date = date;
            this.decision = decision;
            this.flags = flags != null ? flags : ModFlags.EMPTY;
            this.modDisplayName = modDisplayName != null ? modDisplayName : "";
            this.zbs = zbs != null ? zbs : ZBSignature.none();
            this.steamBan = steamBan;
        }

        public record SteamBan(String reason) {
            public SteamBan {
                reason = reason != null ? reason : "";
            }
        }

        /**
         * True when the jar must be shown as denied with no way to allow it: a Steam ban, or a signature state
         * that blocks outright ({@link ModFlags#MF_SIG_BLOCKED}).
         */
        public boolean hardBlocked() {
            return steamBan != null || flags.has(ModFlags.MF_SIG_BLOCKED);
        }

        /**
         * True for a jar whose .zbs signature is genuinely invalid but which the user may still choose to
         * "load anyway as unsigned" ({@code block_invalid_signatures=false}). Frontends must warn strongly, default
         * to deny and never offer "trust this author" for it.
         */
        public boolean invalidSignatureOverridable() {
            return zbs.invalid() && !hardBlocked();
        }

        /**
         * Signature state shown in the approval UI.
         *
         * @param valid            the signature verified
         * @param authorSteamId    the signer (or null)
         * @param notice           UI text (author name when valid, otherwise why it is not valid)
         * @param signatureInvalid the .zbs is genuinely invalid (tampered jar, wrong key, wrong uploader,
         *                         malformed); false for a signature that only could not be checked because of a
         *                         network problem, and for unsigned jars
         */
        public record ZBSignature(
            boolean valid,
            SteamID64 authorSteamId,
            String notice,
            boolean signatureInvalid
        ) {
            public ZBSignature {
                notice = notice != null ? notice : "";
                if (valid) signatureInvalid = false;
            }

            /** Not invalid: a valid, unsigned or not-yet-verifiable signature. */
            public ZBSignature(boolean valid, SteamID64 authorSteamId, String notice) {
                this(valid, authorSteamId, notice, false);
            }

            public static ZBSignature none() {
                return new ZBSignature(false, null, "", false);
            }

            /** The .zbs signature is genuinely invalid (see {@link #signatureInvalid}). */
            public boolean invalid() {
                return signatureInvalid;
            }

            /** Signed (or required to be) but not verified, and not proven invalid: e.g. Steam unreachable. */
            public boolean unverified() {
                return !valid && !signatureInvalid && !Utils.isBlank(notice);
            }

            public boolean unsigned() {
                return !valid && !signatureInvalid && authorSteamId == null && Utils.isBlank(notice);
            }
        }
    }

    public static void writeRequest(Path path, List<Entry> entries) throws IOException {
        List<Entry> safe = entries == null ? Collections.emptyList() : entries;
        Utils.writeFileAtomic(path, JSON.toJson(new RequestEnvelope(HDR_REQ, safe)), StandardCharsets.UTF_8);
    }

    public static List<Entry> readRequest(Path path) throws IOException {
        try (Reader r = Files.newBufferedReader(path)) {
            RequestEnvelope env = JSON.fromJson(r, RequestEnvelope.class);
            if (env == null || !HDR_REQ.equals(env.header)) {
                throw new IOException("Bad request header: " + (env != null ? env.header : null));
            }
            return env.entries != null ? env.entries : Collections.emptyList();
        }
    }

    public static void writeResponse(Path path, List<Entry> entries) throws IOException {
        List<Entry> safe = entries == null ? Collections.emptyList() : entries;
        Utils.writeFileAtomic(path, JSON.toJson(new ResponseEnvelope(HDR_RESP, safe)), StandardCharsets.UTF_8);
    }

    public static List<Entry> readResponse(Path path) throws IOException {
        try (Reader r = Files.newBufferedReader(path)) {
            ResponseEnvelope env = JSON.fromJson(r, ResponseEnvelope.class);
            if (env == null || !HDR_RESP.equals(env.header)) {
                return null;
            }
            return env.entries != null ? env.entries : Collections.emptyList();
        }
    }

    private static final class RequestEnvelope {
        @SerializedName("header")
        public final String header;
        @SerializedName("entries")
        public final List<Entry> entries;

        RequestEnvelope(String header, List<Entry> entries) {
            this.header = header;
            this.entries = entries != null ? entries : new ArrayList<>();
        }
    }

    private static final class ResponseEnvelope {
        @SerializedName("header")
        public final String header;
        @SerializedName("entries")
        public final List<Entry> entries;

        ResponseEnvelope(String header, List<Entry> entries) {
            this.header = header;
            this.entries = entries != null ? entries : new ArrayList<>();
        }
    }
}
