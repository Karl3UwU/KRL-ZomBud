package io.github.karl3uwu.zombud.launcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.karl3uwu.zombud.core.InvalidSignatureText;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * The launcher's "Allow Java mods?" prompt as a model (the dialog is in {@link LaunchFlow}): one row per jar that
 * needs a decision, plus the jars an invalid signature blocks outright ({@code block_invalid_signatures}).
 *
 * <p>Rules, the same as the agent's in-game frontends (doc/SecurityModel.md): a jar whose signature is invalid is
 * shown in red with {@link InvalidSignatureText#WARNING}; it is denied unless its own "Load anyway as unsigned" box
 * is ticked (default: not ticked) and the second confirmation is accepted; then it is saved with
 * {@code load_as_unsigned: true} for that exact SHA-256. "Allow" never allows it by itself, and there is no
 * trusted-author shortcut. A signature that couldn't be checked (offline) is an ordinary row with a note.
 */
final class ApprovalPrompt {
    enum Choice { ALLOW, DENY, CANCEL }

    /**
     * @param modName  display name of the jar's mod
     * @param invalid  the signature is invalid (needs the explicit choice)
     * @param blocked  invalid and hard-blocked: shown, can't be enabled
     * @param note     signature note ("Not verified (offline)", the invalid reason, the signer), may be empty
     */
    record Row(Resolver.Jar jar, String modName, boolean invalid, boolean blocked, String note) {
        String file() {
            return jar != null ? jar.path().getFileName().toString() : "";
        }

        String shaShort() {
            return jar != null && jar.sha256().length() >= 12 ? jar.sha256().substring(0, 12) : "";
        }
    }

    /** What to save. All empty: nothing changes. */
    record Outcome(List<Resolver.Jar> allow, List<Resolver.Jar> deny, List<Resolver.Jar> loadAsUnsigned) {
        boolean isEmpty() {
            return allow.isEmpty() && deny.isEmpty() && loadAsUnsigned.isEmpty();
        }
    }

    private final List<Row> rows;
    private final List<Row> blocked;

    private ApprovalPrompt(List<Row> rows, List<Row> blocked) {
        this.rows = List.copyOf(rows);
        this.blocked = List.copyOf(blocked);
    }

    /** A prompt from ready rows (UI preview). */
    static ApprovalPrompt of(List<Row> rows, List<Row> blocked) {
        return new ApprovalPrompt(rows, blocked);
    }

    /** The prompt for a resolution (after the signature checks). */
    static ApprovalPrompt of(Resolver.Resolution r) {
        List<Row> rows = new ArrayList<>();
        for (Resolver.Jar j : r.jarsNeedingApproval()) {
            Resolver.Entry owner = r.entries().stream().filter(e -> e.jars().contains(j)).findFirst().orElse(null);
            String name = owner != null && owner.mod() != null ? owner.mod().displayName() : j.pkg();
            String note = switch (j.sig().state()) {
                case INVALID, UNVERIFIED -> j.sig().detail();
                default -> "";
            };
            rows.add(new Row(j, name, j.signatureInvalid(), false, note));
        }
        List<Row> blocked = new ArrayList<>();
        for (Resolver.Entry e : r.entries()) {
            for (Resolver.Problem p : e.problems()) {
                if (p.kind() == Resolver.Kind.SIGNATURE_BLOCKED) {
                    blocked.add(new Row(null, e.mod() != null ? e.mod().displayName() : e.id(), true, true, p.message()));
                }
            }
        }
        return new ApprovalPrompt(rows, blocked);
    }

    List<Row> rows() {
        return rows;
    }

    /** Jars an invalid signature blocks outright (shown so the player knows, never selectable). */
    List<Row> blocked() {
        return blocked;
    }

    List<Row> invalidRows() {
        return rows.stream().filter(Row::invalid).toList();
    }

    /** Nothing to ask and nothing to tell. */
    boolean isEmpty() {
        return rows.isEmpty() && blocked.isEmpty();
    }

    /** True when the answer needs the second "really load it unsigned?" confirmation. */
    static boolean needsConfirmation(Choice choice, Set<Resolver.Jar> unsignedTicked) {
        return choice == Choice.ALLOW && unsignedTicked != null && !unsignedTicked.isEmpty();
    }

    /**
     * What to save for an answer. {@code ALLOW}: the ordinary rows are allowed; an invalid row only when it is ticked
     * and {@code confirmed}, as "load anyway as unsigned" (an unticked one stays undecided, so it is asked again).
     * {@code DENY}: every row is denied. {@code CANCEL}: null (don't launch).
     */
    Outcome decide(Choice choice, Set<Resolver.Jar> unsignedTicked, boolean confirmed) {
        if (choice == null || choice == Choice.CANCEL) return null;
        List<Resolver.Jar> allow = new ArrayList<>(), deny = new ArrayList<>(), unsigned = new ArrayList<>();
        for (Row row : rows) {
            if (choice == Choice.DENY) {
                deny.add(row.jar());
            } else if (!row.invalid()) {
                allow.add(row.jar());
            } else if (confirmed && unsignedTicked != null && unsignedTicked.contains(row.jar())) {
                unsigned.add(row.jar());
            }
        }
        return new Outcome(allow, deny, unsigned);
    }

    /** The prompt's text above the rows. */
    String intro() {
        StringBuilder sb = new StringBuilder("<html><div style='width:480px'>");
        if (!rows.isEmpty()) {
            sb.append("<b>These mods include Java code.</b><br><span style='color:").append(Theme.hex(Theme.MUTED))
                .append("'>Java mods run with full access to your computer, like any program you install. Allow them only"
                    + " if you trust their authors.</span>");
        }
        if (!invalidRows().isEmpty()) {
            sb.append("<br><br><b style='color:").append(Theme.hex(Theme.BLOOD)).append("'>")
                .append(HomeWindow.esc(InvalidSignatureText.WARNING)).append("</b><br>Rows marked ")
                .append(HomeWindow.esc(InvalidSignatureText.HEADING)).append(" are denied unless you tick <b>")
                .append(HomeWindow.esc(InvalidSignatureText.LOAD_ANYWAY)).append("</b>.<br><span style='color:")
                .append(Theme.hex(Theme.MUTED)).append("'>").append(HomeWindow.esc(InvalidSignatureText.HARD_BLOCK_HINT))
                .append("</span>");
        }
        if (!blocked.isEmpty()) {
            sb.append("<br><br><b style='color:").append(Theme.hex(Theme.BLOOD)).append("'>Blocked (")
                .append(HomeWindow.esc(InvalidSignatureText.HEADING)).append("):</b> the Java part of these mods won't load"
                    + " because \"Hard-block mods with an invalid signature\" is on in Settings.");
        }
        return sb.append("</div></html>").toString();
    }

    /** One row's label: name, file, short hash and the signature note. */
    static String rowLabel(Row row) {
        StringBuilder sb = new StringBuilder("<html><div style='width:440px'>");
        String dot = row.invalid() ? Theme.hex(Theme.BLOOD) : Theme.hex(Theme.HAZARD);
        sb.append("<span style='color:").append(dot).append("'>●</span>&nbsp; <b>").append(HomeWindow.esc(row.modName())).append("</b>");
        if (row.jar() != null) {
            sb.append("&nbsp;&nbsp;<span style='color:").append(Theme.hex(Theme.MUTED)).append("'>")
                .append(HomeWindow.esc(row.file())).append(", sha256 ").append(HomeWindow.esc(row.shaShort())).append("...</span>");
        }
        if (row.invalid()) {
            sb.append("<br><b style='color:").append(Theme.hex(Theme.BLOOD)).append("'>")
                .append(HomeWindow.esc(row.blocked() ? InvalidSignatureText.HEADING + " (blocked)" : InvalidSignatureText.HEADING))
                .append("</b>");
            if (!row.note().isBlank() && !row.blocked()) {
                sb.append(" <span style='color:").append(Theme.hex(Theme.MUTED)).append("'>")
                    .append(HomeWindow.esc(row.note().replace('\n', ' '))).append("</span>");
            }
        } else if (!row.note().isBlank()) {
            sb.append("<br><span style='color:").append(Theme.hex(Theme.MUTED)).append("'>")
                .append(HomeWindow.esc(row.note().replace('\n', ' '))).append("</span>");
        }
        return sb.append("</div></html>").toString();
    }
}
