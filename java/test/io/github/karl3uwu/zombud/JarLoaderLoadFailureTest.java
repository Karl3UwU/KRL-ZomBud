package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A jar that fails to load must not stay "loaded"/active (SessionLoader, ModListLoader, PreloadMods). */
class JarLoaderLoadFailureTest {

    @TempDir
    Path tmp;

    @BeforeEach
    @AfterEach
    void resetContext() {
        LoaderContext.reset();
    }

    private static void recordActive(LoaderContext lc, Path jar, String modId, int extraFlags) {
        lc.jarLoadStatus.put(jar, new Loader.JavaModLoadState(modId, jar,
            ModFlags.EMPTY.with(ModFlags.MF_ACTIVE).with(extraFlags), "loaded", "abc", Boolean.TRUE));
    }

    private static List<PatchReport.Entry> loadFailedEntries(LoaderContext lc) {
        return lc.patchReport.entries().stream().filter(e -> e.kind() == PatchChecker.Kind.LOAD_FAILED).toList();
    }

    private Path jarWithPackage(String entryName) throws IOException {
        Path jar = tmp.resolve("mod.jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream jos = new JarOutputStream(out)) {
            jos.putNextEntry(new JarEntry(entryName));
            jos.write(new byte[] {1, 2, 3});
            jos.closeEntry();
        }
        return jar.toRealPath();
    }

    @Test
    void missingJar_isMarkedFailedNotActive_andReported() {
        LoaderContext lc = LoaderContext.current();
        Path jar = tmp.resolve("gone.jar");
        recordActive(lc, jar, "ModA", ModFlags.MF_PRELOAD);

        assertFalse(JarLoader.loadModJar(jar, "x.y", null, Loader.Phase.PREMAIN, "ModA"));

        Loader.JavaModLoadState st = lc.jarLoadStatus.get(jar);
        assertEquals(Loader.STATUS_LOAD_FAILED, st.reason());
        assertFalse(st.flags().has(ModFlags.MF_ACTIVE), "a failed jar is not active");
        assertTrue(st.flags().has(ModFlags.MF_PRELOAD), "other flags are kept");
        assertEquals("ModA", st.id());
        assertEquals("abc", st.sha256());
        assertTrue(Loader.getActiveJavaMods().isEmpty());

        List<PatchReport.Entry> failed = loadFailedEntries(lc);
        assertEquals(1, failed.size());
        assertEquals(PatchReport.Action.MOD_DISABLED, failed.get(0).actionTaken());
        assertEquals("ModA", failed.get(0).modId());
        assertEquals(List.of("ModA"), lc.patchReport.disabledMods());
    }

    @Test
    void jarWithoutThePackage_isMarkedFailed() throws IOException {
        LoaderContext lc = LoaderContext.current();
        Path jar = jarWithPackage("other/pkg/A.class");
        recordActive(lc, jar, "ModB", 0);

        assertFalse(JarLoader.loadModJar(jar, "x.y", null, Loader.Phase.MAIN, "ModB"));

        assertEquals(Loader.STATUS_LOAD_FAILED, lc.jarLoadStatus.get(jar).reason());
        assertEquals(1, loadFailedEntries(lc).size());
    }

    @Test
    void hashChangedSinceApproval_isMarkedFailed() throws IOException {
        LoaderContext lc = LoaderContext.current();
        Path jar = jarWithPackage("x/y/A.class");
        recordActive(lc, jar, "ModC", 0);

        assertFalse(JarLoader.loadModJar(jar, "x.y", "0".repeat(64), Loader.Phase.PREMAIN, "ModC"));

        assertFalse(lc.jarLoadStatus.get(jar).flags().has(ModFlags.MF_ACTIVE));
        assertEquals(1, loadFailedEntries(lc).size());
    }

    @Test
    void failedWithoutEarlierStatus_stillGetsAFailedStatus() {
        LoaderContext lc = LoaderContext.current();
        Path jar = tmp.resolve("gone.jar");

        assertFalse(JarLoader.loadModJar(jar, "x.y", null, Loader.Phase.PREMAIN, "ModD"));

        Loader.JavaModLoadState st = lc.jarLoadStatus.get(jar);
        assertEquals("ModD", st.id());
        assertEquals(Loader.STATUS_LOAD_FAILED, st.reason());
        assertFalse(st.flags().has(ModFlags.MF_ACTIVE));
    }

    @Test
    void jarTurnedOffByPatchCheck_keepsItsPatchFailedStatus() {
        LoaderContext lc = LoaderContext.current();
        Path jar = tmp.resolve("gone.jar");
        lc.disabledJars.add(jar);
        lc.jarLoadStatus.put(jar, new Loader.JavaModLoadState("ModE", jar,
            ModFlags.EMPTY.with(ModFlags.MF_PATCH_FAILED), Loader.STATUS_PATCH_FAILED, null, null));

        assertFalse(JarLoader.loadModJar(jar, "x.y", null, Loader.Phase.MAIN, "ModE"));

        assertEquals(Loader.STATUS_PATCH_FAILED, lc.jarLoadStatus.get(jar).reason());
        assertTrue(loadFailedEntries(lc).isEmpty(), "the patch check already reported it");
    }
}
