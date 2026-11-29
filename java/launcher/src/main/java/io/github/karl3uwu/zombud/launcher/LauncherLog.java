package io.github.karl3uwu.zombud.launcher;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** {@code <user data>\KRL\launcher.log}: one {@code <UTC time> <message>} line per event. Never throws. */
public final class LauncherLog {
    private final Path file;

    public LauncherLog(Path file) {
        this.file = file;
    }

    public Path file() {
        return file;
    }

    public synchronized void log(String message) {
        String line = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS) + " "
            + message.replace('\n', ' ') + System.lineSeparator();
        if (file == null) {
            System.err.print(line);
            return;
        }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.err.print(line);
        }
    }
}
