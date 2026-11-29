package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    @TempDir
    Path tmp;

    @Test
    void statusFileOptionBeforeTheSeparator() {
        String[] args = {"--status-file", "C:\\Temp\\krl1.tmp", "--", "game.exe", "--status-file", "x"};
        assertEquals("C:\\Temp\\krl1.tmp", Main.statusFile(args));
        assertEquals(List.of("game.exe", "--status-file", "x"), LaunchCommand.parse(args).command(),
            "the game's own arguments are not ours");
        assertNull(Main.statusFile(new String[] {"--", "game.exe", "--status-file", "x"}));
        assertNull(Main.statusFile(new String[] {"--status-file"}));
    }

    @Test
    void fileStatusWritesTheWord() throws Exception {
        Path f = tmp.resolve("status.tmp");
        Files.writeString(f, "");
        Launcher.fileStatus(f.toString()).write(Launcher.STATUS_STARTED);
        assertEquals("started", Files.readString(f));
        Launcher.fileStatus(null).write("ignored"); // no stub: nothing to do, no exception
        Launcher.fileStatus(tmp.resolve("no-such-dir").resolve("x").toString()).write("ignored");
    }
}
