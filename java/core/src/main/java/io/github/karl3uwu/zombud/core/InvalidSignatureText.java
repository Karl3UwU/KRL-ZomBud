package io.github.karl3uwu.zombud.core;

/**
 * Texts every approval prompt (the agent's in-game frontends and the launcher) shows for a jar whose .zbs signature is invalid but which the user may still load
 * ({@code block_invalid_signatures=false}). Kept in one place so all frontends warn the same way.
 */
public final class InvalidSignatureText {
    private InvalidSignatureText() {}

    /** Short heading, shown in red. */
    public static final String HEADING = "SIGNATURE INVALID";

    /** The full warning. */
    public static final String WARNING = "SIGNATURE INVALID: this jar does not match its author's signature. "
        + "It may have been modified or tampered with. Loading it runs its code with full access to your computer.";

    /** Label of the allow choice for such a jar (instead of "Yes"/"Allow"). */
    public static final String LOAD_ANYWAY = "Load anyway as unsigned";

    /** Label of the deny choice, the default. */
    public static final String DENY = "Deny (recommended)";

    /** Shown when "trust this author" is unavailable. */
    public static final String NO_TRUST = "Cannot trust author: the signature is invalid.";

    /** Confirmation shown before a batch with at least one "load anyway as unsigned" choice is accepted. */
    public static String confirmLoad(int count) {
        return "You chose to load " + count + " Java mod" + (count == 1 ? "" : "s") + " whose signature is INVALID.\n\n"
            + WARNING + "\n\nOnly continue if you know exactly why the signature does not match.";
    }

    /** Console frontend: the word the user has to type to load such a jar. */
    public static final String CONSOLE_CONFIRM_WORD = "LOAD-UNSIGNED";

    /** Hint in the launcher-style "how to fix" texts. */
    public static final String HARD_BLOCK_HINT =
        "To never be offered this choice, turn on \"Hard-block mods with an invalid signature\" in the launcher's Settings.";
}
