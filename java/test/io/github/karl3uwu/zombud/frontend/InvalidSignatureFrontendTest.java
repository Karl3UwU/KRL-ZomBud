package io.github.karl3uwu.zombud.frontend;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.JarBatchApprovalProtocol;
import io.github.karl3uwu.zombud.ModFlags;
import io.github.karl3uwu.zombud.SteamWorkshop.SteamID64;

/** The warnings frontends show for an invalid signature, and the console's typed confirmation. */
class InvalidSignatureFrontendTest {

    @Test
    void warningTexts() {
        assertTrue(InvalidSignatureText.WARNING.startsWith("SIGNATURE INVALID: this jar does not match its author's signature."));
        assertTrue(InvalidSignatureText.WARNING.contains("modified or tampered with"));
        assertTrue(InvalidSignatureText.WARNING.contains("full access to your computer"));
        assertEquals("Load anyway as unsigned", InvalidSignatureText.LOAD_ANYWAY);
        assertTrue(InvalidSignatureText.confirmLoad(2).contains("2 Java mods"));
    }

    @Test
    void console_yesIsNotEnough_deniedByDefault() {
        String out = run("y\ny\n", invalidEntry());
        assertTrue(out.contains(InvalidSignatureText.WARNING), out);
        assertTrue(out.contains(InvalidSignatureText.CONSOLE_CONFIRM_WORD), out);
        assertEquals(Boolean.FALSE, lastEntry.decision);
        assertTrue(lastEntry.flags.has(ModFlags.MF_PERSIST));
        assertFalse(lastEntry.flags.has(ModFlags.MF_TRUST_AUTHOR));
    }

    @Test
    void console_emptyAnswerDenies() {
        run("\nn\n", invalidEntry());
        assertEquals(Boolean.FALSE, lastEntry.decision);
    }

    @Test
    void console_confirmWordLoads() {
        run(InvalidSignatureText.CONSOLE_CONFIRM_WORD + "\nn\n", invalidEntry());
        assertEquals(Boolean.TRUE, lastEntry.decision);
        assertFalse(lastEntry.flags.has(ModFlags.MF_PERSIST));
    }

    @Test
    void console_hardBlockedOffersNoChoice() {
        JarBatchApprovalProtocol.Entry e = invalidEntry();
        e.flags = e.flags.with(ModFlags.MF_SIG_BLOCKED);
        String out = run(InvalidSignatureText.CONSOLE_CONFIRM_WORD + "\nn\n", e);
        assertEquals(Boolean.FALSE, lastEntry.decision);
        assertFalse(out.contains(InvalidSignatureText.CONSOLE_CONFIRM_WORD + " to load"), out);
    }

    private JarBatchApprovalProtocol.Entry lastEntry;

    private String run(String input, JarBatchApprovalProtocol.Entry e) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        new ConsoleModApprovalFrontend(new BufferedReader(new StringReader(input)), ps).approvePendingMods(List.of(e));
        lastEntry = e;
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private static JarBatchApprovalProtocol.Entry invalidEntry() {
        return new JarBatchApprovalProtocol.Entry("m", null, Path.of("m.jar"), Path.of("mod.info"), "a".repeat(64), null,
            Boolean.FALSE, new ModFlags(ModFlags.MF_TRUST_AUTHOR), "M",
            new JarBatchApprovalProtocol.Entry.ZBSignature(false, new SteamID64(76561198000000001L), "Invalid signature.", true),
            null);
    }
}
