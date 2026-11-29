package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ModdedEnvironmentTest {
    static final Path JRE_BIN = Path.of("C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid/jre64/bin");
    static final Path AGENT = Path.of("C:/Users/A B/AppData/Local/KRLZomBud/KRLZomBud.jar");
    static final Path SESSION = Path.of("C:/Users/A B/Zomboid/KRL/sessions/s1.json");

    @Test
    void addsAgentAndSessionAndPutsJreFirstOnPath() {
        Map<String, String> base = new LinkedHashMap<>();
        base.put("Path", "C:\\jdk-21\\bin;C:\\Windows");
        base.put("SteamAppId", "108600");
        Map<String, String> env = ModdedEnvironment.build(base, JRE_BIN, AGENT, SESSION);

        assertEquals("-javaagent:\"" + AGENT + "\"", env.get("JAVA_TOOL_OPTIONS"));
        assertEquals(SESSION.toString(), env.get("KRL_SESSION"), "session in its own variable (Unicode-safe)");
        assertEquals(JRE_BIN + File.pathSeparator + "C:\\jdk-21\\bin;C:\\Windows", env.get("Path"));
        assertFalse(env.containsKey("PATH"), "existing Path key reused, no duplicate");
        assertEquals("108600", env.get("SteamAppId"), "Steam's variables are kept");
        assertEquals(4, env.size());
    }

    @Test
    void baseIsNotModified() {
        Map<String, String> base = new LinkedHashMap<>(Map.of("PATH", "x"));
        ModdedEnvironment.build(base, JRE_BIN, AGENT, SESSION);
        assertEquals(Map.of("PATH", "x"), base);
    }

    @Test
    void noPathAtAll() {
        Map<String, String> env = ModdedEnvironment.build(Map.of(), JRE_BIN, AGENT, SESSION);
        assertEquals(JRE_BIN.toString(), env.get("PATH"));
    }

    @Test
    void existingJavaToolOptionsAreKeptAfterOurs() {
        Map<String, String> env = ModdedEnvironment.build(Map.of("java_tool_options", " -Xss2m "), JRE_BIN, AGENT, SESSION);
        assertEquals("-javaagent:\"" + AGENT + "\" -Xss2m", env.get("java_tool_options"));
        assertFalse(env.containsKey("JAVA_TOOL_OPTIONS"));
    }

    @Test
    void existingKrlSessionIsReplacedNotDuplicated() {
        Map<String, String> env = ModdedEnvironment.build(Map.of("krl_session", "C:\\old.json"), JRE_BIN, AGENT, SESSION);
        assertEquals(SESSION.toString(), env.get("krl_session"));
        assertFalse(env.containsKey("KRL_SESSION"));
    }

    @Test
    void nonAsciiSessionPathIsPassedUnchanged() {
        Path session = Path.of("C:/Users/\u0422\u0435\u0441\u0442-\u6d4b\u8bd5/Zomboid/KRL/sessions/s1.json");
        Map<String, String> env = ModdedEnvironment.build(Map.of(), JRE_BIN, AGENT, session);
        assertEquals(session.toString(), env.get("KRL_SESSION"));
        assertFalse(env.get("JAVA_TOOL_OPTIONS").contains("krl.session"), env.get("JAVA_TOOL_OPTIONS"));
    }
}
