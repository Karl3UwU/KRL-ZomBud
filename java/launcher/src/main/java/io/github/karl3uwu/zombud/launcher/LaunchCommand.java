package io.github.karl3uwu.zombud.launcher;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Steam's original command ({@code %command%}), as KRLLauncher.exe passes it after {@code --}:
 * {@code javaw -jar KRLLauncher.jar -- <game exe> [args...]}. It is run unchanged for both vanilla and modded.
 */
public record LaunchCommand(List<String> command) {
    public static final String SEPARATOR = "--";

    public LaunchCommand {
        command = List.copyOf(command);
        if (command.isEmpty() || command.get(0).isBlank()) {
            throw new IllegalArgumentException("no game command after " + SEPARATOR);
        }
    }

    /** Everything after the first {@code --}, byte for byte. Without {@code --}, every argument is the command. */
    public static LaunchCommand parse(String[] args) {
        List<String> all = Arrays.asList(args);
        int sep = all.indexOf(SEPARATOR);
        return new LaunchCommand(sep < 0 ? all : all.subList(sep + 1, all.size()));
    }

    public Path gameExe() {
        return Path.of(command.get(0));
    }

    /** The folder holding the game exe (and jre64). */
    public Path gameDir() {
        Path parent = gameExe().toAbsolutePath().getParent();
        if (parent == null) throw new IllegalArgumentException("game exe has no folder: " + command.get(0));
        return parent;
    }

    /** {@code <game>\jre64\bin}: first on the modded child's PATH (E2: another Java on PATH breaks -javaagent). */
    public Path jreBin() {
        return gameDir().resolve("jre64").resolve("bin");
    }

    /**
     * The game's user data folder: {@code -cachedir=<dir>} from the command when the player set one in Steam,
     * else {@code <home>\Zomboid}.
     */
    public Path userDataRoot(Path userHome) {
        for (String a : command.subList(1, command.size())) {
            if (a.regionMatches(true, 0, "-cachedir=", 0, 10) && a.length() > 10) {
                return Path.of(a.substring(10));
            }
        }
        return userHome.resolve("Zomboid");
    }
}
