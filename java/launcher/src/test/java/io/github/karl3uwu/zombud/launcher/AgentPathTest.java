package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which agent jar path goes into JAVA_TOOL_OPTIONS when folder names don't fit the ANSI code page. */
class AgentPathTest {
    static final Charset CP1252 = Charset.forName("windows-1252");
    static final String CYRILLIC_CJK = "\u0422\u0435\u0441\u0442-\u6d4b\u8bd5";

    @TempDir
    Path tmp;

    static Path jar(Path dir) throws IOException {
        Files.createDirectories(dir);
        return Files.writeString(dir.resolve(Launcher.AGENT_JAR), "jar");
    }

    @Test
    void fitsFollowsTheCodePage() {
        assertTrue(AgentPath.fits(Path.of("C:/Users/A B/KRLZomBud.jar"), CP1252));
        assertTrue(AgentPath.fits(Path.of("C:/Users/caf\u00e9/KRLZomBud.jar"), CP1252), "Latin-1 letters fit Cp1252");
        assertFalse(AgentPath.fits(Path.of("C:/Users/" + CYRILLIC_CJK + "/KRLZomBud.jar"), CP1252));
        assertFalse(AgentPath.fits(Path.of("C:/Users/\u0101/KRLZomBud.jar"), CP1252), "no best-fit look-alikes");
        assertTrue(AgentPath.fits(Path.of("C:/Users/" + CYRILLIC_CJK + "/KRLZomBud.jar"), StandardCharsets.UTF_8),
            "UTF-8 code page (Windows beta option): everything fits");
        assertTrue(AgentPath.fits(Path.of("C:/Users/\u0422\u0435\u0441\u0442/KRLZomBud.jar"), Charset.forName("windows-1251")),
            "Cyrillic fits a Cyrillic code page");
        assertFalse(AgentPath.fits(Path.of("C:/Users/caf\u00e9/KRLZomBud.jar"), StandardCharsets.US_ASCII));
    }

    @Test
    void asciiPathIsUsedAsIs() throws IOException {
        Path a = jar(tmp.resolve("krl")).toAbsolutePath();
        Path game = jar(tmp.resolve("game")).toAbsolutePath();
        assertEquals(a, AgentPath.find(List.of(a, game), CP1252));
        assertFalse(AgentPath.skippedAny(List.of(a, game), CP1252, a));
    }

    @Test
    void pathOutsideTheCodePageFallsBackToTheGameFolder() throws IOException {
        Path a = jar(tmp.resolve(CYRILLIC_CJK)).toAbsolutePath();
        Path game = jar(tmp.resolve("game")).toAbsolutePath();
        assertEquals(game, AgentPath.find(List.of(a, game), CP1252));
        assertTrue(AgentPath.skippedAny(List.of(a, game), CP1252, game));
        assertEquals(a, AgentPath.find(List.of(a, game), StandardCharsets.UTF_8), "fits under UTF-8: used as is");
    }

    @Test
    void missingCandidatesAreSkipped() throws IOException {
        Path missing = tmp.resolve("krl").resolve(Launcher.AGENT_JAR);
        Path game = jar(tmp.resolve("game")).toAbsolutePath();
        assertEquals(game, AgentPath.find(List.of(missing, game), CP1252));
        assertFalse(AgentPath.skippedAny(List.of(missing, game), CP1252, game));
    }

    @Test
    void nothingUsableExplainsWhy() throws IOException {
        Path a = jar(tmp.resolve(CYRILLIC_CJK)).toAbsolutePath();
        Path missing = tmp.resolve("game").resolve(Launcher.AGENT_JAR);
        assertNull(AgentPath.find(List.of(a, missing), CP1252));
        String why = AgentPath.problem(List.of(a, missing), CP1252);
        assertTrue(why.contains("can't read") && why.contains("windows-1252") && why.contains(a.toString()), why);
        assertTrue(AgentPath.problem(List.of(missing), CP1252).contains("not found"));
        assertNull(AgentPath.find(List.of(), CP1252));
    }

    @Test
    void ansiCharsetIsTheJvmsOwn() {
        Charset cs = AgentPath.ansiCharset();
        assertNotNull(cs);
        String jnu = System.getProperty("sun.jnu.encoding");
        if (jnu != null) assertEquals(Charset.forName(jnu), cs);
    }
}
