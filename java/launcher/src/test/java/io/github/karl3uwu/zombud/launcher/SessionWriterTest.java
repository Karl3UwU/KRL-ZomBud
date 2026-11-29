package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

class SessionWriterTest {
    static final Path SCHEMA = Path.of("..", "..", "schema", "session-v1.schema.json");
    static final Instant NOW = Instant.parse("2026-11-29T01:02:03.456Z");

    @TempDir
    Path tmp;

    static Set<ValidationMessage> validate(String json) throws Exception {
        JsonNode node = new ObjectMapper().readTree(json);
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(Files.readString(SCHEMA), config).validate(node);
    }

    static LaunchRequest continueRequest(Path dir) {
        return new LaunchRequest(List.of(
                new LaunchRequest.SessionMod("Lib", null, dir.resolve("Lib").resolve("42"), List.of()),
                new LaunchRequest.SessionMod("BetterFPS", 1001L, dir.resolve("FPS").resolve("42.13"),
                    List.of(new LaunchRequest.Jar(dir.resolve("fps.jar"), "ab".repeat(32), "com.example.fps")))),
            new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, "Sandbox/Riverside_1"), false, false,
            List.of(), "Sandbox/Riverside_1");
    }

    @Test
    void idSortsByTime() {
        String id = SessionWriter.newId(NOW, new Random(1));
        assertTrue(id.matches("20261129-010203456-[0-9a-f]{8}"), id);
        assertTrue(SessionWriter.newId(NOW.plusSeconds(1), new Random(1)).compareTo(id) > 0);
    }

    @Test
    void continueSessionMatchesTheSchemaAndReadsBack() throws Exception {
        Path dir = tmp.resolve("Zomboid with space").resolve("KRL").resolve("sessions");
        SessionWriter w = new SessionWriter(dir);
        LaunchRequest req = continueRequest(tmp);
        SessionWriter.Info info = w.newSession(NOW, new Random(1), "42.22.2", "3.0.0-beta3", req);
        Path file = w.write(info);

        String json = Files.readString(file);
        assertTrue(validate(json).isEmpty(), validate(json) + "\n" + json);
        JsonNode node = new ObjectMapper().readTree(json);
        assertEquals("continue", node.get("intent").get("kind").asText());
        assertEquals("Sandbox/Riverside_1", node.get("intent").get("save").asText());
        assertEquals(2, node.get("mods").size());
        assertEquals("ab".repeat(32), node.get("mods").get(1).get("java").get(0).get("sha256").asText(), "sha256");
        assertNull(node.get("modSource"), "the session decides");
        assertEquals("42.22.2", node.get("gameBuild").asText());

        assertEquals(req, SessionWriter.readRequest(file));
    }

    @Test
    void otherIntentsSafeModeAndGameList() throws Exception {
        SessionWriter w = new SessionWriter(tmp);
        LaunchRequest host = new LaunchRequest(List.of(), new LaunchRequest.Intent(LaunchRequest.IntentKind.HOST, "diddy"),
            true, false, List.of(), "host diddy");
        LaunchRequest join = new LaunchRequest(List.of(), new LaunchRequest.Intent(LaunchRequest.IntentKind.JOIN, "1.2.3.4:16261"),
            false, false, List.of("+connect", "1.2.3.4:16261"), "join");
        for (LaunchRequest r : List.of(host, join, LaunchRequest.gameList())) {
            SessionWriter.Info info = w.newSession(NOW, new Random(r.hashCode()), null, null, r);
            String json = SessionWriter.toJson(info);
            assertTrue(validate(json).isEmpty(), validate(json) + "\n" + json);
            assertEquals(r, SessionWriter.readRequest(w.write(info)));
        }
        assertTrue(SessionWriter.toJson(w.newSession(NOW, new Random(1), null, null, host)).contains("\"safeMode\": true"));
        assertTrue(SessionWriter.toJson(w.newSession(NOW, new Random(1), null, null, LaunchRequest.gameList())).contains("\"modSource\": \"game\""));
        assertTrue(SessionWriter.toJson(w.newSession(NOW, new Random(1), null, null, host)).contains("\"gameBuild\": \"unknown\""));
    }

    @Test
    void jsonStringsAreEscaped() {
        assertEquals("\"C:\\\\a \\\"b\\\"\\n\\u0001\"", SessionWriter.str("C:\\a \"b\"\n\u0001"));
    }

    @Test
    void keepsTheNewestTenSessions() throws Exception {
        SessionWriter w = new SessionWriter(tmp);
        Files.writeString(tmp.resolve("patch-report.json"), "{}"); // the agent writes it here (reportDir)
        Files.writeString(tmp.resolve("notes.txt"), "keep");
        for (int i = 0; i < 12; i++) {
            SessionWriter.Info info = w.newSession(NOW.plusSeconds(i), new Random(i), "42.22.2", "x", LaunchRequest.gameList());
            w.write(info);
            Files.writeString(info.stageFile(), "premain\n");
            Files.writeString(tmp.resolve(info.id() + ".result"), "clean 0 quit\n");
        }
        List<String> files;
        try (Stream<Path> s = Files.list(tmp)) {
            files = s.map(p -> p.getFileName().toString()).filter(n -> n.startsWith("2026")).sorted().toList();
        }
        assertEquals(30, files.size(), files.toString()); // 10 x (.json + .stage + .result)
        assertTrue(files.get(0).startsWith("20261129-010205"), "two oldest gone: " + files.get(0));
        assertTrue(Files.exists(tmp.resolve("notes.txt")));
        assertTrue(Files.exists(tmp.resolve("patch-report.json")), "not a session id: neither pruned nor counted");
    }
}
