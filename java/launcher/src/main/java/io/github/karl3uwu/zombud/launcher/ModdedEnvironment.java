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

    /**
     * {@code base} plus {@code JAVA_TOOL_OPTIONS=-javaagent:"<agent>" -Dkrl.session="<session>"} (in front of any
     * value the player already had) and {@code jreBin} first on PATH. Windows environment names are
     * case-insensitive, so an existing {@code Path} key is reused rather than adding a second one.
     */
    public static Map<String, String> build(Map<String, String> base, Path jreBin, Path agentJar, Path sessionFile) {
        Map<String, String> env = new LinkedHashMap<>(base);
        String toolKey = findKey(env, JAVA_TOOL_OPTIONS);
        String existing = toolKey != null ? env.remove(toolKey) : null;
        env.put(toolKey != null ? toolKey : JAVA_TOOL_OPTIONS, javaToolOptions(agentJar, sessionFile, existing));

        String pathKey = findKey(env, PATH);
        String oldPath = pathKey != null ? env.get(pathKey) : null;
        String newPath = jreBin.toString() + (oldPath == null || oldPath.isEmpty() ? "" : File.pathSeparator + oldPath);
        env.put(pathKey != null ? pathKey : PATH, newPath);
        return env;
    }

    /** The JVM splits JAVA_TOOL_OPTIONS on spaces and honours double quotes, so paths with spaces are quoted. */
    public static String javaToolOptions(Path agentJar, Path sessionFile, String existing) {
        String ours = "-javaagent:\"" + agentJar + "\" -Dkrl.session=\"" + sessionFile + "\"";
        return existing == null || existing.isBlank() ? ours : ours + " " + existing.trim();
    }

    static String findKey(Map<String, String> env, String name) {
        for (String k : env.keySet()) {
            if (k.equalsIgnoreCase(name)) return k;
        }
        return null;
    }
}
