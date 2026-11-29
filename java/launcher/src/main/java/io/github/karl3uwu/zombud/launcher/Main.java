package io.github.karl3uwu.zombud.launcher;

import java.awt.AWTEvent;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import io.github.karl3uwu.zombud.core.Approvals;

/**
 * Entry point: {@code javaw -jar KRLLauncher.jar [--status-file F] -- <game exe> [args...]}, started by
 * KRLLauncher.exe, which Steam runs as {@code "<path>\KRLLauncher.exe" %command%}. Exits with the game's exit code.
 */
public final class Main {
    private Main() {}

    /** Launcher option before {@code --}: the file KRLLauncher.exe reads afterwards (see {@link Launcher.StubStatus}). */
    public static final String STATUS_FILE_OPTION = "--status-file";

    public static void main(String[] args) {
        Launcher.StubStatus status = Launcher.fileStatus(statusFile(args));
        LaunchCommand command;
        try {
            command = LaunchCommand.parse(args);
        } catch (RuntimeException e) {
            // Nothing to run. KRLLauncher.exe checks for a command itself, so this means a manual start.
            System.err.println("usage: javaw -jar KRLLauncher.jar -- <game exe> [args...]  (" + e.getMessage() + ")");
            System.exit(2);
            return;
        }

        Path home = Path.of(System.getProperty("user.home"));
        Path userRoot = command.userDataRoot(home);
        Path krlDir = userRoot.resolve("KRL");
        LauncherLog log = new LauncherLog(krlDir.resolve("launcher.log"));
        if (!Theme.install()) log.log("FlatLaf look unavailable, using the system look");
        reportFirstWindow(status, log);
        Launcher launcher;
        try {
            List<Path> candidates = Launcher.agentCandidates(launcherJarDir(), command.gameDir());
            Path agent = Launcher.findAgent(candidates);
            Function<Path, String> gameBuild = memo(a -> GameInfo.gameBuild(command.gameDir(), a, krlDir.resolve("cache").resolve("game-build.txt")));
            SessionWriter sessions = new SessionWriter(krlDir.resolve("sessions"));
            CrashDialog crashDialog = new CrashDialog(System.getProperty("user.name"), home);
            HomeWindow homeWindow = new HomeWindow(new HomeWindow.Context(command, userRoot, krlDir, sessions.dir(), log,
                () -> gameBuild.apply(agent), () -> GameInfo.loaderVersion(agent), extraSteamRoots(),
                Approvals.defaultFile(home), crashDialog));
            Launcher.Setup setup = new Launcher.Setup(command, System.getenv(), candidates, sessions, Launcher::runProcess,
                status, log, new SecureRandom(), gameBuild, userRoot.resolve("console.txt"),
                new CrashHistory(krlDir.resolve("crash-history.txt")), homeWindow::modNames);
            launcher = new Launcher(setup, homeWindow, crashDialog);
        } catch (RuntimeException e) {
            log.log("launcher setup failed, playing vanilla (fail open): " + e);
            Launcher.Setup setup = new Launcher.Setup(command, System.getenv(), List.of(), new SessionWriter(krlDir.resolve("sessions")),
                Launcher::runProcess, status, log, new SecureRandom(), a -> null, userRoot.resolve("console.txt"),
                new CrashHistory(krlDir.resolve("crash-history.txt")), Map::of);
            launcher = new Launcher(setup, (a, p) -> Launcher.Plan.VANILLA, (o, s, safe) -> Launcher.Plan.CANCEL);
        }
        System.exit(launcher.run());
    }

    /**
     * Writes {@code ui} to the status file when the first window becomes visible: KRLLauncher.exe ends a launcher
     * that shows nothing within 30 s (JVM stall, UI deadlock) and plays vanilla instead.
     */
    static void reportFirstWindow(Launcher.StubStatus status, LauncherLog log) {
        try {
            AtomicBoolean done = new AtomicBoolean();
            AWTEventListener[] self = new AWTEventListener[1];
            self[0] = e -> {
                if (e.getID() == WindowEvent.WINDOW_OPENED && done.compareAndSet(false, true)) {
                    status.write(Launcher.STATUS_UI);
                    Toolkit.getDefaultToolkit().removeAWTEventListener(self[0]);
                }
            };
            Toolkit.getDefaultToolkit().addAWTEventListener(self[0], AWTEvent.WINDOW_EVENT_MASK);
        } catch (RuntimeException | Error e) {
            log.log("can't watch for the launcher window (" + e + "); the stub may end the launcher after 30 s");
        }
    }

    /** Steam's install folder (its libraryfolders.vdf lists every library), when it's in the usual place. */
    static List<Path> extraSteamRoots() {
        List<Path> out = new ArrayList<>();
        for (String env : new String[] {"ProgramFiles(x86)", "ProgramFiles"}) {
            String v = System.getenv(env);
            if (v != null && !v.isBlank()) out.add(Path.of(v, "Steam"));
        }
        return out;
    }

    /** Computes once per argument value (the game build is asked for several times). */
    static Function<Path, String> memo(Function<Path, String> f) {
        AtomicReference<Object[]> last = new AtomicReference<>();
        return a -> {
            Object[] l = last.get();
            if (l != null && java.util.Objects.equals(l[0], a)) return (String) l[1];
            String v = f.apply(a);
            last.set(new Object[] {a, v});
            return v;
        };
    }

    /** The value of {@code --status-file} before {@code --}, or null. */
    static String statusFile(String[] args) {
        for (int i = 0; i + 1 < args.length && !LaunchCommand.SEPARATOR.equals(args[i]); i++) {
            if (STATUS_FILE_OPTION.equals(args[i])) return args[i + 1];
        }
        return null;
    }

    /** The folder holding KRLLauncher.jar, or null when it can't be told (e.g. run from classes). */
    static Path launcherJarDir() {
        try {
            Path p = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return p.toString().endsWith(".jar") ? p.getParent() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
