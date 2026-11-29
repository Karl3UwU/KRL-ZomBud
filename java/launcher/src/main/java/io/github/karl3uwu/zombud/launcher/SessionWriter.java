package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.github.karl3uwu.zombud.core.Json;

/**
 * Session files for modded launches (format v1, {@code doc/SessionFile.md}) in {@code <user data>\KRL\sessions\}:
 * {@code <id>.json}, the agent's {@code <id>.stage}, and the launcher's {@code <id>.result} once it has looked at how
 * the session ended. The newest {@link #KEEP} sessions are kept.
 */
public final class SessionWriter {
    public static final int KEEP = 10;
    public static final String UNKNOWN = "unknown";

    private static final Pattern ID_PATTERN = Pattern.compile("\\d{8}-\\d{9}-[0-9a-f]{8}");
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmssSSS").withZone(ZoneOffset.UTC);

    /** One session. {@code gameBuild}/{@code loaderVersion} are {@link #UNKNOWN} when not known. */
    public record Info(String id, Instant created, String gameBuild, String loaderVersion, Path stageFile, Path reportDir,
                       LaunchRequest request) {
        public Path file() {
            return reportDir.resolve(id + ".json");
        }
    }

    private final Path dir;

    public SessionWriter(Path sessionsDir) {
        this.dir = sessionsDir;
    }

    public Path dir() {
        return dir;
    }

    /** Ids sort by time: {@code yyyyMMdd-HHmmssSSS-<8 hex>} (UTC). */
    public static String newId(Instant now, Random random) {
        byte[] b = new byte[4];
        random.nextBytes(b);
        return ID_TIME.format(now) + "-" + HexFormat.of().formatHex(b);
    }

    public Info newSession(Instant now, Random random, String gameBuild, String loaderVersion, LaunchRequest request) {
        String id = newId(now, random);
        try { // always after the newest existing session, even within the same millisecond
            List<String> existing = ids(dir);
            while (!existing.isEmpty() && id.compareTo(existing.get(existing.size() - 1)) <= 0) {
                now = now.plusMillis(1);
                id = newId(now, random);
            }
        } catch (IOException ignored) {
            // no folder yet
        }
        return new Info(id, now.truncatedTo(ChronoUnit.SECONDS), orUnknown(gameBuild), orUnknown(loaderVersion),
            dir.resolve(id + ".stage"), dir, request);
    }

    /** Writes {@code <id>.json}, then prunes old sessions. Returns the file. */
    public Path write(Info s) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(s.id() + ".json");
        Path tmp = dir.resolve(s.id() + ".json.tmp");
        Files.writeString(tmp, toJson(s), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        prune(dir, KEEP);
        return file;
    }

    public static String toJson(Info s) {
        LaunchRequest r = s.request();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("schema", 1L);
        o.put("id", s.id());
        o.put("created", s.created().truncatedTo(ChronoUnit.SECONDS).toString());
        o.put("gameBuild", s.gameBuild());
        o.put("loaderVersion", s.loaderVersion());
        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("kind", r.intent().kind().name().toLowerCase(Locale.ROOT));
        switch (r.intent().kind()) {
            case CONTINUE -> intent.put("save", r.intent().target());
            case HOST -> intent.put("server", r.intent().target());
            case JOIN -> intent.put("address", r.intent().target());
            default -> { }
        }
        o.put("intent", intent);
        List<Object> mods = new ArrayList<>();
        for (LaunchRequest.SessionMod m : r.mods()) {
            Map<String, Object> mo = new LinkedHashMap<>();
            mo.put("id", m.id());
            if (m.workshopId() != null) mo.put("workshopId", m.workshopId());
            mo.put("dir", m.dir().toString());
            if (!m.jars().isEmpty()) {
                List<Object> jars = new ArrayList<>();
                for (LaunchRequest.Jar j : m.jars()) {
                    Map<String, Object> jo = new LinkedHashMap<>();
                    jo.put("jar", j.path().toString());
                    jo.put("sha256", j.sha256().toLowerCase(Locale.ROOT));
                    jo.put("pkg", j.pkg());
                    jars.add(jo);
                }
                mo.put("java", jars);
            }
            mods.add(mo);
        }
        o.put("mods", mods);
        if (r.gameModList()) o.put("modSource", "game");
        o.put("safeMode", r.safeMode());
        Map<String, Object> cf = new LinkedHashMap<>();
        cf.put("enabled", !r.safeMode());
        o.put("coreFixes", cf);
        o.put("stageFile", s.stageFile().toString());
        o.put("reportDir", s.reportDir().toString());
        // launcher-only fields (the loader ignores unknown fields): enough to retry the same launch later
        if (!r.extraArgs().isEmpty()) o.put("krlExtraArgs", new ArrayList<Object>(r.extraArgs()));
        if (r.label() != null) o.put("krlLabel", r.label());
        return Json.write(o);
    }

    /** The request a session file was written for (to retry it after the launcher itself was closed). */
    public static LaunchRequest readRequest(Path sessionFile) throws IOException {
        try {
            return parseRequest(Json.parseObject(Files.readString(sessionFile, StandardCharsets.UTF_8)));
        } catch (RuntimeException e) { // bad JSON, or a field of the wrong type / missing (ClassCastException, NPE...)
            throw new IOException(sessionFile + ": not a usable session file (" + e + ")", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static LaunchRequest parseRequest(Map<String, Object> o) {
        List<LaunchRequest.SessionMod> mods = new ArrayList<>();
        for (Object mo : (List<Object>) o.getOrDefault("mods", List.of())) {
            Map<String, Object> m = (Map<String, Object>) mo;
            List<LaunchRequest.Jar> jars = new ArrayList<>();
            for (Object jo : (List<Object>) m.getOrDefault("java", List.of())) {
                Map<String, Object> j = (Map<String, Object>) jo;
                jars.add(new LaunchRequest.Jar(Path.of((String) j.get("jar")), (String) j.get("sha256"), (String) j.get("pkg")));
            }
            Object ws = m.get("workshopId");
            mods.add(new LaunchRequest.SessionMod((String) m.get("id"), ws instanceof Number n ? n.longValue() : null,
                Path.of((String) m.get("dir")), jars));
        }
        Map<String, Object> in = (Map<String, Object>) o.getOrDefault("intent", Map.of("kind", "new"));
        LaunchRequest.IntentKind kind = LaunchRequest.IntentKind.valueOf(String.valueOf(in.get("kind")).toUpperCase(Locale.ROOT));
        String target = (String) switch (kind) {
            case CONTINUE -> in.get("save");
            case HOST -> in.get("server");
            case JOIN -> in.get("address");
            default -> null;
        };
        List<String> extra = new ArrayList<>();
        for (Object a : (List<Object>) o.getOrDefault("krlExtraArgs", List.of())) extra.add(String.valueOf(a));
        return new LaunchRequest(mods, new LaunchRequest.Intent(kind, target), Boolean.TRUE.equals(o.get("safeMode")),
            "game".equals(o.get("modSource")), extra, (String) o.get("krlLabel"));
    }

    /** Session ids in the folder, oldest first. */
    public static List<String> ids(Path dir) throws IOException {
        List<String> ids = new ArrayList<>();
        if (!Files.isDirectory(dir)) return ids;
        try (Stream<Path> files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(".json"))
                .map(n -> n.substring(0, n.length() - 5))
                .filter(id -> ID_PATTERN.matcher(id).matches())
                .sorted()
                .forEach(ids::add);
        }
        return ids;
    }

    /**
     * Keeps the {@code keep} newest sessions (by id, which sorts by time) and deletes the older ones' files. Files not
     * named like our ids (e.g. the agent's patch-report.json) are left alone.
     */
    public static void prune(Path dir, int keep) throws IOException {
        List<String> ids = ids(dir);
        for (int i = 0; i < ids.size() - keep; i++) {
            for (String ext : new String[] {".json", ".stage", ".result"}) Files.deleteIfExists(dir.resolve(ids.get(i) + ext));
        }
    }

    private static String orUnknown(String s) {
        return s == null || s.isBlank() ? UNKNOWN : s;
    }

    /** JSON string literal. */
    static String str(String s) {
        return Json.quote(s);
    }
}
