package io.github.karl3uwu.zombud.test.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.Loader;
import io.github.karl3uwu.zombud.SessionLoader;
import testjar.BrokenModTarget;

/**
 * session-gamelist.json (via KRL_SESSION): modSource game, no mods. The launcher's "play modded" before it picks
 * mods: the game's own mod list and the usual in-game loading are used; the session adds only stage markers.
 */
public class SessionGameModListTest {
    static final Path FIXTURE = Path.of(System.getProperty("krl.test.fixtureDir"));

    @Test
    void gameDecidesTheModsAndStagesAreWritten() throws Exception {
        assertTrue(SessionLoader.isSessionMode());
        assertNotNull(SessionLoader.session(), "session read: " + SessionLoader.sessionError());
        assertTrue(SessionLoader.session().usesGameModList());
        assertNull(SessionLoader.sessionError());
        assertFalse(SessionLoader.controlsMods(), "in-game Java loading path stays on");
        assertFalse(BrokenModTarget.optionalModPreMainCalled, "no session jars at premain");

        List<String> game = List.of("X", "Y");
        assertEquals(game, Loader.modListFor(game), "the game's own list is used");

        Loader.afterLoadMods();
        List<String> stages = Files.readAllLines(FIXTURE.resolve("session-gamelist.stage"));
        assertTrue(stages.get(0).endsWith(" premain"), stages.toString());
        assertTrue(stages.stream().anyMatch(l -> l.endsWith(" mods-loaded")), stages.toString());
    }
}
