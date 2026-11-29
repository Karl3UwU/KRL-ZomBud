package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The launch loop: fail open, vanilla vs modded, and the crash dialog's choices. Fake UI and process runner. */
class LauncherTest {
    @TempDir
    Path tmp;

    Path gameDir;
    Path agent;
    Path sessionsDir;
    LaunchCommand command;
    final Map<String, String> baseEnv = Map.of("Path", "C:\\Windows", "SteamAppId", "108600");
    final List<String> statuses = new ArrayList<>();
    final List<Run> runs = new ArrayList<>();
    final List<CrashAnalyzer.Outcome> crashes = new ArrayList<>();
    final List<Boolean> safeSuggested = new ArrayList<>();
    LauncherLog log;

    record Run(List<String> command, Map<String, String> env) {}

    @BeforeEach
    void setUp() throws IOException {
        gameDir = Files.createDirectories(tmp.resolve("game"));
        agent = tmp.resolve("krl").resolve(Launcher.AGENT_JAR);
        Files.createDirectories(agent.getParent());
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, "9.9.9");
        try (var out = new JarOutputStream(Files.newOutputStream(agent), mf)) {
            // manifest only
        }
        command = new LaunchCommand(List.of(gameDir.resolve("ProjectZomboid64.exe").toString(), "-debug"));
        sessionsDir = tmp.resolve("KRL").resolve("sessions");
        log = new LauncherLog(tmp.resolve("KRL").resolve("launcher.log"));
    }

    Launcher launcher(Launcher.Chooser chooser, Launcher.GameRunner runner, Launcher.CrashHandler crash) {
        Launcher.Setup s = new Launcher.Setup(command, baseEnv, List.of(agent, gameDir.resolve(Launcher.AGENT_JAR)),
            new SessionWriter(sessionsDir), runner, statuses::add, log, new Random(7), a -> "42.22.2",
            tmp.resolve("console.txt"), new CrashHistory(tmp.resolve("KRL").resolve("crash-history.txt")), Map::of);
        return new Launcher(s, chooser, (o, info, safe) -> {
            crashes.add(o);
            safeSuggested.add(safe);
            return crash.onCrash(o, info, safe);
        });
    }

    Launcher launcher(Launcher.Chooser chooser, Launcher.GameRunner runner) {
        return launcher(chooser, runner, (o, s, safe) -> Launcher.Plan.CANCEL);
    }

    /** Records the run; a modded run writes the given stage lines (as the agent would) and exits with the code. */
    Launcher.GameRunner game(int exitCode, String... stages) {
        return (cmd, env, onStarted) -> {
            runs.add(new Run(cmd, env));
            onStarted.run();
            if (env != null) {
                Path session = Path.of(env.get(ModdedEnvironment.KRL_SESSION));
                Path stage = session.resolveSibling(session.getFileName().toString().replace(".json", ".stage"));
                StringBuilder sb = new StringBuilder();
                for (String st : stages) sb.append("2026-11-29T00:00:00Z ").append(st).append("\n");
                Files.writeString(stage, sb.toString());
            }
            return exitCode;
        };
    }

    static LaunchRequest request(String... ids) {
        List<LaunchRequest.SessionMod> mods = new ArrayList<>();
        for (String id : ids) mods.add(new LaunchRequest.SessionMod(id, null, Path.of("/mods/" + id), List.of()));
        return new LaunchRequest(mods, LaunchRequest.Intent.NEW, false, false, List.of(), "test");
    }

    @Test
    void vanillaRunsTheOriginalCommandWithTheInheritedEnvironment() {
        int code = launcher((a, p) -> Launcher.Plan.VANILLA, game(3)).run();
        assertEquals(3, code, "the game's exit code");
        assertEquals(1, runs.size());
        assertEquals(command.command(), runs.get(0).command());
        assertNull(runs.get(0).env(), "nothing added: inherit");
        assertEquals(List.of(Launcher.STATUS_STARTING, Launcher.STATUS_STARTED), statuses);
        assertTrue(crashes.isEmpty(), "vanilla crashes are not ours to judge");
    }

    @Test
    void moddedAddsAgentAndSessionToTheChildOnly() throws Exception {
        int code = launcher((a, p) -> Launcher.Plan.modded(request("A", "B")), game(0, "premain", "mods-loaded", "main-menu", "quit")).run();
        assertEquals(0, code);
        assertEquals(1, runs.size());
        Run r = runs.get(0);
        assertEquals(command.command(), r.command(), "same command as vanilla");
        String jto = r.env().get("JAVA_TOOL_OPTIONS");
        assertEquals("-javaagent:\"" + agent.toAbsolutePath() + "\"", jto);
        Path session = Path.of(r.env().get(ModdedEnvironment.KRL_SESSION));
        assertTrue(Files.isRegularFile(session) && session.startsWith(sessionsDir), session.toString());
        assertTrue(r.env().get("Path").startsWith(command.jreBin().toString()), r.env().get("Path"));
        assertEquals("108600", r.env().get("SteamAppId"));
        assertFalse(baseEnv.containsKey("JAVA_TOOL_OPTIONS"), "launcher's own environment untouched");

        String id = SessionWriter.ids(sessionsDir).get(0);
        String json = Files.readString(sessionsDir.resolve(id + ".json"));
        assertTrue(json.contains("\"loaderVersion\": \"9.9.9\"") && json.contains("\"gameBuild\": \"42.22.2\""), json);
        assertEquals("clean 0 quit", Files.readString(sessionsDir.resolve(id + ".result")).trim());
        assertTrue(crashes.isEmpty());
        assertNull(Launcher.unfinishedSession(sessionsDir));
    }

    @Test
    void extraArgsGoToTheModdedCommandOnly() {
        LaunchRequest join = new LaunchRequest(List.of(), new LaunchRequest.Intent(LaunchRequest.IntentKind.JOIN, "h:1"),
            false, false, List.of("+connect", "h:1"), "join");
        launcher((a, p) -> Launcher.Plan.modded(join), game(0, "premain", "quit")).run();
        assertEquals(List.of(command.command().get(0), "-debug", "+connect", "h:1"), runs.get(0).command());
    }

    @Test
    void closingTheWindowStartsNothing() {
        int code = launcher((a, p) -> Launcher.Plan.CANCEL, game(0)).run();
        assertEquals(0, code);
        assertTrue(runs.isEmpty());
        assertEquals(List.of(Launcher.STATUS_CANCELLED), statuses);
    }

    @Test
    void uiFailureBeforeAChoicePlaysVanilla() {
        launcher((a, p) -> { throw new IllegalStateException("no display"); }, game(0)).run();
        assertEquals(1, runs.size());
        assertNull(runs.get(0).env());
        launcher((a, p) -> { throw new NoClassDefFoundError("javax/swing/JFrame"); }, game(0)).run();
        assertEquals(2, runs.size());
        assertNull(runs.get(1).env());
    }

    @Test
    void missingAgentDisablesModdedAndAModdedChoicePlaysVanilla() throws IOException {
        Files.delete(agent);
        boolean[] offered = {true};
        String[] problem = {null};
        launcher((a, p) -> { offered[0] = a; problem[0] = p; return Launcher.Plan.modded(request("A")); }, game(0)).run();
        assertFalse(offered[0]);
        assertTrue(problem[0].contains(Launcher.AGENT_JAR), problem[0]);
        assertEquals(1, runs.size());
        assertNull(runs.get(0).env(), "fail open to vanilla");
    }

    @Test
    void agentInGameFolderIsUsedWhenNoneNextToTheLauncher() throws IOException {
        Path inGame = gameDir.resolve(Launcher.AGENT_JAR);
        Files.move(agent, inGame);
        launcher((a, p) -> Launcher.Plan.modded(request()), game(0, "premain", "quit")).run();
        assertTrue(runs.get(0).env().get("JAVA_TOOL_OPTIONS").contains(inGame.toAbsolutePath().toString()));
    }

    @Test
    void sessionThatCannotBeWrittenPlaysVanilla() throws IOException {
        Files.createDirectories(sessionsDir.getParent());
        Files.writeString(sessionsDir, "a file where the folder should be");
        launcher((a, p) -> Launcher.Plan.modded(request("A")), game(0)).run();
        assertEquals(1, runs.size());
        assertNull(runs.get(0).env());
    }

    @Test
    void moddedStartFailurePlaysVanilla() {
        Launcher.GameRunner runner = (cmd, env, onStarted) -> {
            runs.add(new Run(cmd, env));
            if (env != null) throw new IOException("CreateProcess error=2");
            onStarted.run();
            return 0;
        };
        launcher((a, p) -> Launcher.Plan.modded(request("A")), runner).run();
        assertEquals(2, runs.size());
        assertNotNull(runs.get(0).env());
        assertNull(runs.get(1).env());
        assertEquals(List.of(Launcher.STATUS_STARTING, Launcher.STATUS_UI, Launcher.STATUS_STARTING,
            Launcher.STATUS_STARTED), statuses, "starting taken back after the failed start");
    }

    @Test
    void vanillaStartFailureLeavesNoHandledStatusSoTheStubRunsTheCommand() {
        Launcher.GameRunner runner = (cmd, env, onStarted) -> { throw new IOException("not found"); };
        int code = launcher((a, p) -> Launcher.Plan.VANILLA, runner).run();
        assertEquals(1, code);
        assertEquals(List.of(Launcher.STATUS_STARTING, Launcher.STATUS_UI), statuses,
            "the last status is not one the stub treats as handled");
    }

    @Test
    void startingIsWrittenBeforeTheGameProcessStarts() {
        List<String> atStart = new ArrayList<>();
        Launcher.GameRunner runner = (cmd, env, onStarted) -> {
            atStart.addAll(statuses);
            onStarted.run();
            return 0;
        };
        launcher((a, p) -> Launcher.Plan.VANILLA, runner).run();
        assertEquals(List.of(Launcher.STATUS_STARTING), atStart);
    }

    @Test
    void guardedStatusNeverReplacesStartedOrCancelledWithUi() {
        List<String> written = new ArrayList<>();
        Launcher.StubStatus g = Launcher.guarded(written::add);
        g.write(Launcher.STATUS_UI);
        g.write(Launcher.STATUS_STARTING);
        g.write(Launcher.STATUS_UI);
        g.write(Launcher.STATUS_STARTED);
        g.write(Launcher.STATUS_UI);
        assertEquals(List.of("ui", "starting", "ui", "started"), written);
        written.clear();
        Launcher.StubStatus c = Launcher.guarded(written::add);
        c.write(Launcher.STATUS_CANCELLED);
        c.write(Launcher.STATUS_UI);
        assertEquals(List.of("cancelled"), written);
    }

    @Test
    void crashOffersTheDialogAndRetryDisableSafeModeRunAgain() throws Exception {
        List<Launcher.Plan> answers = new ArrayList<>();
        LaunchRequest req = request("A", "B");
        answers.add(Launcher.Plan.modded(req.without("B")));
        answers.add(Launcher.Plan.modded(req.withSafeMode(true)));
        answers.add(Launcher.Plan.CANCEL);
        int[] call = {0};
        int code = launcher((a, p) -> Launcher.Plan.modded(req), game(1, "premain"),
            (o, s, safe) -> answers.get(call[0]++)).run();
        assertEquals(1, code, "the last game's code");
        assertEquals(3, runs.size());
        assertEquals(3, crashes.size());
        assertEquals("premain", crashes.get(0).stage());
        assertTrue(crashes.get(0).beforeMainMenu());
        List<String> ids = SessionWriter.ids(sessionsDir);
        assertEquals(3, ids.size());
        assertEquals(List.of("A"), SessionWriter.readRequest(sessionsDir.resolve(ids.get(1) + ".json")).ids());
        assertTrue(SessionWriter.readRequest(sessionsDir.resolve(ids.get(2) + ".json")).safeMode());
        assertEquals(List.of(Launcher.STATUS_STARTING, Launcher.STATUS_STARTED), statuses, "status written once");
    }

    @Test
    void twoCrashesBeforeTheMenuSuggestSafeMode() {
        LaunchRequest req = request("A");
        List<Launcher.Plan> answers = List.of(Launcher.Plan.modded(req), Launcher.Plan.CANCEL);
        int[] call = {0};
        launcher((a, p) -> Launcher.Plan.modded(req), game(1, "premain", "mods-loaded"), (o, s, safe) -> answers.get(call[0]++)).run();
        assertEquals(List.of(false, true), safeSuggested);
    }

    @Test
    void noQuitMarkerIsACrashEvenWithExitCodeZero() {
        launcher((a, p) -> Launcher.Plan.modded(request("A")), game(0, "premain", "mods-loaded", "main-menu", "in-game")).run();
        assertEquals(1, crashes.size());
        assertEquals("in-game", crashes.get(0).stage());
        assertFalse(crashes.get(0).beforeMainMenu());
    }

    @Test
    void unfinishedSessionIsFoundOnTheNextStart() throws Exception {
        SessionWriter w = new SessionWriter(sessionsDir);
        SessionWriter.Info info = w.newSession(java.time.Instant.now(), new Random(1), "42.22.2", "x", request("A"));
        w.write(info);
        Files.writeString(info.stageFile(), "t premain\nt mods-loaded\n");
        assertEquals(info.file(), Launcher.unfinishedSession(sessionsDir));
        Files.writeString(info.stageFile(), "t premain\nt quit\n");
        assertNull(Launcher.unfinishedSession(sessionsDir));
    }

    @Test
    void agentCandidates() {
        Path krl = Path.of("krl");
        assertEquals(List.of(krl.resolve(Launcher.AGENT_JAR), gameDir.resolve(Launcher.AGENT_JAR)),
            Launcher.agentCandidates(krl, gameDir));
        assertEquals(List.of(gameDir.resolve(Launcher.AGENT_JAR)), Launcher.agentCandidates(null, gameDir));
    }

    @Test
    void realProcessRunnerPassesExitCodeAndEnvironment() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path src = tmp.resolve("Exit.java");
        Files.writeString(src, "class Exit { public static void main(String[] a) { System.exit("
            + "\"yes\".equals(System.getenv(\"KRL_T\")) ? 7 : 5); } }");
        boolean[] started = {false};
        int withEnv = Launcher.runProcess(List.of(java, src.toString()),
            Map.of("KRL_T", "yes", "SystemRoot", System.getenv().getOrDefault("SystemRoot", "")), () -> started[0] = true);
        assertTrue(started[0]);
        assertEquals(7, withEnv);
        assertEquals(5, Launcher.runProcess(List.of(java, src.toString()), null, () -> {}));
    }
}
