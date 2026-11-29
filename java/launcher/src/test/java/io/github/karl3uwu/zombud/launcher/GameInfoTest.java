package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.Resolver;

class GameInfoTest {
    @TempDir
    Path tmp;

    /** Runs only on a PC with the game (PZ_DIR) after the agent jar was built; skipped elsewhere (CI). */
    @Test
    void readsTheBuildWithTheAgentJarAndCachesIt() throws Exception {
        String pz = System.getenv("PZ_DIR");
        Path agent = Path.of("..", "build", "jdk25", "libs", "KRLZomBud.jar").toAbsolutePath().normalize();
        assumeTrue(pz != null && Files.isRegularFile(Path.of(pz, "projectzomboid.jar")) && Files.isRegularFile(agent),
            "needs PZ_DIR and a built KRLZomBud.jar");
        Path cache = tmp.resolve("game-build.txt");
        String build = GameInfo.gameBuild(Path.of(pz), agent, cache);
        assertNotNull(build);
        assertTrue(build.matches("\\d+\\.\\d+.*"), build);
        assertTrue(Files.readString(cache).contains(build));
        assertEquals(build, GameInfo.gameBuild(Path.of(pz), null, cache), "second time from the cache, no agent needed");
        assertNotNull(GameInfo.loaderVersion(agent));
    }

    @Test
    void unknownWithoutGameOrAgent() {
        assertNull(GameInfo.gameBuild(tmp, null, tmp.resolve("c.txt")));
        Path fakeGame = tmp.resolve("g");
        assertNull(GameInfo.readWithAgent(fakeGame, tmp.resolve("missing.jar")));
        assertNull(GameInfo.loaderVersion(null));
    }

    @Test
    void pickerSummaryInPlainWords() {
        Resolver.Resolution r = new Resolver(java.util.Map.of(), "42.22.2", "3.0.0", p -> null, s -> null).resolve(List.of("Ghost"));
        String text = ModPicker.describe(r, new LinkedHashSet<>(List.of("Ghost")));
        assertTrue(text.startsWith("1 mod chosen."), text);
        assertTrue(text.contains("Ghost is not installed"), text);
        Resolver.Resolution empty = new Resolver(java.util.Map.of(), "42.22.2", "3.0.0", p -> null, s -> null).resolve(List.of());
        assertTrue(ModPicker.describe(empty, new LinkedHashSet<>()).contains("No problems found."));
    }
}
