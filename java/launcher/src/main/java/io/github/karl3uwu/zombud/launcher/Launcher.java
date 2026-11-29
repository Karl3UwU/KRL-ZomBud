package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The launch loop, free of Swing and process details so it can be tested: ask what to play, start it, wait, and
 * after a modded session that didn't end cleanly offer the crash dialog (retry, disable a mod, Safe Mode).
 *
 * <p>Fail open: anything that goes wrong before the player has chosen runs the game vanilla, and a modded launch
 * that can't be prepared or started falls back to vanilla too (unless a game already ran). Closing the window
 * without choosing starts nothing.
 */
public final class Launcher {
    public enum Kind { VANILLA, MODDED, CANCEL }

    /** What to do next. {@code request} is set for MODDED only. */
    public record Plan(Kind kind, LaunchRequest request) {
        public static final Plan VANILLA = new Plan(Kind.VANILLA, null);
        public static final Plan CANCEL = new Plan(Kind.CANCEL, null);

        public static Plan modded(LaunchRequest r) {
            return new Plan(Kind.MODDED, r);
        }
    }

    /** Shows the home screen and blocks until the player picks; hides itself afterwards. */
    public interface Chooser {
        Plan choose(boolean moddedAvailable, String moddedProblem) throws Exception;
    }

    /** After a modded session that didn't end cleanly: what next (CANCEL = close the launcher). */
    public interface CrashHandler {
        Plan onCrash(CrashAnalyzer.Outcome outcome, SessionWriter.Info session, boolean suggestSafeMode) throws Exception;
    }

    /** Starts the game and waits for it. {@code env == null}: inherit the launcher's environment unchanged. */
    public interface GameRunner {
        int run(List<String> command, Map<String, String> env, Runnable onStarted) throws IOException, InterruptedException;
    }

    /**
     * Tells KRLLauncher.exe what happened (its {@code --status-file} option names the file): {@code ui} once the
     * window is visible, {@code starting} just before a game is started, {@code started} once it runs,
     * {@code cancelled} when the player closed the window. The stub ends a launcher that wrote nothing within 30 s
     * and plays vanilla; when the launcher ends without {@code starting}, {@code started} or {@code cancelled}, the
     * stub runs the original command itself. {@code starting} counts as handled, so the game never starts twice.
     */
    public interface StubStatus {
        void write(String status);
    }

    /** Everything the loop needs besides the UI. */
    public record Setup(LaunchCommand command, Map<String, String> baseEnv, List<Path> agentCandidates,
                        SessionWriter sessions, GameRunner runner, StubStatus status, LauncherLog log, Random random,
                        Function<Path, String> gameBuild, Path consoleTxt, CrashHistory history,
                        Supplier<Map<String, String>> modNames) {}

    public static final String AGENT_JAR = "KRLZomBud.jar";
    public static final String STATUS_UI = "ui";
    public static final String STATUS_STARTING = "starting";
    public static final String STATUS_STARTED = "started";
    public static final String STATUS_CANCELLED = "cancelled";

    private final Setup s;
    private final Chooser chooser;
    private final CrashHandler crashHandler;
    private boolean startedAny;

    public Launcher(Setup setup, Chooser chooser, CrashHandler crashHandler) {
        this.s = setup;
        this.chooser = chooser;
        this.crashHandler = crashHandler;
    }

    /** Where the agent jar may be: next to the launcher jar (the KRL folder), then the game folder. */
    public static List<Path> agentCandidates(Path launcherJarDir, Path gameDir) {
        return launcherJarDir == null ? List.of(gameDir.resolve(AGENT_JAR))
            : List.of(launcherJarDir.resolve(AGENT_JAR), gameDir.resolve(AGENT_JAR));
    }

    /**
     * The first existing candidate, absolute, whose path can go into {@code -javaagent} (see {@link AgentPath}: a
     * folder name the ANSI code page can't hold is skipped), or null.
     */
    public static Path findAgent(List<Path> candidates) {
        return AgentPath.find(candidates, AgentPath.ansiCharset());
    }

    /** Returns the exit code for the launcher process: the last game's, or 0 when nothing ran. */
    public int run() {
        s.log().log("launcher start: " + s.command().command());
        Path agent = null;
        Plan plan;
        try {
            agent = findAgent(s.agentCandidates());
            String problem = agent == null ? AgentPath.problem(s.agentCandidates(), AgentPath.ansiCharset()) : null;
            if (agent != null && AgentPath.skippedAny(s.agentCandidates(), AgentPath.ansiCharset(), agent)) {
                s.log().log("agent path outside the ANSI code page skipped, using " + agent);
            }
            plan = chooser.choose(agent != null, problem);
            if (plan == null || plan.kind() == null) throw new IllegalStateException("no choice");
            if (plan.kind() == Kind.MODDED && (agent == null || plan.request() == null)) throw new IllegalStateException(problem);
        } catch (Throwable t) {
            s.log().log("launcher failed before a choice, playing vanilla (fail open): " + t);
            plan = Plan.VANILLA;
        }

        int lastCode = 0;
        while (true) {
            s.log().log("choice: " + plan.kind() + (plan.request() != null ? " " + plan.request().label() : ""));
            switch (plan.kind()) {
                case CANCEL -> {
                    if (!startedAny) s.status().write(STATUS_CANCELLED);
                    return lastCode;
                }
                case VANILLA -> {
                    Integer code = runGame("vanilla", s.command().command(), null);
                    return code == null ? 1 : code;
                }
                case MODDED -> {
                    Modded m = runModded(agent, plan.request());
                    if (m == null) { // couldn't prepare or start
                        if (startedAny) return lastCode;
                        Integer code = runGame("vanilla", s.command().command(), null);
                        return code == null ? 1 : code;
                    }
                    lastCode = m.code;
                    CrashAnalyzer.Outcome o = analyze(m);
                    if (o.clean()) return m.code;
                    boolean safe = s.history().suggestSafeMode(plan.request());
                    try {
                        plan = crashHandler.onCrash(o, m.info, safe);
                        if (plan == null || (plan.kind() == Kind.MODDED && plan.request() == null)) plan = Plan.CANCEL;
                    } catch (Throwable t) {
                        s.log().log("crash dialog failed: " + t);
                        return m.code;
                    }
                }
            }
        }
    }

    private record Modded(SessionWriter.Info info, Instant started, int code) {}

    /** Null when the modded launch couldn't be prepared or started. */
    private Modded runModded(Path agent, LaunchRequest req) {
        Map<String, String> env;
        SessionWriter.Info info;
        try {
            info = s.sessions().newSession(Instant.now(), s.random(), s.gameBuild().apply(agent), GameInfo.loaderVersion(agent), req);
            Path file = s.sessions().write(info);
            env = ModdedEnvironment.build(s.baseEnv(), s.command().jreBin(), agent, file);
            s.log().log("session " + info.id() + " written to " + file + " (" + req.mods().size() + " mods, safe mode "
                + req.safeMode() + "); agent " + agent);
        } catch (IOException | RuntimeException e) {
            s.log().log("modded launch could not be prepared (" + e + ")" + (startedAny ? "" : ", playing vanilla (fail open)"));
            return null;
        }
        List<String> cmd = new ArrayList<>(s.command().command());
        cmd.addAll(req.extraArgs());
        Instant started = Instant.now();
        Integer code = runGame("modded session " + info.id(), cmd, env);
        return code == null ? null : new Modded(info, started, code);
    }

    private CrashAnalyzer.Outcome analyze(Modded m) {
        CrashAnalyzer.Outcome o;
        try {
            o = CrashAnalyzer.analyze(m.info, m.code, m.started, s.command().gameDir(), s.consoleTxt(), s.modNames().get());
        } catch (RuntimeException e) {
            s.log().log("crash check failed: " + e);
            o = new CrashAnalyzer.Outcome(m.code == 0, m.code, "unknown", List.of(), null, null, null, List.of());
        }
        s.history().record(m.info.id(), m.info.request(), o);
        writeResult(m.info, o);
        s.log().log("session " + m.info.id() + (o.clean() ? " ended cleanly" : " did not end cleanly: stage " + o.stage()
            + ", exit " + o.exitCode() + (o.likelyModId() != null ? ", likely " + o.likelyModId() : "")));
        return o;
    }

    /** {@code <id>.result}: the launcher has looked at how the session ended. */
    static void writeResult(SessionWriter.Info info, CrashAnalyzer.Outcome o) {
        try {
            Files.writeString(info.reportDir().resolve(info.id() + ".result"),
                (o.clean() ? "clean" : "crash") + " " + o.exitCode() + " " + o.stage() + "\n", StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            // the next start may ask about it again
        }
    }

    /** Null when the game couldn't be started. */
    private Integer runGame(String what, List<String> cmd, Map<String, String> env) {
        // Before the process exists: if "started" can't be written later, the stub still won't start a second game.
        if (!startedAny) s.status().write(STATUS_STARTING);
        try {
            int code = s.runner().run(cmd, env, () -> {
                if (!startedAny) s.status().write(STATUS_STARTED);
                startedAny = true;
                s.log().log("game started (" + what + ")");
            });
            s.log().log("game exited with code " + code + " (" + what + ")");
            return code;
        } catch (IOException | RuntimeException e) {
            s.log().log("game could not be started (" + what + "): " + e);
            // nothing runs: take "starting" back, so the stub can still run the original command (fail open)
            if (!startedAny) s.status().write(STATUS_UI);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            s.log().log("interrupted while waiting for the game (" + what + ")");
            return 1;
        }
    }

    /**
     * The newest session that the launcher never looked at (it was closed or crashed while the game ran) and that has
     * no {@code quit} marker, or null.
     */
    public static Path unfinishedSession(Path sessionsDir) {
        try {
            List<String> ids = SessionWriter.ids(sessionsDir);
            if (ids.isEmpty()) return null;
            String id = ids.get(ids.size() - 1);
            if (Files.exists(sessionsDir.resolve(id + ".result"))) return null;
            Path stage = sessionsDir.resolve(id + ".stage");
            if (Files.isRegularFile(stage) && Files.readString(stage, StandardCharsets.UTF_8).contains(" quit")) return null;
            return sessionsDir.resolve(id + ".json");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The real {@link StubStatus}: the file given with {@code --status-file}, or nothing without one. {@code ui}
     * never replaces {@code started} or {@code cancelled} (the stub would then run the game a second time).
     */
    public static StubStatus fileStatus(String path) {
        return guarded(st -> {
            if (path == null || path.isBlank()) return;
            try {
                Files.writeString(Path.of(path), st, StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException ignored) {
                // the stub then treats it as a failed launcher; nothing better to do here
            }
        });
    }

    /** Drops {@code ui} once {@code started} or {@code cancelled} was written. */
    static StubStatus guarded(StubStatus raw) {
        String[] last = {null};
        return st -> {
            synchronized (last) {
                if (STATUS_UI.equals(st) && (STATUS_STARTED.equals(last[0]) || STATUS_CANCELLED.equals(last[0]))) return;
                last[0] = st;
            }
            raw.write(st);
        };
    }

    /** The real {@link GameRunner}: same command, same working folder, output not captured. */
    public static int runProcess(List<String> command, Map<String, String> env, Runnable onStarted)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command).inheritIO();
        if (env != null) {
            pb.environment().clear();
            pb.environment().putAll(env);
        }
        Process p = pb.start();
        onStarted.run();
        return p.waitFor();
    }
}
