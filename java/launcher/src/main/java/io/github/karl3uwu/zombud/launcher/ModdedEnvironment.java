package io.github.karl3uwu.zombud.launcher;

import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The environment of a modded game process: the launcher's own environment plus the agent. Only the child gets
 * it; nothing global changes, and a vanilla launch gets the inherited environment untouched.
 */
public final class ModdedEnvironment {
    private ModdedEnvironment() {}

    public static final String JAVA_TOOL_OPTIONS = "JAVA_TOOL_OPTIONS";
    public static final String PATH = "PATH";
    /** The agent's own variable for the session file (the agent's {@code SessionLoader.ENV}). */
    public static final String KRL_SESSION = "KRL_SESSION";

    /**
     * {@code base} plus {@code JAVA_TOOL_OPTIONS=-javaagent:"<agent>"} (in front of any value the player already
     * had), {@code KRL_SESSION=<session>} and {@code jreBin} first on PATH. Windows environment names are
     * case-insensitive, so existing keys ({@code Path}) are reused rather than adding a second one.
     *
     * <p>The session goes in its own variable, not as {@code -Dkrl.session} in JAVA_TOOL_OPTIONS: the JVM decodes
     * JAVA_TOOL_OPTIONS in the ANSI code page, which garbles a user folder with e.g. Cyrillic letters on a Western
     * system, while the agent reads KRL_SESSION as Unicode. The agent jar path must still fit the code page
     * ({@link AgentPath}).
     */
    public static Map<String, String> build(Map<String, String> base, Path jreBin, Path agentJar, Path sessionFile) {
        Map<String, String> env = new LinkedHashMap<>(base);
        String toolKey = findKey(env, JAVA_TOOL_OPTIONS);
        String existing = toolKey != null ? env.remove(toolKey) : null;
        env.put(toolKey != null ? toolKey : JAVA_TOOL_OPTIONS, javaToolOptions(agentJar, existing));

        String sessionKey = findKey(env, KRL_SESSION);
        env.put(sessionKey != null ? sessionKey : KRL_SESSION, sessionFile.toString());

        String pathKey = findKey(env, PATH);
        String oldPath = pathKey != null ? env.get(pathKey) : null;
        String newPath = jreBin.toString() + (oldPath == null || oldPath.isEmpty() ? "" : File.pathSeparator + oldPath);
        env.put(pathKey != null ? pathKey : PATH, newPath);
        return env;
    }

    /** The JVM splits JAVA_TOOL_OPTIONS on spaces and honours double quotes, so paths with spaces are quoted. */
    public static String javaToolOptions(Path agentJar, String existing) {
        String ours = "-javaagent:\"" + agentJar + "\"";
        return existing == null || existing.isBlank() ? ours : ours + " " + existing.trim();
    }

    static String findKey(Map<String, String> env, String name) {
        for (String k : env.keySet()) {
            if (k.equalsIgnoreCase(name)) return k;
        }
        return null;
    }
}
