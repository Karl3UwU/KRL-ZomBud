package io.github.karl3uwu.zombud.launcher;

import static io.github.karl3uwu.zombud.launcher.DiscoveryTest.write;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.Resolver;

/** The home screen's data, without a window: packs, resolutions, the Continue target and the status words. */
class HomeModelTest {
    @TempDir
    Path tmp;

    Path user;
    Path game;

    @BeforeEach
    void fixture() throws Exception {
        user = tmp.resolve("Zomboid");
        game = tmp.resolve("Steam/steamapps/common/ProjectZomboid");
        write(user.resolve("Saves/Sandbox/Riverside_1/mods.txt"),
            "VERSION = 1,\nmods\n{\n    mod = \\Lib,\n    mod = Shiny,\n}\nmaps\n{\n}\n");
        write(user.resolve("Saves/Apocalypse/Plain/map_ver.bin"), "x"); // no mods.txt: vanilla
        write(user.resolve("Lua/pz_modlist_settings.cfg"), "!fav!:Shiny;\nMy Pack:\\Shiny;Gone;\nGood Pack:\\Lib;\n");
        write(user.resolve("mods/Lib/common/mod.info"), "id=Lib\nname=The Library\n");
        write(user.resolve("mods/Shiny/42/mod.info"), "id=Shiny\nname=Shiny Things\nrequire=\\Lib\n");
        write(tmp.resolve("Steam/steamapps/workshop/content/108600/1001/mods/FPS/42/mod.info"), "id=BetterFPS\nname=Better FPS\n");
        write(user.resolve("Server/srv.ini"), "Mods=\\Lib;\\BetterFPS\nWorkshopItems=\nMap=Muldraugh, KY\n");
    }

    HomeModel model(Supplier<String> gameBuild) {
        return new HomeModel(user, tmp.resolve("KRL"), game, List.of(), gameBuild, () -> "0.1.0-alpha",
            tmp.resolve("mod_approvals.json"), new LauncherLog(tmp.resolve("KRL/launcher.log")));
    }

    HomeModel loaded() {
        HomeModel m = model(() -> "42.22.2");
        boolean[] savesFound = {false};
        assertNull(m.loadNow(() -> savesFound[0] = true));
        assertTrue(savesFound[0], "the saves callback runs");
        return m;
    }

    static HomeModel.Pack pack(HomeModel m, String name) {
        return m.packs().stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void loadResolvesEverySaveServerAndPack() {
        HomeModel m = loaded();
        assertFalse(m.loadFailed());
        HomeModel.Pack mine = pack(m, "My Pack");
        assertEquals(HomeModel.FROM_GAME_PRESET, mine.source());
        assertEquals("pack:" + HomeModel.FROM_GAME_PRESET + ":My Pack", mine.key());
        assertEquals(List.of("Shiny", "Gone"), mine.mods());
        assertEquals(java.util.Set.of("Shiny"), m.favorites());

        Discovery.Save riverside = m.found().save("Sandbox/Riverside_1");
        assertNotNull(m.resolution(HomeModel.Row.of(riverside).key()), "a save with mods is resolved");
        assertNull(m.resolution(HomeModel.Row.of(m.found().save("Apocalypse/Plain")).key()), "a save without mods.txt isn't");
        assertNotNull(m.resolution("server:srv"));
        assertNotNull(m.resolution(mine.key()));

        assertEquals("ready", m.shortStatus(m.resolution(pack(m, "Good Pack").key())));
        assertEquals("ready", m.statusWord(m.resolution(pack(m, "Good Pack").key())));
        assertEquals("can't launch", m.shortStatus(m.resolution(mine.key())), "Gone isn't installed");
        assertTrue(m.statusWord(m.resolution(mine.key())).startsWith("can't launch: "), m.statusWord(m.resolution(mine.key())));
        assertEquals("unknown", m.statusWord((Resolver.Resolution) null), "scanned, but nothing resolved");

        assertEquals("Shiny", m.modNames().get("Shiny Things"));
        assertEquals(List.of("⚠ Better FPS: its Workshop item 1001 is not in WorkshopItems=."),
            m.workshopMismatch(m.found().server("srv")));
        assertEquals(2, m.modsOf(List.of("Lib", "Gone")).size());
        assertNull(m.modsOf(List.of("Lib", "Gone")).get(1));
    }

    @Test
    void beforeTheScanEverythingIsStillChecking() {
        HomeModel m = model(() -> "42.22.2");
        assertTrue(m.packs().isEmpty());
        assertTrue(m.favorites().isEmpty());
        assertTrue(m.modNames().isEmpty());
        assertNull(m.continueTarget(user.resolve("KRL/sessions")));
        assertEquals("checking mods...", m.statusWord((Resolver.Resolution) null));
        assertEquals("checking...", m.shortStatus(null));
        assertFalse(m.loadFailed());
    }

    @Test
    void aFailedLoadIsRemembered() {
        HomeModel m = model(() -> {
            throw new IllegalStateException("no build");
        });
        String error = m.loadNow(() -> {});
        assertTrue(error.contains("no build"), error);
        assertTrue(m.loadFailed());
        assertNotNull(m.found(), "the saves were found before the mod scan failed");
        assertNull(m.catalog());
    }

    @Test
    void rowRules() {
        HomeModel m = loaded();
        HomeModel.Row modded = HomeModel.Row.of(m.found().save("Sandbox/Riverside_1"));
        HomeModel.Row plain = HomeModel.Row.of(m.found().save("Apocalypse/Plain"));
        HomeModel.Row server = HomeModel.Row.of(m.found().server("srv"));
        assertEquals("save:Sandbox/Riverside_1", modded.key());
        assertEquals("server:srv", server.key());
        assertTrue(HomeModel.hasMods(modded) && !HomeModel.isVanilla(modded));
        assertTrue(HomeModel.isVanilla(plain));
        assertFalse(HomeModel.isVanilla(server));
        assertEquals("Continue (modded)", HomeModel.primaryLabel(modded));
        assertEquals("Continue (vanilla)", HomeModel.primaryLabel(plain));
        assertEquals("Host (modded)", HomeModel.primaryLabel(server));
        assertEquals("vanilla (no mods)", m.statusWord(plain, null));

        Resolver.Resolution r = m.resolution(modded.key());
        assertTrue(m.primaryEnabled(modded, r, true));
        assertFalse(m.primaryEnabled(modded, r, false), "Play modded is off");
        assertTrue(m.primaryEnabled(plain, null, false), "vanilla always works");
        assertFalse(m.primaryEnabled(modded, null, true), "scanned but not resolved");
        assertTrue(model(() -> "42.22.2").primaryEnabled(modded, null, true), "before the scan: allowed, it waits");
        assertEquals("1 mod", HomeModel.count(1));
        assertEquals("2 mods", HomeModel.count(2));
    }

    @Test
    void continueTargetIsTheLastSessionElseTheGamesLatestSave() throws Exception {
        HomeModel m = loaded();
        Path sessions = user.resolve("KRL/sessions");
        assertNull(m.continueTarget(sessions), "no session, no latestSave.ini");

        write(user.resolve("latestSave.ini"), "Riverside_1\nSandbox\n");
        m.rescan(); // latestSave.ini is read by discovery
        HomeModel.ContinueTarget t = m.continueTarget(sessions);
        assertEquals("save:Sandbox/Riverside_1", t.row().key());
        assertEquals("the game's latest save", t.why());

        SessionWriter w = new SessionWriter(sessions);
        LaunchRequest host = new LaunchRequest(List.of(), new LaunchRequest.Intent(LaunchRequest.IntentKind.HOST, "srv"),
            false, false, List.of(), "host srv");
        w.write(w.newSession(Instant.parse("2026-11-29T01:00:00Z"), new Random(1), "42.22.2", "0.1.0", host));
        t = m.continueTarget(sessions);
        assertEquals("server:srv", t.row().key());
        assertEquals("your last KRL session", t.why());

        LaunchRequest gone = new LaunchRequest(List.of(), new LaunchRequest.Intent(LaunchRequest.IntentKind.CONTINUE, "Sandbox/Deleted"),
            false, false, List.of(), "Sandbox/Deleted");
        w.write(w.newSession(Instant.parse("2026-11-29T02:00:00Z"), new Random(2), "42.22.2", "0.1.0", gone));
        t = m.continueTarget(sessions);
        assertEquals("save:Sandbox/Riverside_1", t.row().key(), "the session's save is gone: the game's latest save");
        assertEquals("the game's latest save", t.why());
    }

    @Test
    void rescanSeesAChangedSaveAndAMissingPackIsResolvedOnDemand() throws Exception {
        HomeModel m = loaded();
        write(user.resolve("Saves/Sandbox/Riverside_1/mods.txt"), "VERSION = 1,\nmods\n{\n    mod = \\Lib,\n}\nmaps\n{\n}\n");
        m.rescan();
        assertEquals(List.of("Lib"), m.found().save("Sandbox/Riverside_1").mods());
        assertEquals(List.of("Lib"), m.resolution("save:Sandbox/Riverside_1").ids());

        HomeModel.Pack extra = new HomeModel.Pack("Extra", HomeModel.FROM_KRL, List.of("Shiny"));
        assertNull(m.resolution(extra.key()));
        assertEquals(List.of("Lib", "Shiny"), m.resolvePack(extra).ids());
        assertNotNull(m.resolution(extra.key()), "kept");
        assertNull(model(() -> "42.22.2").resolvePack(extra), "no catalog yet");
    }
}
