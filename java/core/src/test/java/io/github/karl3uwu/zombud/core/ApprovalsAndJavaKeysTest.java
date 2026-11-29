package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Java keys of mod.info that the agent relies on, and the approvals file format both sides share. */
class ApprovalsAndJavaKeysTest {
    @TempDir
    Path tmp;

    @Test
    void javaKeys() {
        ModInfo i = ModInfo.parse("""
            javaJarFile = media/java/client/c.jar
            javaJarFile1=media/java/server/s.jar
            javaJarFile2=media\\java\\server\\w.jar
            javaPkgName = a.pkg
            javaPreload=true
            """);
        assertEquals("a.pkg", i.javaPkgName());
        assertTrue(i.javaPreload());
        assertEquals(ModInfo.Side.CLIENT, i.jars().get(0).side());
        assertEquals(ModInfo.Side.SERVER, i.jars().get(2).side(), "backslashes count too");
        assertEquals("media/java/client/c.jar", i.jarFor("0.1.0", false).path());
        assertEquals("media/java/server/s.jar", i.jarFor("0.1.0", true).path());
        assertEquals("media/java/client/c.jar", i.jarFor("0.1.0").path(), "either side");
        assertTrue(i.hasJarFor(true) && i.hasJarFor(false));
        assertFalse(ModInfo.parse("javaJarFile=media/java/server/s.jar\n").hasJarFor(false));
        assertFalse(ModInfo.parse("javaJarFile=a.jar\njavaPreload=yes\n").javaPreload());
    }

    @Test
    void zombieBuddyMarkers() {
        assertTrue(ModInfo.parse("javaJarFile=a.jar\nZB-Preload=true\n").madeForZombieBuddy());
        assertTrue(ModInfo.parse("javaJarFile=a.jar\nrequire=\\A;\\ZombieBuddy\n").madeForZombieBuddy());
        assertFalse(ModInfo.parse("javaJarFile=a.jar\nZB-Preload=true\nKRLVersionMax=\n").madeForZombieBuddy(),
            "any KRLVersionMin/Max key means it was ported");
        assertFalse(ModInfo.parse("javaJarFile=a.jar\nKRLVersionMin=1.0\n").zombieBuddyKeys());
        assertTrue(ModInfo.parse("KRLVersionMin=1.0\n").krlKeys());
    }

    @Test
    void problemsAreReported() {
        ModInfo i = ModInfo.parse("javaJarFile=a.zip\njavaJarFile=b.jar\njavaJarFile=c.jar\nKRLVersionMin3=1.0\njavaPkgName=x\njavaPkgName=y\n");
        assertEquals(List.of("b.jar"), i.jars().stream().map(ModInfo.JarEntry::path).toList());
        assertEquals(4, i.problems().size(), i.problems().toString());
        assertTrue(ModInfo.parse("javaJarFile=a.jar\njavaPkgName=x\n").problems().isEmpty());
    }

    @Test
    void decodeBomAndCp1252() {
        assertEquals("x.jar", ModInfo.parse(ModInfo.decode("﻿javaJarFile=x.jar".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .jars().get(0).path());
        assertEquals("Café", ModInfo.parse(ModInfo.decode("name=Café".getBytes(Charset.forName("windows-1252")))).name());
    }

    @Test
    void chooseModInfoAndResolveJar() throws Exception {
        Path v = Files.createDirectories(tmp.resolve("42")), c = Files.createDirectories(tmp.resolve("common"));
        Files.writeString(c.resolve("mod.info"), "id=M\njavaJarFile=x.jar\n");
        assertEquals(c.resolve("mod.info"), ModScanner.chooseModInfo(v, c, null).file());
        Files.writeString(v.resolve("mod.info"), "name=no id\n");
        assertEquals(c.resolve("mod.info"), ModScanner.chooseModInfo(v, c, null).file(), "no id: common's");
        Files.writeString(v.resolve("mod.info"), "id=M\n");
        assertEquals(v.resolve("mod.info"), ModScanner.chooseModInfo(v, c, null).file(), "version folder first");
        assertEquals(v.resolve("mod.info"), ModScanner.chooseModInfo(v, null, null).file());
        Files.delete(c.resolve("mod.info"));
        Files.writeString(v.resolve("mod.info"), "name=no id\n");
        assertEquals(v.resolve("mod.info"), ModScanner.chooseModInfo(v, c, null).file(), "no id anywhere: the first that exists");
        assertNull(ModScanner.chooseModInfo(c, null, null));

        assertEquals(v.resolve("x.jar"), ModScanner.resolveJar(v, c, "x.jar"), "missing: the version folder path");
        Files.write(c.resolve("x.jar"), new byte[] {1});
        assertEquals(c.resolve("x.jar"), ModScanner.resolveJar(v, c, "x.jar"));
        Files.write(v.resolve("x.jar"), new byte[] {1});
        assertEquals(v.resolve("x.jar"), ModScanner.resolveJar(v, c, "x.jar"));
    }

    private static final String A = "ab".repeat(32), B = "cd".repeat(32);

    @Test
    void approvalsKeepUnknownsAndReadMissingDecisionAsUndecided() throws Exception {
        String json = """
            {"formatVersion": 2, "extra": [1, 2], "mods": [
              {"jar_hash": "%s", "decision": false, "x-future": {"k": "v"}},
              {"jar_hash": "%s", "decision": true, "load_as_unsigned": true, "author_id": 76561198043849998, "time": "t"},
              {"jar_hash": "%s"},
              7
            ]}""".formatted(A.toUpperCase(), B, A);
        Approvals a = Approvals.parse(null, json);
        assertEquals(Boolean.FALSE, a.decision(A), "an entry without a decision doesn't override the earlier one");
        assertEquals(Boolean.FALSE, a.decision(A.toUpperCase()));
        assertTrue(a.loadAsUnsigned(B));
        assertEquals(4, a.entries().size());
        assertTrue(a.entries().get(3).isOpaque());
        assertEquals(Map.of("k", "v"), a.entries().get(0).extra().get("x-future"));

        Map<String, Object> out = Json.parseObject(a.toJson());
        assertEquals(List.of(1L, 2L), out.get("extra"));
        List<?> mods = (List<?>) out.get("mods");
        assertEquals(A, ((Map<?, ?>) mods.get(0)).get("jar_hash"), "lower case on write");
        assertEquals(Map.of("k", "v"), ((Map<?, ?>) mods.get(0)).get("x-future"));
        assertEquals(76561198043849998L, ((Map<?, ?>) mods.get(1)).get("author_id"));
        assertFalse(((Map<?, ?>) mods.get(2)).containsKey("decision"));
        assertEquals(7L, mods.get(3));
    }

    @Test
    void decideUpdatesInPlaceAndClearsTheUnsignedMark() throws Exception {
        String json = """
            {"formatVersion": 2, "mods": [
              {"id": "old", "jar_hash": "%s", "decision": true},
              {"id": "B", "jar_hash": "%s", "decision": true, "load_as_unsigned": true, "note": "kept", "author_id": 5}
            ]}""".formatted(B, B.toUpperCase());
        Approvals a = Approvals.parse(null, json);
        a.decide(null, null, B, true);
        assertEquals(1, a.entries().size(), "earlier entries for the hash dropped");
        assertFalse(a.loadAsUnsigned(B), "a normal decision is not a load-as-unsigned");
        Map<?, ?> e = (Map<?, ?>) ((List<?>) Json.parseObject(a.toJson()).get("mods")).get(0);
        assertEquals("kept", e.get("note"));
        assertEquals(5L, e.get("author_id"));
        assertEquals("B", e.get("id"));
        assertNotNull(e.get("time"));
        assertFalse(e.containsKey("load_as_unsigned"));
    }

    @Test
    void approvalsFileVersionAndBlankFiles() throws Exception {
        assertNull(Approvals.parse(null, "").decision(A));
        assertEquals(Boolean.TRUE, Approvals.parse(null, "{\"mods\":[{\"jar_hash\":\"" + A + "\",\"decision\":true}]}").decision(A),
            "missing formatVersion reads as 2");
        assertThrows(java.io.IOException.class, () -> Approvals.parse(null, "{\"formatVersion\":3,\"mods\":[]}"));
        Path f = tmp.resolve("a.json");
        Approvals a = Approvals.load(f);
        a.decide("M", 1L, A, true);
        a.save();
        assertEquals(Boolean.TRUE, Approvals.load(f).decision(A));
        assertTrue(Files.readString(f).contains("\"formatVersion\": 2"));
    }
}
