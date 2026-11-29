package io.github.karl3uwu.zombud.frontend;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import io.github.karl3uwu.zombud.JarBatchApprovalProtocol;
import io.github.karl3uwu.zombud.Logger;
import io.github.karl3uwu.zombud.api.Reflect;
import io.github.karl3uwu.zombud.Utils;
import zombie.core.Core;
import zombie.core.GameVersion;

/**
 * LWJGL {@code TinyFileDialogs} (works when the game JVM is {@code java.awt.headless=true}).
 * No multi-mod window: {@link #approvePendingMods} prompts one entry at a time.
 */
public final class TinyfdModApprovalFrontend implements ModApprovalFrontend {

    private static final String DIALOG_TITLE = "KRL ZomBud: Java mod approval";
    private static final String DATE_FORMAT = "yyyy-MM-dd";

    @Override
    public List<JarBatchApprovalProtocol.Entry> approvePendingMods(List<JarBatchApprovalProtocol.Entry> pending) {
        if (pending.isEmpty()) {
            return pending;
        }
        for (JarBatchApprovalProtocol.Entry e : pending) {
            Boolean allow = promptForEntry(e);
            if (allow != null) {
                e.decision = allow;
            }
        }
        return pending;
    }

    private static Boolean promptForEntry(JarBatchApprovalProtocol.Entry e) {
        if (e.hardBlocked()) {
            String note = e.steamBan != null
                ? "Banned on the Steam Workshop" + (!Utils.isBlank(e.steamBan.reason()) ? ": " + e.steamBan.reason() : ".")
                : (!Utils.isBlank(e.zbs.notice()) ? e.zbs.notice() : "Blocked by its signature state.");
            tinyfdMessage(
                "This Java mod cannot be loaded.\n\n"
                    + "Mod: " + e.modId + "\n\n"
                    + note
                    + "\n\nIt will be denied."
            );
            return false;
        }
        if (e.invalidSignatureOverridable()) {
            if (!Reflect.on("org.lwjgl.util.tinyfd.TinyFileDialogs").isPresent()) {
                return false; // never take the no-dialog "default yes" fallback for an invalid signature
            }
            // Two "No"-default questions: the second one makes a mis-click on the first harmless.
            Boolean first = tinyfdYesNo(
                InvalidSignatureText.WARNING + "\n\n"
                    + "Mod: " + e.modId + "\n\n"
                    + "JAR: " + e.jarAbsolutePath + "\n\n"
                    + "SHA-256: " + e.sha256 + "\n\n"
                    + (!Utils.isBlank(e.zbs.notice()) ? "Details: " + e.zbs.notice() + "\n\n" : "")
                    + InvalidSignatureText.LOAD_ANYWAY + "? (No denies it, recommended)",
                "error");
            if (!Boolean.TRUE.equals(first)) {
                return false;
            }
            Boolean second = tinyfdYesNo(InvalidSignatureText.confirmLoad(1)
                + "\n\nReally " + InvalidSignatureText.LOAD_ANYWAY.toLowerCase(Locale.ROOT) + "?", "error");
            return Boolean.TRUE.equals(second);
        }

        String modified = formatDate(e.date);
        String zbsLine = "";
        if (e.zbs.valid() || e.zbs.invalid() || e.zbs.unsigned()) {
            String sid = e.zbs.authorSteamId() != null ? e.zbs.authorSteamId().toString() : "";
            zbsLine = "ZBS: " + zbsStatus(e)
                + (!sid.isEmpty() ? " (Steam: " + sid + ")" : "")
                + "\n\n";
        }
        Boolean allow = tinyfdYesNo(
            "Allow Java mod to load?\n\n"
                + zbsLine
                + "Mod: " + e.modId + "\n\n"
                + "JAR: " + e.jarAbsolutePath + "\n\n"
                + "Modified: " + modified + "\n\n"
                + "SHA-256: " + e.sha256 + "\n\n"
                + "Only allow if you trust this mod source."
        );
        if (allow == null) {
            return false;
        }
        return allow;
    }

    private static String zbsStatus(JarBatchApprovalProtocol.Entry e) {
        if (e.zbs.valid()) {
            return "valid";
        }
        if (e.zbs.invalid()) {
            return "invalid";
        }
        if (e.zbs.unverified()) {
            return "not verified (" + e.zbs.notice().lines().findFirst().orElse("") + ")";
        }
        return "unsigned";
    }

    private static String formatDate(Date date) {
        if (date == null) {
            return "<unknown>";
        }
        return new SimpleDateFormat(DATE_FORMAT, Locale.ROOT).format(date);
    }

    /** An information box with a single OK button. */
    private static void tinyfdMessage(String msg) {
        tinyfdBox(msg, "ok", "error", true);
    }

    /**
     * Returns TRUE (Yes), FALSE (No), or null if the dialog could not be shown.
     */
    private static Boolean tinyfdYesNo(String msg) {
        return tinyfdBox(msg, "yesno", "warning", false);
    }

    /** Yes/No with a custom icon ("error" for the invalid-signature warning); No is the default button. */
    private static Boolean tinyfdYesNo(String msg, String icon) {
        return tinyfdBox(msg, "yesno", icon, false);
    }

    private static Boolean tinyfdBox(String msg, String dialogType, String icon, boolean defaultYes) {
        Reflect r = Reflect.on("org.lwjgl.util.tinyfd.TinyFileDialogs");
        if (!r.isPresent()) {
            if (Core.getInstance().getGameVersion().isGreaterThan(GameVersion.parse("42.14"))) {
                Logger.error("tinyfdYesNo(): game version > 42.14 but TinyFileDialogs missing; returning null");
                return null;
            }
            Logger.info("tinyfdYesNo(): pre-42.15 and TinyFileDialogs missing; defaulting YES");
            return Boolean.TRUE;
        }
        try {
            return (boolean) Reflect
                .fastcall(() -> Reflect.on("org.lwjgl.util.tinyfd.TinyFileDialogs").getMethodHandle(
                            boolean.class,
                            new Class<?>[] {
                                CharSequence.class,
                                CharSequence.class,
                                CharSequence.class,
                                CharSequence.class,
                                boolean.class
                            },
                            "tinyfd_messageBox"))
                .invokeExact("tinyfd_messageBox", DIALOG_TITLE, msg, dialogType, icon, defaultYes);
        } catch (Throwable t) {
            Logger.error("Could not show dialog: " + t);
            return null;
        }
    }
}
