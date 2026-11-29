package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How a modded session ended, from the agent's stage file, the exit code, a fresh {@code hs_err_pid*.log} and the
 * game's {@code console.txt}, and which mod most likely caused a crash.
 *
 * <p>Clean = exit code 0 and a {@code quit} marker and no new hs_err file. Likely cause, in order: a mod named by the
 * stack trace (a Java frame in a session jar's package, or the game's {@code | MOD: <name>} Lua trace line); else,
 * for a crash before the main menu, the session's most recently changed Java jar.
 */
public final class CrashAnalyzer {
    private CrashAnalyzer() {}

    public static final List<String> STAGE_ORDER = List.of("premain", "mods-loaded", "main-menu", "in-game", "quit");

    public record Outcome(boolean clean, int exitCode, String stage, List<String> stageErrors, Path hsErr,
                          String likelyModId, String likelyWhy, List<String> trace) {
        /** The game never reached its main menu. */
        public boolean beforeMainMenu() {
            return STAGE_ORDER.indexOf(stage) < STAGE_ORDER.indexOf("main-menu");
        }
    }

    private static final Pattern EXCEPTION = Pattern.compile("^\\s*(?:Caused by: |Exception in thread \"[^\"]*\" )?((?:[a-zA-Z_$][\\w$]*\\.)+[\\w$]*(?:Exception|Error|Throwable))\\b.*");
    private static final Pattern FRAME = Pattern.compile("^\\s*at ((?:[a-zA-Z_$][\\w$]*\\.)+)[\\w$<>]+\\(.*");
    private static final Pattern LUA_MOD = Pattern.compile("\\|\\s*MOD:\\s*(.+?)\\s*$");
    private static final Pattern LUA_TRACE_START = Pattern.compile("^\\s*STACK TRACE\\s*$");
    private static final long CONSOLE_TAIL = 8L * 1024 * 1024;

    /**
     * @param modNames display name -> mod id, to map the game's Lua trace lines; may be empty
     */
    public static Outcome analyze(SessionWriter.Info session, int exitCode, Instant started, Path gameDir, Path consoleTxt,
                                  Map<String, String> modNames) {
        List<String> stages = new ArrayList<>(), errors = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(session.stageFile(), StandardCharsets.UTF_8)) {
                int sp = line.indexOf(' ');
                if (sp < 0) continue;
                String what = line.substring(sp + 1).trim();
                if (what.startsWith("error")) errors.add(what.substring(5).trim());
                else stages.add(what);
            }
        } catch (IOException | RuntimeException ignored) {
            // no stage file: the agent never started
        }
        boolean quit = stages.contains("quit");
        String stage = "none"; // the furthest stage before quitting
        for (String s : stages) {
            if (!s.equals("quit") && STAGE_ORDER.indexOf(s) > STAGE_ORDER.indexOf(stage)) stage = s;
        }
        Path hsErr = freshHsErr(gameDir, started);
        boolean clean = exitCode == 0 && quit && hsErr == null;
        if (clean) return new Outcome(true, exitCode, "quit", errors, null, null, null, List.of());

        List<String> lines = readTail(consoleTxt);
        boolean inGame = stages.contains("in-game");
        List<String> trace = inGame ? lastTrace(lines) : firstTrace(lines);
        String[] cause = causeFromTrace(trace, session.request(), modNames);
        if (cause == null && STAGE_ORDER.indexOf(stage) < STAGE_ORDER.indexOf("main-menu")) cause = newestJar(session.request());
        return new Outcome(false, exitCode, stage, errors, hsErr, cause == null ? null : cause[0], cause == null ? null : cause[1], trace);
    }

    static Path freshHsErr(Path gameDir, Instant started) {
        if (gameDir == null || !Files.isDirectory(gameDir)) return null;
        Path best = null;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(gameDir, "hs_err_pid*.log")) {
            for (Path p : s) {
                if (Files.getLastModifiedTime(p).toInstant().isBefore(started.minusSeconds(2))) continue;
                if (best == null || Files.getLastModifiedTime(p).compareTo(Files.getLastModifiedTime(best)) > 0) best = p;
            }
        } catch (IOException ignored) {
            // none
        }
        return best;
    }

    static List<String> readTail(Path file) {
        if (file == null || !Files.isRegularFile(file)) return List.of();
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            long start = Math.max(0, f.length() - CONSOLE_TAIL);
            byte[] b = new byte[(int) (f.length() - start)];
            f.seek(start);
            f.readFully(b);
            return List.of(new String(b, StandardCharsets.UTF_8).split("\\r?\\n"));
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** console.txt's first line: {@code LOG  : General      f:0> 29-11-2026 06:30:11} (local time, when the run began). */
    private static final Pattern CONSOLE_START = Pattern.compile("(\\d{2})-(\\d{2})-(\\d{4}) (\\d{2}):(\\d{2}):(\\d{2})");
    /** The game writes console.txt's first line about when the agent writes {@code premain}; allow for a slow start. */
    static final long LATER_RUN_SLACK_SECONDS = 60;

    /**
     * True when {@code consoleTxt} belongs to a game run that began after the session's stage file was last written
     * (a later vanilla or non-launcher run rewrote it), so its trace would blame the wrong session. Uses the run's start
     * time from console.txt's first line, not the file's modification time: console.txt keeps being written long
     * after the last stage marker of the same run. False when either file or the start time can't be read.
     */
    static boolean consoleFromLaterRun(Path consoleTxt, Path stageFile) {
        Instant start = consoleStart(consoleTxt, java.time.ZoneId.systemDefault());
        if (start == null || stageFile == null) return false;
        try {
            Instant stage = Files.getLastModifiedTime(stageFile).toInstant();
            return start.isAfter(stage.plusSeconds(LATER_RUN_SLACK_SECONDS));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** When the game run that wrote {@code consoleTxt} began (its first line), or null. */
    static Instant consoleStart(Path consoleTxt, java.time.ZoneId zone) {
        if (consoleTxt == null || !Files.isRegularFile(consoleTxt)) return null;
        try (RandomAccessFile f = new RandomAccessFile(consoleTxt.toFile(), "r")) {
            byte[] b = new byte[(int) Math.min(f.length(), 512)];
            f.readFully(b);
            String first = new String(b, StandardCharsets.UTF_8).split("\\r?\\n", 2)[0];
            Matcher m = CONSOLE_START.matcher(first);
            if (!m.find()) return null;
            return java.time.LocalDateTime.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(1)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)),
                Integer.parseInt(m.group(6))).atZone(zone).toInstant();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static List<String> firstTrace(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            List<String> t = traceAt(lines, i);
            if (t != null) return t;
        }
        return List.of();
    }

    static List<String> lastTrace(List<String> lines) {
        int head = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).trim().startsWith("Caused by") && traceAt(lines, i) != null) head = i;
        }
        return head < 0 ? List.of() : traceAt(lines, head);
    }

    private static boolean isFrame(String line) {
        return FRAME.matcher(line).matches();
    }

    /** A Java exception line followed by at least one frame, or the game's Lua "STACK TRACE" block; else null. */
    private static List<String> traceAt(List<String> lines, int i) {
        String line = lines.get(i);
        if (EXCEPTION.matcher(line).matches() && i + 1 < lines.size() && (isFrame(lines.get(i + 1)) || lines.get(i + 1).trim().startsWith("Caused by"))) {
            List<String> t = new ArrayList<>();
            t.add(line.trim());
            for (int j = i + 1; j < lines.size() && t.size() < 40; j++) {
                String l = lines.get(j);
                if (isFrame(l) || l.trim().startsWith("Caused by") || l.trim().startsWith("...")) t.add(l.trim());
                else break;
            }
            return t;
        }
        if (LUA_TRACE_START.matcher(line).matches()) {
            List<String> t = new ArrayList<>();
            int start = i > 0 && lines.get(i - 1).contains("----") && i > 1 ? i - 2 : i;
            for (int j = start; j < lines.size() && t.size() < 30; j++) {
                String l = lines.get(j);
                if (j > i + 1 && l.isBlank()) break;
                if (j > i + 2 && l.startsWith("LOG  :")) break;
                t.add(l.trim());
            }
            return t;
        }
        return null;
    }

    /** {modId, why} from the trace, or null. */
    static String[] causeFromTrace(List<String> trace, LaunchRequest req, Map<String, String> modNames) {
        if (req == null) return null;
        for (String l : trace) {
            Matcher f = FRAME.matcher(l);
            if (f.matches()) {
                String cls = f.group(1);
                String best = null;
                int bestLen = -1;
                for (LaunchRequest.SessionMod m : req.mods()) {
                    for (LaunchRequest.Jar j : m.jars()) {
                        if (j.pkg() != null && (cls.equals(j.pkg() + ".") || cls.startsWith(j.pkg() + ".")) && j.pkg().length() > bestLen) {
                            best = m.id();
                            bestLen = j.pkg().length();
                        }
                    }
                }
                if (best != null) return new String[] {best, "its Java code is in the error's stack trace"};
            }
            Matcher lm = LUA_MOD.matcher(l);
            if (lm.find()) {
                String name = lm.group(1);
                String id = modNames.getOrDefault(name, req.ids().contains(name) ? name : null);
                if (id != null) return new String[] {id, "its Lua code is in the error's stack trace"};
            }
        }
        return null;
    }

    /** {modId, why} for the session's most recently changed Java jar, or null. */
    static String[] newestJar(LaunchRequest req) {
        if (req == null) return null;
        String best = null;
        long bestTime = Long.MIN_VALUE;
        for (LaunchRequest.SessionMod m : req.mods()) {
            for (LaunchRequest.Jar j : m.jars()) {
                try {
                    long t = Files.getLastModifiedTime(j.path()).toMillis();
                    if (t > bestTime) { bestTime = t; best = m.id(); }
                } catch (IOException ignored) {
                    // gone
                }
            }
        }
        return best == null ? null : new String[] {best, "it is the most recently updated Java mod and the game stopped before the main menu"};
    }

    /** Text for "Copy report": the Windows user name and home folder are replaced. */
    public static String report(Outcome o, SessionWriter.Info s, String userName, Path home) {
        StringBuilder sb = new StringBuilder();
        sb.append("KRL ZomBud crash report\n");
        sb.append("Session: ").append(s.id()).append(" (").append(s.request().label()).append(")\n");
        sb.append("Game build: ").append(s.gameBuild()).append("\n");
        sb.append("KRL ZomBud: ").append(s.loaderVersion()).append("\n");
        sb.append("Exit code: ").append(o.exitCode()).append("\n");
        sb.append("Stage reached: ").append(o.stage()).append("\n");
        sb.append("Safe Mode: ").append(s.request().safeMode()).append("\n");
        if (o.hsErr() != null) sb.append("JVM crash log: ").append(o.hsErr().getFileName()).append("\n");
        for (String e : o.stageErrors()) sb.append("Loader error: ").append(e).append("\n");
        if (o.likelyModId() != null) sb.append("Likely cause: ").append(o.likelyModId()).append(" (").append(o.likelyWhy()).append(")\n");
        sb.append("\nMods (").append(s.request().mods().size()).append("):\n");
        for (LaunchRequest.SessionMod m : s.request().mods()) {
            sb.append("  ").append(m.id());
            if (m.workshopId() != null) sb.append(" [workshop ").append(m.workshopId()).append("]");
            for (LaunchRequest.Jar j : m.jars()) sb.append(" jar ").append(j.path().getFileName()).append(" sha256 ").append(j.sha256());
            sb.append("\n");
        }
        if (!o.trace().isEmpty()) {
            sb.append("\nFirst error:\n");
            for (String l : o.trace()) sb.append("  ").append(l).append("\n");
        }
        return anonymize(sb.toString(), userName, home);
    }

    static String anonymize(String text, String userName, Path home) {
        String out = text;
        if (home != null) {
            String h = home.toString();
            out = out.replace(h, "%USERPROFILE%").replace(h.replace('\\', '/'), "%USERPROFILE%");
        }
        if (userName != null && userName.length() >= 2) {
            out = out.replaceAll("(?i)" + Pattern.quote(userName), "<user>");
        }
        return out;
    }

    /** Short sentence for the dialog. */
    public static String describeStage(String stage) {
        return switch (stage.toLowerCase(Locale.ROOT)) {
            case "none" -> "before the loader started";
            case "premain" -> "while loading (before mods were loaded)";
            case "mods-loaded" -> "while loading (before the main menu)";
            case "main-menu" -> "at the main menu";
            case "in-game" -> "during play";
            default -> "while quitting";
        };
    }
}
