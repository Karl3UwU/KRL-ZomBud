package io.github.karl3uwu.zombud.launcher;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The agent jar path that goes into {@code JAVA_TOOL_OPTIONS=-javaagent:"<path>"}.
 *
 * <p>The game's JVM reads environment variables in the Windows ANSI code page (Cp1252 on a Western system), not
 * as Unicode. A path with characters that code page lacks (a Cyrillic or Chinese user name under a Western code
 * page) arrives as {@code ????}, and {@code -javaagent} then stops the JVM: the game doesn't start at all. The 8.3
 * short name doesn't help: the JDK expands it to the long name before adding the jar to the class path, which fails
 * the same way ({@code AddToSystemClassLoaderSearch} error 103). Both tested 2026-11-29 on the game's Zulu 25.0.5.
 *
 * <p>So the first existing candidate whose path fits the code page is used: normally the jar next to the launcher,
 * else the game folder's. Paths that fit are used exactly as before. When none fits, modded launches are off with a
 * plain explanation. The session file path doesn't need this: it goes in {@code KRL_SESSION}, which the agent reads
 * with {@code System.getenv} (Unicode on Windows).
 */
public final class AgentPath {
    private AgentPath() {}

    /**
     * The charset the game's JVM decodes {@code JAVA_TOOL_OPTIONS} with: {@code sun.jnu.encoding} of this JVM (the
     * same runtime on the same PC), else {@code native.encoding}, else plain ASCII (the safe assumption).
     */
    public static Charset ansiCharset() {
        for (String key : new String[] {"sun.jnu.encoding", "native.encoding"}) {
            try {
                String name = System.getProperty(key);
                if (name != null && !name.isBlank()) return Charset.forName(name.trim());
            } catch (RuntimeException ignored) {
                // unknown name: try the next one
            }
        }
        return StandardCharsets.US_ASCII;
    }

    /** True when {@code path} survives the trip through {@code JAVA_TOOL_OPTIONS} in that charset. */
    public static boolean fits(Path path, Charset ansi) {
        String s = path.toString();
        return s.indexOf('"') < 0 && ansi.newEncoder().canEncode(s);
    }

    /** The first existing candidate (absolute) whose path fits; null when none exists or none fits. */
    public static Path find(List<Path> candidates, Charset ansi) {
        for (Path p : candidates) {
            if (!Files.isRegularFile(p)) continue;
            Path abs = p.toAbsolutePath();
            if (fits(abs, ansi)) return abs;
        }
        return null;
    }

    /** True when an existing candidate was passed over because its path doesn't fit (worth a log line). */
    public static boolean skippedAny(List<Path> candidates, Charset ansi, Path chosen) {
        for (Path p : candidates) {
            if (Files.isRegularFile(p) && !fits(p.toAbsolutePath(), ansi)) return true;
            if (chosen != null && p.toAbsolutePath().equals(chosen)) return false;
        }
        return false;
    }

    /** Why {@link #find} found nothing, in plain words. */
    public static String problem(List<Path> candidates, Charset ansi) {
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return Launcher.AGENT_JAR + " is in a folder whose name the game's Java can't read on this PC (code page "
                    + ansi.name() + "): " + p.toAbsolutePath() + ". Copy it into the game folder, or into a folder whose"
                    + " path has only plain Latin letters.";
            }
        }
        return Launcher.AGENT_JAR + " not found in " + candidates;
    }
}
