package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

class LaunchCommandTest {
    static final String EXE = "D:\\Steam\\steamapps\\common\\ProjectZomboid\\ProjectZomboid64.exe";

    @Test
    void everythingAfterTheSeparatorIsPassedThroughUnchanged() {
        String[] args = {"--", EXE, "-debug", "+connect", "1.2.3.4:16261", "a b", "\"quoted\"", "--", "x\\"};
        LaunchCommand c = LaunchCommand.parse(args);
        assertEquals(List.of(EXE, "-debug", "+connect", "1.2.3.4:16261", "a b", "\"quoted\"", "--", "x\\"), c.command());
    }

    @Test
    void withoutSeparatorAllArgumentsAreTheCommand() {
        assertEquals(List.of(EXE, "-debug"), LaunchCommand.parse(new String[] {EXE, "-debug"}).command());
    }

    @Test
    void launcherOptionsBeforeTheSeparatorAreNotPartOfTheCommand() {
        assertEquals(List.of(EXE), LaunchCommand.parse(new String[] {"-something", "--", EXE}).command());
    }

    @Test
    void emptyCommandIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> LaunchCommand.parse(new String[] {"--"}));
        assertThrows(IllegalArgumentException.class, () -> LaunchCommand.parse(new String[] {}));
        assertThrows(IllegalArgumentException.class, () -> LaunchCommand.parse(new String[] {"--", ""}));
    }

    @Test
    void gameDirAndJreBin() {
        LaunchCommand c = LaunchCommand.parse(new String[] {"--", EXE});
        Path game = Path.of("D:\\Steam\\steamapps\\common\\ProjectZomboid");
        if (isWindows()) {
            assertEquals(game, c.gameDir());
            assertEquals(game.resolve("jre64").resolve("bin"), c.jreBin());
        }
        Path posix = LaunchCommand.parse(new String[] {"--", "/games/pz/ProjectZomboid64"}).gameDir();
        assertTrue(posix.endsWith(Path.of("games", "pz")), posix.toString());
    }

    @Test
    void userDataRootHonoursCachedir() {
        Path home = Path.of("home");
        assertEquals(home.resolve("Zomboid"), LaunchCommand.parse(new String[] {"--", EXE, "-debug"}).userDataRoot(home));
        assertEquals(Path.of("E:/pzdata"),
            LaunchCommand.parse(new String[] {"--", EXE, "-cachedir=E:/pzdata"}).userDataRoot(home));
        assertEquals(Path.of("E:/pzdata"),
            LaunchCommand.parse(new String[] {"--", EXE, "-CacheDir=E:/pzdata"}).userDataRoot(home));
        assertEquals(home.resolve("Zomboid"),
            LaunchCommand.parse(new String[] {"--", EXE, "-cachedir="}).userDataRoot(home), "empty value ignored");
    }

    static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }
}
