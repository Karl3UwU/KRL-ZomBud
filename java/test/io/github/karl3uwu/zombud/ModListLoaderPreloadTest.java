package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Preload registrations (upstream #107): registered on a saved allow, dropped when missing from the saved default
 * list, and only merged into a mod list that contains them. The config is changed in memory only (a fresh
 * {@link LoaderContext} per test, never saved), so the real {@code ~/.krl_zombud} is not touched.
 */
class ModListLoaderPreloadTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    @AfterEach
    void resetContext() {
        LoaderContext.reset();
    }

    private Path jar(String name, boolean manifestPreload) throws Exception {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (manifestPreload) {
            mf.getMainAttributes().putValue(PreloadMods.MANIFEST_ATTR, "true");
        }
        Path p = tempDir.resolve(name);
        try (OutputStream os = Files.newOutputStream(p); JarOutputStream jos = new JarOutputStream(os, mf)) {
            // manifest only
        }
        return p;
    }

    private JavaModInfo info(Path jar, boolean javaPreload) {
        return new JavaModInfo(tempDir.resolve("mod.info"), jar, "some.pkg", null, null, "Some Mod", javaPreload);
    }

    private void register(String id) {
        PreloadMods.add(id, tempDir.resolve(id + "/mod.info"), tempDir.resolve(id + ".jar"));
    }

    // ---- (a) saved allow registers the preload ----

    @Test
    void savedAllow_registersPreload() throws Exception {
        Path jar = jar("a.jar", true);
        assertTrue(ModListLoader.registerPreloadOnAllow("ModA", info(jar, true), jar, true));
        assertEquals(List.of("ModA"), PreloadMods.getIds());
        assertEquals(jar, LoaderContext.current().config.preload_mods().get("ModA").jarPath());
        assertFalse(LoaderContext.current().config.preload_mods().isEmpty());
    }

    @Test
    void savedAllow_updatesStaleJarPath() throws Exception {
        Path oldJar = jar("old.jar", true);
        Path newJar = jar("new.jar", true);
        PreloadMods.add("ModA", tempDir.resolve("mod.info"), oldJar);

        assertTrue(ModListLoader.registerPreloadOnAllow("ModA", info(newJar, true), newJar, true));
        assertEquals(newJar, LoaderContext.current().config.preload_mods().get("ModA").jarPath());
        assertEquals(1, PreloadMods.getIds().size());
    }

    @Test
    void savedAllow_needsSignatureAndBothPreloadFlags() throws Exception {
        Path withAttr = jar("with.jar", true);
        Path withoutAttr = jar("without.jar", false);

        assertFalse(ModListLoader.registerPreloadOnAllow("ModA", info(withAttr, true), withAttr, false), "signature check failed");
        assertFalse(ModListLoader.registerPreloadOnAllow("ModA", info(withAttr, false), withAttr, true), "no javaPreload in mod.info");
        assertFalse(ModListLoader.registerPreloadOnAllow("ModA", info(withoutAttr, true), withoutAttr, true), "no KRL-Preload in manifest");
        assertTrue(PreloadMods.getIds().isEmpty());
    }

    // ---- (b) saving the default list drops preloads that left it ----

    @Test
    void defaultList_dropsPreloadsNotInIt_withoutEarlierSnapshot() {
        register("Keep");
        register("Gone");
        LoaderContext lc = LoaderContext.current();
        assertNull(lc.prevModSet, "first load of the run: no earlier snapshot");

        List<String> removed = ModListLoader.dropPreloadsMissingFromDefaultList("default", Set.of("Keep", "Other"));
        assertEquals(List.of("Gone"), removed);
        assertEquals(List.of("Keep"), PreloadMods.getIds());
    }

    @Test
    void nonDefaultList_keepsPreloads() {
        register("A");
        assertTrue(ModListLoader.dropPreloadsMissingFromDefaultList("SomeServerMods", Set.of("B")).isEmpty());
        assertTrue(ModListLoader.dropPreloadsMissingFromDefaultList(null, Set.of("B")).isEmpty());
        assertEquals(List.of("A"), PreloadMods.getIds());
    }

    // ---- (c) only preloads in the current list are merged ----

    @Test
    void merge_onlyAddsPreloadsInTheList_firstAndInPreloadOrder() {
        List<String> merged = ModListLoader.mergePreloadIds(List.of("P2", "NotInList", "P1"), List.of("X", "P1", "P2"));
        assertEquals(List.of("P2", "P1", "X", "P1", "P2"), merged);
        assertFalse(merged.contains("NotInList"));
    }

    @Test
    void merge_noPreloads_isTheList() {
        assertEquals(List.of("X", "Y"), ModListLoader.mergePreloadIds(List.of(), List.of("X", "Y")));
        assertEquals(List.of(), ModListLoader.mergePreloadIds(List.of("P"), List.of()));
    }
}
