package io.github.karl3uwu.zombud.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Builds fake user data and Steam library folders for tests (shapes from the PC experiments, no real data). */
public final class Fixture {
    private Fixture() {}

    public static Path write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /** {@code <root>/<Mod>/<sub>/mod.info} with the given lines (id first). */
    public static Path mod(Path modsRoot, String folder, String sub, String... lines) throws IOException {
        Path dir = sub == null ? modsRoot.resolve(folder) : modsRoot.resolve(folder).resolve(sub);
        write(dir.resolve("mod.info"), String.join("\n", lines) + "\n");
        return dir;
    }

    public static Path jar(Path file, String content) throws IOException {
        return write(file, content);
    }
}
