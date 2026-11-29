package io.github.karl3uwu.zombud.devtools;

import io.github.karl3uwu.zombud.api.Env;

/** Small helpers for the dev tools (only the agent's public API underneath). */
public final class DevUtils {
    private DevUtils() {}

    /**
     * Returns the console log file path for the current process.
     * Server uses Server/server-console.txt, client/SP use console.txt.
     */
    public static String getConsoleLogPath() {
        String cacheDir = Env.cacheDir();
        if (Env.isServer()) {
            return cacheDir + "/server-console.txt";
        }
        return cacheDir + "/console.txt";
    }

    public static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** {@code "Lnet/bytebuddy/asm/Advice;"} or {@code "net/bytebuddy/asm/Advice"} to {@code "net.bytebuddy.asm.Advice"}. */
    public static String toCanonicalName(String internalName) {
        if (isBlank(internalName)) return internalName;
        if (internalName.startsWith("L") && internalName.endsWith(";")) {
            internalName = internalName.substring(1, internalName.length() - 1);
        }
        return internalName.replace('/', '.');
    }
}
