package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Karl3's trust decision (2026-11-30): no central author registry. Zed's bundled {@code authors} list is gone, and no
 * code, build script or resource may bring it back. Keys come from the verified-key cache or the author's Steam
 * profile only.
 */
class NoCentralRegistryTest {
    /** The repository root (core tests run in java/core). */
    static final Path ROOT = Path.of("..", "..").toAbsolutePath().normalize();

    // split so this file doesn't match itself
    static final List<String> FORBIDDEN = List.of("authors" + ".json", "Author" + "Registry", "Known" + "Authors",
        "signAuthors" + "Json", "known authors" + " list");

    @Test
    void theRegistryFilesAreGone() {
        assertTrue(Files.isDirectory(ROOT.resolve("java")), "repo root not found from " + Path.of("").toAbsolutePath());
        assertFalse(Files.exists(ROOT.resolve("authors" + ".json")));
        assertFalse(Files.exists(ROOT.resolve("authors")));
        assertNull(NoCentralRegistryTest.class.getResource("/authors" + ".json"), "nothing bundles it");
    }

    @Test
    void noCodeOrBuildScriptMentionsIt() throws IOException {
        List<String> hits = new ArrayList<>();
        for (String dir : List.of("java", "installer", "c", "42", "common")) {
            Path base = ROOT.resolve(dir);
            if (!Files.isDirectory(base)) continue;
            try (Stream<Path> files = Files.walk(base)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    String rel = ROOT.relativize(f).toString().replace('\\', '/');
                    if (rel.contains("/build/") || rel.contains("/.gradle/") || rel.startsWith("installer/testdata/")
                        || rel.contains("/bin/") || !Files.isRegularFile(f)) continue;
                    String name = f.getFileName().toString();
                    if (!(name.endsWith(".java") || name.endsWith(".gradle") || name.endsWith(".go") || name.endsWith(".lua")
                        || name.endsWith(".c") || name.endsWith(".h") || name.endsWith(".properties") || name.endsWith(".info"))) continue;
                    String text = Files.readString(f, StandardCharsets.ISO_8859_1);
                    for (String bad : FORBIDDEN) {
                        if (text.contains(bad)) hits.add(rel + ": " + bad);
                    }
                }
            }
        }
        assertEquals(List.of(), hits);
    }
}
