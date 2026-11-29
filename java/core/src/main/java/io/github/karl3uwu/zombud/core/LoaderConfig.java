package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The loader's settings file {@code ~/.krl_zombud/config.json}, written by the agent's {@code Config} (trusted
 * authors, preload mods, a few switches). The launcher's Settings page reads and changes single keys here, keeping
 * every other key and value as it was, so the agent picks the change up on the next game start.
 */
public final class LoaderConfig {
    public static final String FILE_NAME = "config.json";
    /** true: jars with an invalid .zbs signature are always blocked (no "load anyway as unsigned" choice). */
    public static final String BLOCK_INVALID_SIGNATURES = "block_invalid_signatures";
    /** true: the KRL DevTools mod may use the agent's DevAccess (Instrumentation, read-only agent arguments). */
    public static final String DEVTOOLS = "devtools";

    private final Path file;
    private final Map<String, Object> root;

    private LoaderConfig(Path file, Map<String, Object> root) {
        this.file = file;
        this.root = root;
    }

    /** {@code <home>/.krl_zombud/config.json}. */
    public static Path defaultFile(Path home) {
        return home.resolve(".krl_zombud").resolve(FILE_NAME);
    }

    /** Empty settings when the file is missing or blank; an exception when it exists but isn't usable (never overwrite it). */
    public static LoaderConfig load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return new LoaderConfig(file, new LinkedHashMap<>());
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.isBlank()) return new LoaderConfig(file, new LinkedHashMap<>());
        try {
            return new LoaderConfig(file, Json.parseObject(text));
        } catch (RuntimeException e) {
            throw new IOException(file + " is not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Defaults to false (a missing key, or anything but {@code true}). */
    public boolean blockInvalidSignatures() {
        return Boolean.TRUE.equals(root.get(BLOCK_INVALID_SIGNATURES));
    }

    /** Call {@link #save()} to write. */
    public void setBlockInvalidSignatures(boolean value) {
        root.put(BLOCK_INVALID_SIGNATURES, value);
    }

    /** Defaults to false (a missing key, or anything but {@code true}). */
    public boolean devtools() {
        return Boolean.TRUE.equals(root.get(DEVTOOLS));
    }

    /** Call {@link #save()} to write. */
    public void setDevtools(boolean value) {
        root.put(DEVTOOLS, value);
    }

    public void save() throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public Path file() {
        return file;
    }
}
