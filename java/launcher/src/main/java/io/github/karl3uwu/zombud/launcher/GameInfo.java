package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.jar.JarFile;

/**
 * The game build ({@code 42.22.2}) and the agent's version. The build is read from {@code projectzomboid.jar} by the
 * agent's own reader ({@code GameBuild}, loaded from the agent jar in a throwaway class loader, so the launcher needs
 * no bytecode library), and cached in {@code <KRL>\cache\game-build.txt} keyed by the jar's size and time.
 */
public final class GameInfo {
    private GameInfo() {}

    static final String READER_CLASS = "io.github.karl3uwu.zombud.session.GameBuild";

    /** Implementation-Version from the agent jar's manifest, or null. */
    public static String loaderVersion(Path agentJar) {
        if (agentJar == null) return null;
        try (JarFile jf = new JarFile(agentJar.toFile(), false)) {
            var mf = jf.getManifest();
            return mf == null ? null : mf.getMainAttributes().getValue("Implementation-Version");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The game build, or null when it can't be told. Never throws. */
    public static String gameBuild(Path gameDir, Path agentJar, Path cacheFile) {
        Path pzJar = gameDir.resolve("projectzomboid.jar");
        String key = cacheKey(pzJar);
        if (key == null) return null;
        try {
            if (cacheFile != null && Files.isRegularFile(cacheFile)) {
                String[] lines = Files.readString(cacheFile, StandardCharsets.UTF_8).split("\\R");
                if (lines.length >= 2 && lines[0].equals(key) && !lines[1].isBlank()) return lines[1].trim();
            }
        } catch (IOException | RuntimeException ignored) {
            // read it again
        }
        String build = readWithAgent(gameDir, agentJar);
        if (build != null && cacheFile != null) {
            try {
                Files.createDirectories(cacheFile.toAbsolutePath().getParent());
                Files.writeString(cacheFile, key + "\n" + build + "\n", StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException ignored) {
                // no cache this time
            }
        }
        return build;
    }

    static String cacheKey(Path file) {
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
            return file.toAbsolutePath().normalize() + "|" + a.size() + "|" + a.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    static String readWithAgent(Path gameDir, Path agentJar) {
        if (agentJar == null || !Files.isRegularFile(agentJar)) return null;
        try (URLClassLoader cl = new URLClassLoader(new URL[] {agentJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            Class<?> c = Class.forName(READER_CLASS, true, cl);
            Object r = c.getMethod("readFromGameDir", Path.class).invoke(null, gameDir);
            return r instanceof String s && !s.isBlank() ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
