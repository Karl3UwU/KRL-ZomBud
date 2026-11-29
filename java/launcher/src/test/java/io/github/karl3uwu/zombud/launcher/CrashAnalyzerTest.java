package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CrashAnalyzerTest {
    @TempDir
    Path tmp;

    Path game;
    Path console;
    SessionWriter.Info info;
    final Instant start = Instant.now().minusSeconds(60);

    @BeforeEach
    void setUp() throws Exception {
        game = Files.createDirectories(tmp.resolve("game"));
        console = tmp.resolve("console.txt");
        Path fpsJar = Files.writeString(tmp.resolve("fps.jar"), "a");
        Path oldJar = Files.writeString(tmp.resolve("old.jar"), "b");
        Files.setLastModifiedTime(oldJar, FileTime.from(Instant.parse("2025-01-01T00:00:00Z")));
        LaunchRequest req = new LaunchRequest(List.of(
                new LaunchRequest.SessionMod("Old", null, tmp, List.of(new LaunchRequest.Jar(oldJar, "11".repeat(32), "com.example.old"))),
                new LaunchRequest.SessionMod("BetterFPS", 1001L, tmp, List.of(new LaunchRequest.Jar(fpsJar, "22".repeat(32), "com.example.fps"))),
                new LaunchRequest.SessionMod("LuaOnly", null, tmp, List.of())),
            LaunchRequest.Intent.NEW, false, false, List.of(), "test");
        info = new SessionWriter(tmp.resolve("sessions")).newSession(Instant.now(), new Random(1), "42.22.2", "3.0.0", req);
        Files.createDirectories(info.reportDir());
    }

    void stages(String... s) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String x : s) sb.append("2026-11-29T00:00:00Z ").append(x).append("\n");
        Files.writeString(info.stageFile(), sb.toString());
    }

    CrashAnalyzer.Outcome analyze(int code) {
        return CrashAnalyzer.analyze(info, code, start, game, console, Map.of("Lua Only Mod", "LuaOnly"));
    }

    @Test
    void cleanQuit() throws Exception {
        stages("premain", "mods-loaded", "main-menu", "in-game", "main-menu", "quit");
        CrashAnalyzer.Outcome o = analyze(0);
        assertTrue(o.clean());
    }

    @Test
    void nonZeroExitOrNoQuitOrHsErrIsACrash() throws Exception {
        stages("premain", "mods-loaded", "main-menu", "quit");
        assertFalse(analyze(1).clean());
        assertEquals("main-menu", analyze(1).stage());
        stages("premain", "mods-loaded");
        assertFalse(analyze(0).clean());
        stages("premain", "mods-loaded", "main-menu", "quit");
        Files.writeString(game.resolve("hs_err_pid1234.log"), "#");
        CrashAnalyzer.Outcome o = analyze(0);
        assertFalse(o.clean());
        assertEquals("hs_err_pid1234.log", o.hsErr().getFileName().toString());
        Files.setLastModifiedTime(game.resolve("hs_err_pid1234.log"), FileTime.from(start.minusSeconds(3600)));
        assertTrue(analyze(0).clean(), "an old hs_err file is not this session's");
    }

    @Test
    void javaFrameNamesTheMod() throws Exception {
        stages("premain", "mods-loaded");
        Files.writeString(console, """
            LOG  : General f:0> version=42.22.2
            ERROR: General f:0> something
            java.lang.IllegalStateException: boom
            \tat com.example.fps.Hooks.onInit(Hooks.java:12)
            \tat zombie.GameWindow.init(GameWindow.java:1)
            Caused by: java.lang.NullPointerException
            \tat com.example.fps.Other.x(Other.java:3)
            LOG  : General f:0> later
            """);
        CrashAnalyzer.Outcome o = analyze(1);
        assertEquals("BetterFPS", o.likelyModId());
        assertTrue(o.likelyWhy().contains("Java"));
        assertEquals("java.lang.IllegalStateException: boom", o.trace().get(0));
        assertTrue(o.beforeMainMenu());
    }

    @Test
    void luaTraceNamesTheModByDisplayName() throws Exception {
        stages("premain", "mods-loaded", "main-menu", "in-game");
        Files.writeString(console, """
            java.lang.RuntimeException: early harmless
            \tat zombie.Foo.bar(Foo.java:1)
            -----------------------------------------
            STACK TRACE
            -----------------------------------------
            function: onTick -- file: LuaOnly.lua line # 10 | MOD: Lua Only Mod

            LOG  : General f:0> after
            """);
        CrashAnalyzer.Outcome o = analyze(0);
        assertEquals("LuaOnly", o.likelyModId(), "in game: the last trace counts");
        assertFalse(o.beforeMainMenu());
    }

    @Test
    void earlyCrashWithoutTraceBlamesTheNewestJavaMod() throws Exception {
        stages("premain");
        CrashAnalyzer.Outcome o = analyze(1);
        assertEquals("BetterFPS", o.likelyModId());
        assertTrue(o.likelyWhy().contains("most recently updated"));

        stages("premain", "mods-loaded", "main-menu", "in-game");
        assertNull(analyze(1).likelyModId(), "a crash in game with nothing in the log names no one");
    }

    @Test
    void noStageFileMeansTheLoaderNeverStarted() {
        CrashAnalyzer.Outcome o = analyze(1);
        assertEquals("none", o.stage());
        assertEquals("before the loader started", CrashAnalyzer.describeStage(o.stage()));
    }

    @Test
    void loaderErrorsAreListed() throws Exception {
        stages("premain", "error game build is 42.23.0 but the session was prepared for 42.22.2");
        assertEquals(List.of("game build is 42.23.0 but the session was prepared for 42.22.2"), analyze(1).stageErrors());
    }

    @Test
    void reportHidesTheUserName() throws Exception {
        stages("premain");
        Files.writeString(console, "java.lang.Error: x\n\tat com.example.fps.A.b(A.java:1)\n");
        CrashAnalyzer.Outcome o = analyze(1);
        String userHome = "C:\\Users\\Karlito";
        String text = CrashAnalyzer.report(o, info, "Karlito", Path.of(userHome)) + CrashAnalyzer.anonymize("at " + userHome + "\\Zomboid and KARLITO", "Karlito", Path.of(userHome));
        assertFalse(text.toLowerCase().contains("karlito"), text);
        assertTrue(text.contains("%USERPROFILE%\\Zomboid"), text);
        assertTrue(text.contains("Likely cause: BetterFPS"), text);
        assertTrue(text.contains("sha256 " + "22".repeat(32)), text);
    }

    @Test
    void crashHistorySuggestsSafeModeAfterTwoEarlyCrashes() throws Exception {
        CrashHistory h = new CrashHistory(tmp.resolve("history.txt"));
        stages("premain");
        CrashAnalyzer.Outcome early = analyze(1);
        stages("premain", "mods-loaded", "main-menu", "in-game");
        CrashAnalyzer.Outcome late = analyze(1);
        LaunchRequest r = info.request();
        assertFalse(h.suggestSafeMode(r));
        h.record("1", r, early);
        assertFalse(h.suggestSafeMode(r));
        h.record("2", r, early);
        assertTrue(h.suggestSafeMode(r));
        assertTrue(h.suggestSafeMode(r.withSafeMode(true)), "asked for the set itself");
        assertFalse(h.suggestSafeMode(r.without("Old")), "another set");
        h.record("3", r, late);
        assertFalse(h.suggestSafeMode(r), "it got past the menu");
    }

    @Test
    void aConsoleFromALaterRunIsRecognizedByItsFirstLine() throws Exception {
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss").withZone(zone);
        Path stage = Files.writeString(tmp.resolve("s.stage"), "x premain\n");
        Instant stageTime = Instant.parse("2026-11-29T04:31:56Z");
        Files.setLastModifiedTime(stage, FileTime.from(stageTime));

        Files.writeString(console, "LOG  : General      f:0> " + f.format(stageTime.minusSeconds(100)) + "\nlater lines\n");
        assertEquals(stageTime.minusSeconds(100), CrashAnalyzer.consoleStart(console, zone));
        Files.setLastModifiedTime(console, FileTime.from(stageTime.plusSeconds(3600)));
        assertFalse(CrashAnalyzer.consoleFromLaterRun(console, stage), "same run: written long after the last stage marker");

        Files.writeString(console, "LOG  : General      f:0> " + f.format(stageTime.plusSeconds(30)) + "\n");
        assertFalse(CrashAnalyzer.consoleFromLaterRun(console, stage), "within the slack: the same run's slow start");

        Files.writeString(console, "LOG  : General      f:0> " + f.format(stageTime.plusSeconds(600)) + "\n");
        assertTrue(CrashAnalyzer.consoleFromLaterRun(console, stage), "began after the session ended");

        assertFalse(CrashAnalyzer.consoleFromLaterRun(console, tmp.resolve("missing.stage")), "no stage file: can't tell");
        Files.writeString(console, "no date here\n");
        assertFalse(CrashAnalyzer.consoleFromLaterRun(console, stage), "no start time: can't tell");
        assertFalse(CrashAnalyzer.consoleFromLaterRun(tmp.resolve("none.txt"), stage));
    }
}
