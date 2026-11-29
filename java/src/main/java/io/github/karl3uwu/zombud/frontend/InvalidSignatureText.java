package io.github.karl3uwu.zombud.frontend;

/**
 * Texts every approval frontend shows for a jar whose .zbs signature is invalid but which the user may still load
 * ({@code block_invalid_signatures=false}). The texts live in krl-core ({@link io.github.karl3uwu.zombud.core.InvalidSignatureText})
 * so the launcher's prompt warns exactly the same way.
 */
public final class InvalidSignatureText {
    private InvalidSignatureText() {}

    public static final String HEADING = io.github.karl3uwu.zombud.core.InvalidSignatureText.HEADING;
    public static final String WARNING = io.github.karl3uwu.zombud.core.InvalidSignatureText.WARNING;
    public static final String LOAD_ANYWAY = io.github.karl3uwu.zombud.core.InvalidSignatureText.LOAD_ANYWAY;
    public static final String DENY = io.github.karl3uwu.zombud.core.InvalidSignatureText.DENY;
    public static final String NO_TRUST = io.github.karl3uwu.zombud.core.InvalidSignatureText.NO_TRUST;
    public static final String CONSOLE_CONFIRM_WORD = io.github.karl3uwu.zombud.core.InvalidSignatureText.CONSOLE_CONFIRM_WORD;
    public static final String HARD_BLOCK_HINT = io.github.karl3uwu.zombud.core.InvalidSignatureText.HARD_BLOCK_HINT;

    public static String confirmLoad(int count) {
        return io.github.karl3uwu.zombud.core.InvalidSignatureText.confirmLoad(count);
    }
}
