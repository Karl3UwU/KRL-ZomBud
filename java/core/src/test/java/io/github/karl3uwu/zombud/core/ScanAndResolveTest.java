package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScanAndResolveTest {
    @TempDir
    Path tmp;

    Path user;
    Path lib;
    Map<String, InstalledMod> installed;
    final Map<String, Boolean> decisions = new HashMap<>();

    @BeforeEach
    void layout() throws Exception {
        user = tmp.resolve("Zomboid");
        lib = tmp.resolve("Steam");
        Path ws = lib.resolve("steamapps").resolve("workshop").resolve("content").resolve("108600");
        Path local = user.resolve("mods");

        // Build 42 layout: version folders + common; the build picks 42.13 (42.30 is newer than the game)
        Fixture.mod(ws.resolve("1001").resolve("mods"), "FPS", "42.13", "id=\\BetterFPS", "name=Better FPS",
            "javaJarFile=media/java/fps.jar", "javaPkgName=com.example.fps", "KRLVersionMin=3.0.0-beta1");
        Fixture.jar(ws.resolve("1001").resolve("mods").resolve("FPS").resolve("42.13").resolve("media/java/fps.jar"), "jar-fps");
        Fixture.mod(ws.resolve("1001").resolve("mods"), "FPS", "42.30", "id=BetterFPS", "name=Too new");
        Files.createDirectories(ws.resolve("1001").resolve("mods").resolve("FPS").resolve("common"));
        // requires Lib (installed) and Ghost (missing); loads after Late
        Fixture.mod(ws.resolve("1002").resolve("mods"), "Main", "42", "id=Main", "require=\\Lib,\\Ghost", "loadModAfter=Late");
        Fixture.mod(ws.resolve("1003").resolve("mods"), "Lib", "common", "id=Lib");
        Fixture.mod(ws.resolve("1004").resolve("mods"), "Late", "42", "id=Late");
        // made for ZombieBuddy
        Fixture.mod(ws.resolve("1005").resolve("mods"), "ZBMod", "42", "id=ZBMod", "javaJarFile=media/java/z.jar",
            "javaPkgName=com.example.z", "ZBVersionMin=2.4.0");
        // flat Build 41 mod, incompatible with Late
        Fixture.mod(local, "Old", null, "id=Old", "incompatible=Late");
        // local copy of Lib wins over the Workshop one
        Fixture.mod(local, "LibLocal", "42", "id=Lib", "name=Local Lib");
        // folder without mod.info is ignored
        Files.createDirectories(local.resolve("Empty"));

        installed = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", null);
    }

    Resolver resolver(String loaderVersion) {
        return new Resolver(installed, "42.22.2", loaderVersion, p -> "sha-" + p.getFileName(), decisions::get);
    }

    @Test
    void scanFindsModsAndPicksTheBuildFolder() {
        assertEquals(List.of("Lib", "Old", "BetterFPS", "Main", "Late", "ZBMod"), List.copyOf(installed.keySet()));
        InstalledMod fps = installed.get("BetterFPS");
        assertEquals("42.13", fps.buildFolder());
        assertEquals("Better FPS", fps.displayName());
        assertEquals(1001L, fps.workshopId());
        assertEquals(InstalledMod.Source.WORKSHOP, fps.source());
        assertEquals("Local Lib", installed.get("Lib").displayName());
        assertEquals(InstalledMod.Source.LOCAL, installed.get("Lib").source());
        assertNull(installed.get("Lib").workshopId());
        assertFalse(installed.get("Old").isBuild42Layout());
        assertEquals("42", installed.get("Lib").buildFolder());
    }

    @Test
    void indexCachesModInfoAcrossScans() throws Exception {
        Path cache = tmp.resolve("cache.bin");
        ModScanner.Index first = ModScanner.Index.load(cache);
        ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", first);
        assertTrue(first.misses() > 0);
        first.save(cache);

        ModScanner.Index second = ModScanner.Index.load(cache);
        Map<String, InstalledMod> again = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", second);
        assertEquals(0, second.misses());
        assertEquals(installed.keySet(), again.keySet());

        // a changed mod.info is read again
        Path late = lib.resolve("steamapps/workshop/content/108600/1004/mods/Late/42/mod.info");
        Files.writeString(late, "id=Late\nname=Renamed and longer\n");
        ModScanner.Index third = ModScanner.Index.load(cache);
        assertEquals("Renamed and longer", ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", third).get("Late").displayName());
        assertEquals(1, third.misses());

        Files.writeString(cache, "garbage");
        assertEquals(0, ModScanner.Index.load(cache).hits(), "a broken cache is just empty");
    }

    @Test
    void requirementsAreAddedAndOrdered() {
        Resolver.Resolution r = resolver("3.0.0").resolve(List.of("Main", "Late"));
        assertEquals(List.of("Lib", "Ghost", "Late", "Main"), r.entries().stream().map(Resolver.Entry::id).toList());
        assertEquals("Main", r.entry("Lib").addedFor());
        assertNull(r.entry("Late").addedFor(), "requested, not added");
        assertEquals(Resolver.Kind.MISSING_DEPENDENCY, r.entry("Ghost").problems().get(0).kind());
        assertTrue(r.entry("Ghost").problems().get(0).message().contains("Main needs Ghost"));
        assertFalse(r.launchable());
        assertEquals(List.of("Lib", "Late", "Main"), r.ids(), "only installed mods go to the game");
    }

    @Test
    void loadModBeforeAndCycles() throws Exception {
        Path local = user.resolve("mods");
        Fixture.mod(local, "First", "42", "id=First", "loadModBefore=Late");
        Fixture.mod(local, "CycA", "42", "id=CycA", "loadModAfter=CycB");
        Fixture.mod(local, "CycB", "42", "id=CycB", "loadModAfter=CycA");
        installed = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", null);
        Resolver.Resolution r = resolver("3.0.0").resolve(List.of("Late", "First", "CycA", "CycB"));
        assertEquals(List.of("First", "Late", "CycA", "CycB"), r.entries().stream().map(Resolver.Entry::id).toList());
        assertEquals(Resolver.Kind.LOAD_ORDER, r.entry("CycA").problems().get(0).kind());
        assertTrue(r.launchable(), "a loop is a warning");
    }

    @Test
    void javaJarsWithApprovals() {
        Resolver.Resolution r = resolver("3.0.0").resolve(List.of("BetterFPS"));
        Resolver.Entry e = r.entry("BetterFPS");
        assertEquals(1, e.jars().size());
        assertEquals("sha-fps.jar", e.jars().get(0).sha256());
        assertEquals("com.example.fps", e.jars().get(0).pkg());
        assertEquals(Resolver.Kind.NEEDS_APPROVAL, e.problems().get(0).kind());
        assertEquals(1, r.jarsNeedingApproval().size());

        decisions.put("sha-fps.jar", true);
        e = resolver("3.0.0").resolve(List.of("BetterFPS")).entry("BetterFPS");
        assertTrue(e.problems().isEmpty());
        assertEquals(Boolean.TRUE, e.jars().get(0).approved());

        decisions.put("sha-fps.jar", false);
        e = resolver("3.0.0").resolve(List.of("BetterFPS")).entry("BetterFPS");
        assertEquals(Resolver.Kind.BLOCKED, e.problems().get(0).kind());
        assertTrue(e.jars().isEmpty());
    }

    @Test
    void loaderVersionAndZombieBuddyMods() {
        Resolver.Entry e = resolver("2.9.0").resolve(List.of("BetterFPS")).entry("BetterFPS");
        assertEquals(Resolver.Kind.NEEDS_NEWER_LOADER, e.problems().get(0).kind());
        assertTrue(e.jars().isEmpty());

        e = resolver("3.0.0").resolve(List.of("ZBMod")).entry("ZBMod");
        assertEquals(Resolver.Kind.MADE_FOR_ZOMBIEBUDDY, e.problems().get(0).kind());
        assertEquals(Resolver.Severity.WARNING, e.worst());
        assertTrue(e.jars().isEmpty());
    }

    @Test
    void buildAndCompatibility() throws Exception {
        Resolver.Resolution r = resolver("3.0.0").resolve(List.of("Old", "Late"));
        List<Resolver.Kind> kinds = r.entry("Old").problems().stream().map(Resolver.Problem::kind).toList();
        assertTrue(kinds.contains(Resolver.Kind.INCOMPATIBLE), kinds.toString());
        assertTrue(kinds.contains(Resolver.Kind.NOT_VERIFIED_FOR_BUILD), kinds.toString());

        Fixture.mod(user.resolve("mods"), "Future", "42", "id=Future", "versionMin=43.0");
        Fixture.mod(user.resolve("mods"), "Past", "42", "id=Past", "versionMax=42.10");
        installed = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", null);
        r = resolver("3.0.0").resolve(List.of("Future", "Past", "NotThere"));
        assertEquals(Resolver.Kind.NEEDS_NEWER_GAME, r.entry("Future").problems().get(0).kind());
        assertEquals(Resolver.Kind.NOT_VERIFIED_FOR_BUILD, r.entry("Past").problems().get(0).kind());
        assertEquals(Resolver.Kind.MISSING, r.entry("NotThere").problems().get(0).kind());
    }

    @Test
    void ownAndUpstreamPackagesAreNeverLoaded() throws Exception {
        Path local = user.resolve("mods");
        Fixture.mod(local, "KRL", "42", "id=KRLZomBud", "javaJarFile=../libs/KRLZomBud.jar", "javaPkgName=io.github.karl3uwu.zombud");
        Fixture.mod(local, "ZB", "42", "id=ZombieBuddy", "javaJarFile=../libs/ZombieBuddy.jar", "javaPkgName=me.zed_0xff.zombie_buddy", "KRLVersionMin=0");
        installed = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", null);
        Resolver.Resolution r = resolver("3.0.0").resolve(List.of("KRLZomBud", "ZombieBuddy"));
        assertTrue(r.entry("KRLZomBud").problems().isEmpty());
        assertTrue(r.entry("KRLZomBud").jars().isEmpty());
        assertEquals(Resolver.Kind.MADE_FOR_ZOMBIEBUDDY, r.entry("ZombieBuddy").problems().get(0).kind());
        // a warning, not an error: Karl3 keeps it enabled for playing with ZombieBuddy
        assertEquals(Resolver.Severity.WARNING, r.entry("ZombieBuddy").problems().get(0).severity());
        assertTrue(r.launchable());
    }

    @Test
    void subpackageOfOwnPackageIsARealMod() throws Exception {
        // KRL DevTools lives in io.github.karl3uwu.zombud.devtools: it must get its Java part like any mod
        // (in game 2026-11-29 the launcher left its jar out of the session).
        Path local = user.resolve("mods");
        Path dir = Fixture.mod(local, "KRLDevTools", "42", "id=KRLDevTools", "javaJarFile=media/java/KRLDevTools.jar",
            "javaPkgName=io.github.karl3uwu.zombud.devtools", "KRLVersionMin=0.1.0-alpha");
        Fixture.jar(dir.resolve("media/java/KRLDevTools.jar"), "devtools");
        installed = ModScanner.scan(ModScanner.roots(user, List.of(lib)), "42.22.2", null);
        Resolver.Entry e = resolver("3.0.0").resolve(List.of("KRLDevTools")).entry("KRLDevTools");
        assertEquals(1, e.jars().size());
        assertEquals("io.github.karl3uwu.zombud.devtools", e.jars().get(0).pkg());
    }

    @Test
    void approvalsFileKeepsOtherEntries() throws Exception {
        Path f = Fixture.write(tmp.resolve(".krl_zombud").resolve("mod_approvals.json"),
            "{\"formatVersion\": 2, \"mods\": [{\"id\": \"A\", \"workshop_id\": 1, \"jar_hash\": \"AAAA\", \"decision\": true, \"author_id\": 76561198043849998}], \"extra\": 1}");
        Approvals a = Approvals.load(f);
        assertEquals(Boolean.TRUE, a.decision("aaaa"));
        assertNull(a.decision("bbbb"));
        a.decide("B", null, "BBBB", false);
        a.save();
        Approvals again = Approvals.load(f);
        assertEquals(Boolean.FALSE, again.decision("bbbb"));
        assertEquals(Boolean.TRUE, again.decision("AAAA"));
        String text = Files.readString(f);
        assertTrue(text.contains("76561198043849998") && text.contains("\"extra\": 1"), text);

        Fixture.write(f, "{ not json");
        assertThrows(java.io.IOException.class, () -> Approvals.load(f));
        assertNull(Approvals.load(tmp.resolve("none.json")).decision("x"));
    }
}
