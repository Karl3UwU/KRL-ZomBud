package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModScanner;
import io.github.karl3uwu.zombud.core.Resolver;

/** Saves, hosted servers, latestSave.ini, default.txt and building a launch from a save (fixture folders, E4 shapes). */
class DiscoveryTest {
    @TempDir
    Path tmp;

    Path user;

    static Path write(Path f, String text) throws Exception {
        Files.createDirectories(f.getParent());
        Files.writeString(f, text, StandardCharsets.UTF_8);
        return f;
    }

    static void age(Path p, String when) throws Exception {
        Files.setLastModifiedTime(p, FileTime.from(Instant.parse(when)));
    }

    @BeforeEach
    void layout() throws Exception {
        user = tmp.resolve("Zomboid");
        Path riverside = user.resolve("Saves/Sandbox/Riverside_1");
        write(riverside.resolve("mods.txt"), "VERSION = 1,\nmods\n{\n    mod = \\Lib,\n    mod = BetterFPS,\n}\nmaps\n{\n}\n");
        write(riverside.resolve("thumb.png"), "png");
        Path apo = user.resolve("Saves/Apocalypse/2026-11-27_19-43-52");
        write(apo.resolve("map_ver.bin"), "x"); // no mods.txt
        write(user.resolve("Saves/Multiplayer/diddyServer/map_ver.bin"), "x");
        write(user.resolve("Saves/Multiplayer/diddyServer_player/x.bin"), "x");
        age(riverside.resolve("mods.txt"), "2026-11-28T10:00:00Z");
        age(riverside.resolve("thumb.png"), "2026-11-28T10:00:00Z");
        age(riverside, "2026-11-28T10:00:00Z");
        age(apo.resolve("map_ver.bin"), "2026-11-27T20:00:00Z");
        age(apo, "2026-11-27T20:00:00Z");

        write(user.resolve("Server/diddyServer.ini"), "Mods=\\Lib;\\BetterFPS\nWorkshopItems=1001\nMap=Muldraugh, KY\n");
        write(user.resolve("Server/diddyServer_SandboxVars.lua"), "SandboxVars = {}");
        write(user.resolve("Server/brother.ini"), "Mods=\nWorkshopItems=\n");
        write(user.resolve("latestSave.ini"), "Riverside_1\nSandbox\n");
        write(user.resolve("mods/default.txt"), "VERSION = 1,\nmods\n{\n    mod = \\Lib,\n}\n");
    }

    @Test
    void savesAreFoundNewestFirstWithTheirModLists() {
        Discovery.Result r = Discovery.scan(user);
        assertEquals(List.of("Sandbox/Riverside_1", "Apocalypse/2026-11-27_19-43-52"), r.saves().stream().map(Discovery.Save::key).toList(),
            "Multiplayer worlds are not singleplayer saves");
        Discovery.Save s = r.saves().get(0);
        assertEquals(List.of("Lib", "BetterFPS"), s.mods());
        assertNotNull(s.thumb());
        assertEquals(Instant.parse("2026-11-28T10:00:00Z"), s.lastPlayed());
        assertNull(r.saves().get(1).mods(), "no mods.txt");
        assertEquals("Sandbox/Riverside_1", r.latestSave());
        assertEquals(List.of("Lib"), r.defaultMods());
    }

    @Test
    void hostedServers() {
        Discovery.Result r = Discovery.scan(user);
        assertEquals(List.of("diddyServer", "brother"), r.servers().stream().map(Discovery.HostedServer::name).toList(),
            "played first; the SandboxVars file is not a server");
        assertNotNull(r.server("diddyServer").lastPlayed());
        assertNull(r.server("brother").lastPlayed(), "never hosted");
        assertEquals(List.of("Lib", "BetterFPS"), r.server("diddyServer").config().mods());
    }

    @Test
    void emptyOrMissingUserFolder() {
        Discovery.Result r = Discovery.scan(tmp.resolve("nothing"));
        assertTrue(r.saves().isEmpty() && r.servers().isEmpty() && r.defaultMods().isEmpty());
        assertNull(r.latestSave());
        assertTrue(r.presets().presets().isEmpty() && r.presets().favorites().isEmpty());
    }

    @Test
    void presetsAndFavoritesFromTheGamesModsScreen() throws Exception {
        write(user.resolve("Lua/pz_modlist_settings.cfg"), "!fav!:\\Lib;\nMy Pack:\\Lib;BetterFPS;\n");
        Discovery.Result r = Discovery.scan(user);
        assertEquals(List.of("Lib", "BetterFPS"), r.presets().preset("My Pack").mods());
        assertEquals(java.util.Set.of("Lib"), r.presets().favorites());
    }

    @Test
    void descriptionTagsBecomeLineBreaks() {
        assertEquals("First &amp; best.<br>Second line.",
            ModDetailPanel.descriptionHtml("First & best.<LINE>Second line.<RGB:1,0,0>"));
        assertEquals("a<br><br>b", ModDetailPanel.descriptionHtml("<LINE>a<LINE><LINE><LINE><LINE>b<LINE>"),
            "no blank runs, no breaks at the ends");
        assertEquals("x &lt; y", ModDetailPanel.descriptionHtml("x < y"), "a lone < is text");
        assertNull(ModDetailPanel.descriptionHtml(null));
    }

    @Test
    void continueBuildsASessionRequestFromTheSave() throws Exception {
        Path ws = tmp.resolve("Steam/steamapps/workshop/content/108600");
        write(ws.resolve("1001/mods/FPS/42/mod.info"), "id=BetterFPS\nname=Better FPS\nrequire=\\Lib\njavaJarFile=media/java/fps.jar\njavaPkgName=com.example.fps\n");
        write(ws.resolve("1001/mods/FPS/42/media/java/fps.jar"), "jar bytes");
        write(user.resolve("mods/Lib/common/mod.info"), "id=Lib\n");
        Map<String, InstalledMod> installed = ModScanner.scan(ModScanner.roots(user, List.of(tmp.resolve("Steam"))), "42.22.2", null);
        Path approvals = tmp.resolve(".krl_zombud/mod_approvals.json");
        ModCatalog catalog = ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "3.0.0", installed, approvals);

        Discovery.Save save = Discovery.scan(user).save("Sandbox/Riverside_1");
        Resolver.Resolution r = catalog.resolve(save.mods());
        assertEquals(List.of("Lib", "BetterFPS"), r.ids());
        assertEquals(1, r.jarsNeedingApproval().size());
        String sha = catalog.sha256(ws.resolve("1001/mods/FPS/42/media/java/fps.jar"));
        assertEquals(64, sha.length());

        // before approval the jar is left out of the session
        LaunchRequest pending = ModCatalog.request(r, new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, save.key()), save.key(), List.of());
        assertTrue(pending.mods().get(1).jars().isEmpty());

        catalog.decide(r, r.jarsNeedingApproval(), true);
        assertTrue(Files.readString(approvals).contains(sha));
        r = catalog.resolve(save.mods());
        LaunchRequest req = ModCatalog.request(r, new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, save.key()), save.key(), List.of());
        assertEquals(List.of("Lib", "BetterFPS"), req.ids());
        assertEquals(1001L, req.mods().get(1).workshopId());
        assertEquals(sha, req.mods().get(1).jars().get(0).sha256());
        assertEquals("com.example.fps", req.mods().get(1).jars().get(0).pkg());
        assertTrue(req.mods().get(1).dir().endsWith(Path.of("FPS", "42")));
        assertTrue(Files.readString(tmp.resolve("KRL/cache/sha256.txt")).contains(sha), "hash cached on disk");
    }

    @Test
    void modSets() throws Exception {
        ModCatalog catalog = ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "3.0.0", Map.of(), tmp.resolve("a.json"));
        catalog.saveModSet("My set: v2", List.of("A", "B"));
        catalog.saveModSet(ModCatalog.LAST_SET, List.of("C"));
        assertEquals(List.of("My set_ v2"), catalog.modSets(), "safe name, last-used set hidden");
        assertEquals(List.of("A", "B"), catalog.loadModSet("My set: v2"));
        assertEquals(List.of("C"), catalog.loadModSet(ModCatalog.LAST_SET));
        assertNull(catalog.loadModSet("nope"));
        assertEquals("_.hidden", ModCatalog.safeName(".hidden"));
    }

    @Test
    void unreadableApprovalsFileIsReportedNotOverwritten() throws Exception {
        Path approvals = write(tmp.resolve(".krl_zombud/mod_approvals.json"), "{ broken");
        ModCatalog catalog = ModCatalog.of(tmp.resolve("KRL"), "42.22.2", "3.0.0", Map.of(), approvals);
        assertNotNull(catalog.approvalsProblem());
        Resolver.Resolution r = catalog.resolve(List.of());
        assertThrows(java.io.IOException.class, () -> catalog.decide(r, List.of(), true));
        assertEquals("{ broken", Files.readString(approvals));
    }
}
