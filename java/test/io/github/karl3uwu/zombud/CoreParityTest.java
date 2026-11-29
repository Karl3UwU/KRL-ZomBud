package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import io.github.karl3uwu.zombud.core.Approvals;
import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModInfo;
import io.github.karl3uwu.zombud.core.ModScanner;

/**
 * krl-core owns mod.info parsing and the approvals file format; the agent's {@link JavaModInfo} and
 * {@link ModApprovalsStore} are adapters over it. The same fixtures through core and through the agent must agree.
 */
class CoreParityTest {
    private static final String V = "0.1.0-alpha";

    @TempDir
    Path tmp;

    @BeforeEach
    @AfterEach
    void reset() {
        JavaModInfo.resetMadeForZombieBuddy();
        LoaderContext.reset();
    }

    // ---- mod.info --------------------------------------------------------------------------------------------

    private record Fixture(String name, byte[] bytes, List<String> jars) {
        static Fixture utf8(String name, String text, String... jars) {
            return new Fixture(name, text.getBytes(StandardCharsets.UTF_8), List.of(jars));
        }
    }

    private static final List<Fixture> SINGLE_FOLDER = List.of(
        Fixture.utf8("spaces around =", "id=A\n javaJarFile = a.jar \njavaPkgName =  a.pkg\nKRLVersionMin = 0.0.1\nname = Spaced\n", "a.jar"),
        Fixture.utf8("BOM and CRLF", "\uFEFFjavaJarFile=a.jar\r\njavaPkgName=a.pkg\r\nname=Caf\u00e9\r\n", "a.jar"),
        new Fixture("cp1252", "javaJarFile=a.jar\njavaPkgName=a.pkg\nname=Caf\u00e9\n".getBytes(Charset.forName("windows-1252")), List.of("a.jar")),
        Fixture.utf8("ZB-Preload marks ZombieBuddy", "javaJarFile=a.jar\njavaPkgName=a.pkg\nZB-Preload=true\n", "a.jar"),
        Fixture.utf8("ZBVersionMin marks ZombieBuddy", "javaJarFile=a.jar\njavaPkgName=a.pkg\nZBVersionMin=2.4.0\n", "a.jar"),
        Fixture.utf8("KRL key beats ZB key", "javaJarFile=a.jar\njavaPkgName=a.pkg\nZBVersionMin=2.4.0\nKRLVersionMin=0.0.1\n", "a.jar"),
        Fixture.utf8("require= with ;", "javaJarFile=a.jar\njavaPkgName=a.pkg\nrequire=\\Other;\\ZombieBuddy\n", "a.jar"),
        Fixture.utf8("require= with ,", "javaJarFile=a.jar\njavaPkgName=a.pkg\nrequire=\\Other, \\ZombieBuddy\n", "a.jar"),
        Fixture.utf8("client and server jars", """
            javaPkgName=a.pkg
            javaJarFile1=media/java/server/s.jar
            javaJarFile2=media/java/client/c.jar
            """, "media/java/server/s.jar", "media/java/client/c.jar"),
        Fixture.utf8("server only", "javaPkgName=a.pkg\njavaJarFile=media/java/server/s.jar\n", "media/java/server/s.jar"),
        Fixture.utf8("javaPreload", "javaJarFile=a.jar\njavaPkgName=a.pkg\njavaPreload = TRUE\n", "a.jar"),
        Fixture.utf8("version ranges", """
            javaPkgName=a.pkg
            javaJarFile1=new.jar
            KRLVersionMin1=9.0.0
            javaJarFile2=old.jar
            KRLVersionMax2=0.1.0
            """, "new.jar", "old.jar"),
        Fixture.utf8("not a jar, duplicate keys", "javaJarFile=a.txt\njavaJarFile1=b.jar\njavaJarFile1=c.jar\njavaPkgName=a\njavaPkgName=b\n", "b.jar", "c.jar"),
        Fixture.utf8("no javaPkgName", "javaJarFile=a.jar\n", "a.jar"),
        Fixture.utf8("jar missing on disk", "javaJarFile=a.jar\njavaPkgName=a.pkg\n")
    );

    @Test
    void singleFolder_coreAndAgentAgree() throws Exception {
        int i = 0;
        for (Fixture f : SINGLE_FOLDER) {
            Path dir = Files.createDirectories(tmp.resolve("m" + i++));
            Files.write(dir.resolve("mod.info"), f.bytes());
            for (String jar : f.jars()) {
                Path p = dir.resolve(jar);
                Files.createDirectories(p.getParent());
                Files.write(p, new byte[] {1});
            }
            ModInfo core = ModInfo.parse(ModInfo.decode(f.bytes()));
            for (boolean server : new boolean[] {false, true}) {
                ModInfo.JarEntry jar = core.madeForZombieBuddy() || core.javaPkgName() == null ? null : core.jarFor(V, server);
                Path expected = jar == null ? null : ModScanner.resolveJar(dir, null, jar.path());
                if (expected != null && !Files.isRegularFile(expected)) expected = null;
                JavaModInfo agent = JavaModInfo.resolveForTool(dir, null, V, server);
                String what = f.name() + (server ? " (server)" : " (client)");
                assertEquals(expected, agent == null ? null : agent.jarPath(), what + ": jar");
                if (agent != null) {
                    assertEquals(core.javaPkgName(), agent.javaPkgName(), what + ": javaPkgName");
                    assertEquals(core.javaPreload(), agent.javaPreload(), what + ": javaPreload");
                    assertEquals(core.name(), agent.displayName(), what + ": name");
                    assertEquals(jar.krlMin(), agent.krlVersionMin(), what + ": KRLVersionMin");
                    assertEquals(jar.krlMax(), agent.krlVersionMax(), what + ": KRLVersionMax");
                }
            }
            assertEquals(core.madeForZombieBuddy(), JavaModInfo.isMadeForZombieBuddy(dir.resolve("mod.info")), f.name() + ": made for ZB");
            assertEquals(core.javaPkgName(), JavaModInfo.javaPkgNameFrom(dir.resolve("mod.info")), f.name() + ": pkg");
        }
    }

    @Test
    void fixturesSayWhatTheyShould() {
        ModInfo spaced = ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(0).bytes()));
        assertEquals("a.jar", spaced.jarFor(V).path());
        assertEquals("a.pkg", spaced.javaPkgName());
        assertEquals("Caf\u00e9", ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(1).bytes())).name());
        assertEquals("Caf\u00e9", ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(2).bytes())).name());
        assertTrue(ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(3).bytes())).madeForZombieBuddy());
        assertTrue(ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(6).bytes())).madeForZombieBuddy());
        ModInfo sides = ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(8).bytes()));
        assertEquals("media/java/client/c.jar", sides.jarFor(V, false).path());
        assertEquals("media/java/server/s.jar", sides.jarFor(V, true).path());
        assertTrue(ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(10).bytes())).javaPreload());
        assertEquals(3, ModInfo.parse(ModInfo.decode(SINGLE_FOLDER.get(12).bytes())).problems().size());
    }

    /** Build 42 layouts: which mod.info applies and where the jar is (version folder first, then common). */
    @Test
    void build42Layouts_coreAndAgentAgree() throws Exception {
        record Layout(String name, String versionInfo, String commonInfo, List<String> versionFiles, List<String> commonFiles,
                      String expectJarIn) {}
        String java = "javaPkgName=a.pkg\njavaJarFile=media/java/x.jar\n";
        List<Layout> layouts = List.of(
            new Layout("both here, version wins", "id=M\n" + java, "id=M\njavaPkgName=c.pkg\njavaJarFile=media/java/c.jar\n",
                List.of("media/java/x.jar"), List.of("media/java/c.jar"), "version"),
            new Layout("version mod.info, jar in common", "id=M\n" + java, "id=M\njavaPkgName=c.pkg\njavaJarFile=media/java/c.jar\n",
                List.of(), List.of("media/java/x.jar", "media/java/c.jar"), "common"),
            new Layout("common mod.info only, jar in version folder", null, "id=M\n" + java,
                List.of("media/java/x.jar"), List.of(), "version"),
            new Layout("common only", null, "id=M\n" + java, List.of(), List.of("media/java/x.jar"), "common"),
            new Layout("version mod.info without Java, common with", "id=M\n", "id=M\n" + java,
                List.of("media/java/x.jar"), List.of(), null),
            new Layout("version mod.info without id falls back to common", "name=x\n" + java, "id=M\njavaPkgName=c.pkg\njavaJarFile=media/java/c.jar\n",
                List.of("media/java/x.jar", "media/java/c.jar"), List.of(), "version")
        );
        int i = 0;
        for (Layout l : layouts) {
            Path folder = tmp.resolve("b42-" + i++);
            Path version = folder.resolve("42.13"), common = folder.resolve("common");
            Files.createDirectories(version);
            Files.createDirectories(common);
            if (l.versionInfo() != null) Files.writeString(version.resolve("mod.info"), l.versionInfo());
            if (l.commonInfo() != null) Files.writeString(common.resolve("mod.info"), l.commonInfo());
            for (String f : l.versionFiles()) touch(version.resolve(f));
            for (String f : l.commonFiles()) touch(common.resolve(f));

            InstalledMod m = ModScanner.describe(folder, InstalledMod.Source.LOCAL, "42.13", null);
            assertNotNull(m, l.name());
            ModInfo.JarEntry jar = m.info().jarFor(V, false);
            Path coreJar = jar == null ? null : m.jarPath(jar);
            JavaModInfo agent = JavaModInfo.resolveForTool(version, common, V, false);
            assertEquals(coreJar, agent == null ? null : agent.jarPath(), l.name());
            if (l.expectJarIn() == null) {
                assertNull(agent, l.name());
            } else {
                assertNotNull(agent, l.name());
                assertTrue(agent.jarPath().startsWith(l.expectJarIn().equals("version") ? version : common), l.name());
                assertEquals(m.info().javaPkgName(), agent.javaPkgName(), l.name());
            }
        }
    }

    private static void touch(Path p) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[] {1});
    }

    // ---- mod_approvals.json ----------------------------------------------------------------------------------

    private static final String H1 = "ab".repeat(32), H2 = "cd".repeat(32), H3 = "ef".repeat(32), H4 = "12".repeat(32);

    private static final String MIXED = """
        {
          "formatVersion": 2,
          "note": "kept",
          "mods": [
            {"id": "A", "jar_hash": "%s", "decision": true, "comment": "from a newer version", "workshop_id": 3709229404},
            {"id": "B", "jar_hash": "%s", "time": "2026-11-29T00:00:00Z"},
            {"id": "C", "jar_hash": "%s", "decision": true, "load_as_unsigned": true, "author_id": 76561198043849998},
            {"id": "D", "jar_hash": "%s", "decision": false},
            "an item that isn't an object"
          ]
        }
        """.formatted(H1.toUpperCase(), H2, H3, H4);

    @Test
    void approvals_coreAndAgentAgreeOnDecisions() throws Exception {
        Approvals core = Approvals.parse(null, MIXED);
        ModApprovalsStore.FileData agent = ModApprovalsStore.parse(null, MIXED);
        JarDecisionTable table = ModApprovals.buildJarDecisionTable(agent.mods);
        for (String h : List.of(H1, H2, H3, H4, "00".repeat(32))) {
            for (String asked : List.of(h, h.toUpperCase())) {
                assertEquals(core.decision(asked), table.get(asked), asked);
                assertEquals(core.loadAsUnsigned(asked), table.isLoadAsUnsigned(asked), asked);
            }
        }
        assertEquals(Boolean.TRUE, table.get(H1), "mixed-case hash in the file");
        assertNull(table.get(H2), "no decision: undecided, not denied");
        assertFalse(table.contains(H2));
        assertNull(agent.mods.get(1).decision);
        assertTrue(table.isLoadAsUnsigned(H3));
        assertEquals(Boolean.FALSE, table.get(H4));
        assertEquals(4, agent.mods.size(), "the non-object item is not an entry");
        assertEquals(H1, agent.mods.get(0).jarHash, "hash in lower case");
    }

    @Test
    void approvals_agentRoundTripKeepsWhatItDoesNotKnow() throws Exception {
        ModApprovalsStore.FileData agent = ModApprovalsStore.parse(null, MIXED);
        String out = ModApprovalsStore.toJson(agent);
        assertTrue(out.contains("\"note\": \"kept\""), out);
        assertTrue(out.contains("\"comment\": \"from a newer version\""), out);
        assertTrue(out.contains("\"an item that isn't an object\""), out);
        assertTrue(out.contains("\"load_as_unsigned\": true"), out);
        assertTrue(out.contains("\"author_id\": 76561198043849998"), out);
        assertTrue(out.contains("\"workshop_id\": 3709229404"), out);
        assertTrue(out.contains(H1) && !out.contains(H1.toUpperCase()), "hash written in lower case");
        assertEquals(3, out.split("\"decision\"", -1).length - 1, "the undecided entry stays without a decision");

        // and again through core: same decisions
        Approvals back = Approvals.parse(null, out);
        assertNull(back.decision(H2));
        assertTrue(back.loadAsUnsigned(H3));
        assertEquals("kept", ((java.util.Map<?, ?>) io.github.karl3uwu.zombud.core.Json.parseObject(out)).get("note"));
    }

    @Test
    void approvals_storeDecisionOnUndecidedEntry_keepsItsUnknownKeys() throws Exception {
        LoaderContext lc = LoaderContext.current();
        ModApprovalsStore.FileData agent = ModApprovalsStore.parse(null, MIXED);
        lc.storedEntries = new java.util.ArrayList<>(agent.mods);
        ModApprovals.storeDecision(H1.toUpperCase(), false, "A", null, null);
        ModApprovals.storeDecision(H3, true, "C", null, null); // a plain allow clears the load-as-unsigned mark
        assertEquals(4, lc.storedEntries.size(), "matched case-insensitively, no new entry");
        agent.mods = lc.storedEntries;
        Approvals back = Approvals.parse(null, ModApprovalsStore.toJson(agent));
        assertEquals(Boolean.FALSE, back.decision(H1));
        assertFalse(back.loadAsUnsigned(H3));
        assertEquals("from a newer version", back.entries().get(0).extra().get("comment"));
        assertNotNull(back.entries().get(0).time, "a decision gets a time");
    }

    @Test
    void approvals_filesWrittenByBothOldSidesLoad() throws Exception {
        // old agent (Gson): every field, decision always present, no nulls
        String gson = """
            {
              "formatVersion": 2,
              "mods": [
                {
                  "id": "TestMod1",
                  "workshop_id": 3709229404,
                  "jar_hash": "c180d888eac78369a58dd266e98095ca7e86e16533294ee43ec750e729827064",
                  "decision": true,
                  "author_id": 76561198043849998
                },
                {"id": "", "jar_hash": "%s", "decision": false}
              ]
            }""".formatted(H2);
        ModApprovalsStore.FileData a = ModApprovalsStore.parse(null, gson);
        assertEquals(76561198043849998L, a.mods.get(0).authorId.value());
        assertEquals(3709229404L, a.mods.get(0).workshopId.value());
        assertEquals(Boolean.FALSE, a.mods.get(1).decision);
        assertEquals(gson.replaceAll("\\s", ""), ModApprovalsStore.toJson(a).replaceAll("\\s", ""), "written back unchanged");

        // old launcher (core Approvals.decide)
        Approvals launcher = Approvals.parse(null, null);
        launcher.decide("L", 42L, H4.toUpperCase(), true);
        ModApprovalsStore.FileData b = ModApprovalsStore.parse(null, launcher.toJson());
        assertEquals(Boolean.TRUE, ModApprovals.buildJarDecisionTable(b.mods).get(H4));
        assertEquals(42L, b.mods.get(0).workshopId.value());
    }

    @Test
    void approvals_saveAndLoadOnDisk() throws Exception {
        try (MockedStatic<Agent> agent = mockStatic(Agent.class, CALLS_REAL_METHODS)) {
            agent.when(Agent::configDir).thenReturn(tmp);
            Path file = tmp.resolve(ModApprovalsStore.JSON_FILE_NAME);
            Files.writeString(file, MIXED);

            ModApprovalsStore.FileData loaded = ModApprovalsStore.load();
            assertEquals(4, loaded.mods.size());
            // what ModListLoader does: a new FileData with the same entries plus a new one
            ModApprovalsStore.FileData toSave = new ModApprovalsStore.FileData();
            toSave.mods = new java.util.ArrayList<>(loaded.mods);
            toSave.mods.add(new ModApprovalsStore.ModEntry("E", null, "99".repeat(32), true, null, null));
            ModApprovalsStore.save(toSave);
            String out = Files.readString(file);
            assertTrue(out.contains("\"note\": \"kept\"") && out.contains("from a newer version") && out.contains("isn't an object"), out);
            assertEquals(Boolean.TRUE, Approvals.load(file).decision("99".repeat(32)));

            // an unreadable file is moved aside, not silently replaced
            Files.writeString(file, "{ not json");
            ModApprovalsStore.FileData broken = ModApprovalsStore.load();
            assertTrue(broken.mods.isEmpty());
            broken.mods.add(new ModApprovalsStore.ModEntry("F", null, H1, false, null, null));
            ModApprovalsStore.save(broken);
            assertEquals("{ not json", Files.readString(tmp.resolve(ModApprovalsStore.JSON_FILE_NAME + ".bak")));
            assertEquals(Boolean.FALSE, Approvals.load(file).decision(H1));
        }
    }
}
