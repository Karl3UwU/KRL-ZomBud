package io.github.karl3uwu.zombud.frontend;

import static io.github.karl3uwu.zombud.ModFlags.MF_PERSIST;
import static io.github.karl3uwu.zombud.ModFlags.MF_TRUST_AUTHOR;

import io.github.karl3uwu.zombud.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Text-mode approvals on {@link System#in} / {@link System#out}.
 * Intended for headless dedicated servers where Swing/TinyFD are unavailable or undesirable.
 */
public final class ConsoleModApprovalFrontend implements ModApprovalFrontend {
    private static final String DATE_FORMAT = "yyyy-MM-dd";

    private final BufferedReader in;
    private final PrintStream out;

    public ConsoleModApprovalFrontend() {
        this(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)), System.out);
    }

    /** For tests: read answers from {@code in}, print to {@code out}. */
    ConsoleModApprovalFrontend(BufferedReader in, PrintStream out) {
        this.in = in;
        this.out = out;
    }

    @Override
    public List<JarBatchApprovalProtocol.Entry> approvePendingMods(List<JarBatchApprovalProtocol.Entry> pending) {
        if (pending.isEmpty()) {
            return pending;
        }
        Logger.info("Java mod approval (console): " + pending.size() + " mod(s). Answer y/n.");
        for (JarBatchApprovalProtocol.Entry e : pending) {
            out.println();
            out.println("---");
            out.println("Mod id:    " + e.modId);
            out.println("Workshop:  " + (e.workshopItemId != null ? e.workshopItemId.value() : "(none)"));
            out.println("JAR:       " + e.jarAbsolutePath);
            out.println("SHA-256:   " + e.sha256);
            out.println("Updated:   " + formatDate(e.date));
            out.println("ZBS valid: " + e.zbs.valid());
            if (!Utils.isBlank(e.zbs.notice())) {
                out.println("ZBS note:  " + e.zbs.notice());
            }
            boolean allow;
            if (e.hardBlocked()) {
                out.println(e.steamBan != null
                    ? "Banned on the Steam Workshop: load will be denied."
                    : "Blocked by its signature state: load will be denied.");
                allow = false;
            } else if (e.invalidSignatureOverridable()) {
                out.println();
                out.println("!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!");
                out.println(InvalidSignatureText.WARNING);
                out.println("!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!");
                out.println(InvalidSignatureText.HARD_BLOCK_HINT);
                allow = readConfirmWord(InvalidSignatureText.LOAD_ANYWAY + "? Type "
                    + InvalidSignatureText.CONSOLE_CONFIRM_WORD + " to load it, anything else denies it");
                out.println(allow ? "Loading anyway as unsigned." : "Denied.");
            } else {
                allow = readYesNo("Allow this Java mod to load?");
            }
            e.decision = allow;
            if (e.invalidSignatureOverridable()) {
                e.flags = e.flags.without(MF_TRUST_AUTHOR);
            }
            if (readYesNo("Save this decision to disk?")) {
                e.flags = e.flags.with(MF_PERSIST);
            } else {
                e.flags = e.flags.without(MF_PERSIST);
            }
        }
        return pending;
    }

    /** True only when the user types the exact confirmation word; an empty line or anything else is a denial. */
    private boolean readConfirmWord(String prompt) {
        out.print(prompt + ": ");
        out.flush();
        String line;
        try {
            line = in.readLine();
        } catch (Exception ex) {
            Logger.error("Console approval read failed: " + ex);
            return false;
        }
        return line != null && line.trim().equals(InvalidSignatureText.CONSOLE_CONFIRM_WORD);
    }

    private boolean readYesNo(String prompt) {
        while (true) {
            out.print(prompt + " [y/n]: ");
            out.flush();
            String line;
            try {
                line = in.readLine();
            } catch (Exception e) {
                Logger.error("Console approval read failed: " + e);
                return false;
            }
            if (line == null) {
                return false;
            }
            String s = line.trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty()) {
                continue;
            }
            if (s.startsWith("y")) {
                return true;
            }
            if (s.startsWith("n")) {
                return false;
            }
            out.println("Please answer y or n.");
        }
    }

    private static String formatDate(Date date) {
        if (date == null) {
            return "(unknown)";
        }
        return new SimpleDateFormat(DATE_FORMAT, Locale.ROOT).format(date);
    }
}
