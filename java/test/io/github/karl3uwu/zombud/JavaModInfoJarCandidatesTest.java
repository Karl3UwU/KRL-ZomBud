package io.github.karl3uwu.zombud;
import io.github.karl3uwu.zombud.api.ZomBud;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Covers the numbered javaJarFileN / KRLVersionMinN / KRLVersionMaxN mod.info keys that let a single
 * mod.info offer several JARs built against different KRL ZomBud API versions.
 */
class JavaModInfoJarCandidatesTest {

    @TempDir
    Path tempDir;

    private MockedStatic<Utils> utilsMock;
    private MockedStatic<ZomBud> zbMock;

    @BeforeEach
    void setUp() {
        utilsMock = mockStatic(Utils.class, CALLS_REAL_METHODS);
        utilsMock.when(Utils::isServer).thenReturn(false);

        zbMock = mockStatic(ZomBud.class, CALLS_REAL_METHODS);
    }

    @AfterEach
    void tearDown() {
        utilsMock.close();
        zbMock.close();
    }

    private void setKrlVersion(String version) {
        zbMock.when(ZomBud::getVersion).thenReturn(version);
    }

    private void writeModInfo(String content) throws Exception {
        Files.writeString(tempDir.resolve("mod.info"), content);
    }

    private void touchJar(String name) throws Exception {
        Files.createFile(tempDir.resolve(name));
    }

    @Test
    void bareKeysOnly_stillWorkLikeBefore() throws Exception {
        touchJar("foo.jar");
        writeModInfo("""
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            KRLVersionMin=1.0.0
            """);
        setKrlVersion("2.0.0");

        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals(tempDir.resolve("foo.jar"), info.jarPath());
    }

    @Test
    void numberedCandidate_selectedWhenItsRangeMatches() throws Exception {
        touchJar("old.jar");
        touchJar("new.jar");
        writeModInfo("""
            javaJarFile=old.jar
            javaPkgName=some.pkg
            KRLVersionMin=1.0.0
            KRLVersionMax=1.9.9

            javaJarFile2=new.jar
            KRLVersionMin2=2.0.0
            """);
        setKrlVersion("3.0.0");

        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals(tempDir.resolve("new.jar"), info.jarPath());
    }

    @Test
    void numberedCandidate_lowestIndexWinsWhenMultipleMatch() throws Exception {
        touchJar("a.jar");
        touchJar("b.jar");
        writeModInfo("""
            javaPkgName=some.pkg
            javaJarFile1=a.jar
            KRLVersionMin1=1.0.0

            javaJarFile2=b.jar
            KRLVersionMin2=1.0.0
            """);
        setKrlVersion("5.0.0");

        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals(tempDir.resolve("a.jar"), info.jarPath());
    }

    @Test
    void orphanVersionKeyWithoutMatchingJar_isIgnoredNotFatal() throws Exception {
        touchJar("foo.jar");
        writeModInfo("""
            KRLVersionMin5=1.0.0
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            """);
        setKrlVersion("2.0.0");

        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals(tempDir.resolve("foo.jar"), info.jarPath());
    }

    @Test
    void noCandidateInRange_parseReturnsNull() throws Exception {
        touchJar("foo.jar");
        writeModInfo("""
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            KRLVersionMax=1.0.0
            """);
        setKrlVersion("9.9.9");

        assertNull(JavaModInfo.parse(tempDir));
    }

    @Test
    void zombieBuddyKeysOnly_flaggedAndNotLoaded() throws Exception {
        JavaModInfo.resetMadeForZombieBuddy();
        touchJar("foo.jar");
        writeModInfo("""
            name=Old ZB Mod
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            ZBVersionMin=1.0.0
            ZBVersionMax=9.9.9
            """);
        setKrlVersion("1.0.0");

        assertTrue(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")));
        assertNull(JavaModInfo.parse(tempDir), "built for ZombieBuddy: its Java part is not loaded");
        assertNull(JavaModInfo.parse(tempDir));
        assertEquals(java.util.List.of("Old ZB Mod"), JavaModInfo.madeForZombieBuddyMods(), "recorded once");
        JavaModInfo.resetMadeForZombieBuddy();
        assertTrue(JavaModInfo.madeForZombieBuddyMods().isEmpty());
    }

    @Test
    void zombieBuddyPreloadKeyOrRequire_alsoFlagged() throws Exception {
        writeModInfo("javaJarFile=foo.jar\njavaPkgName=some.pkg\nZB-Preload=true\n");
        assertTrue(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")));
        writeModInfo("javaJarFile=foo.jar\njavaPkgName=some.pkg\nrequire=\\tsarlib,\\ZombieBuddy\n");
        assertTrue(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")));
    }

    @Test
    void krlKeys_notFlagged_evenWithZombieBuddyKeys() throws Exception {
        JavaModInfo.resetMadeForZombieBuddy();
        touchJar("foo.jar");
        writeModInfo("""
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            ZBVersionMin=9.0.0
            ZBVersionMax=9.9.9
            KRLVersionMin=0.1.0
            """);
        setKrlVersion("1.0.0");

        assertFalse(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")));
        // ZB keys are never a range: 1.0.0 is outside ZB 9.x but inside KRL 0.1.0+
        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals("0.1.0", info.krlVersionMin());
        assertNull(info.krlVersionMax());
        assertTrue(JavaModInfo.madeForZombieBuddyMods().isEmpty());
    }

    @Test
    void noVersionKeysAtAll_notFlagged() throws Exception {
        writeModInfo("javaJarFile=foo.jar\njavaPkgName=some.pkg\n");
        assertFalse(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")));
        writeModInfo("ZBVersionMin=1.0\n");
        assertFalse(JavaModInfo.isMadeForZombieBuddy(tempDir.resolve("mod.info")), "no Java part, nothing to say");
    }

    @Test
    void madeForZombieBuddySummary_wording() {
        assertNull(JavaModInfo.madeForZombieBuddySummary(0));
        assertTrue(JavaModInfo.madeForZombieBuddySummary(1).startsWith("1 mod is built for ZombieBuddy; its Java part is not loaded"));
        assertEquals("3 mods are built for ZombieBuddy; their Java part is not loaded until the author ports it to KRL ZomBud.",
            JavaModInfo.madeForZombieBuddySummary(3));
    }

    @Test
    void keysAreCaseInsensitive() throws Exception {
        touchJar("foo.jar");
        writeModInfo("""
            javaJarFile=foo.jar
            javaPkgName=some.pkg
            krlversionmin=1.0.0
            KRLVERSIONMAX=2.0.0
            """);
        setKrlVersion("1.5.0");

        JavaModInfo info = JavaModInfo.parse(tempDir);
        assertNotNull(info);
        assertEquals("1.0.0", info.krlVersionMin());
        assertEquals("2.0.0", info.krlVersionMax());
    }

    @Test
    void prereleaseIsBelowItsRelease_whenPickingCandidate() throws Exception {
        touchJar("beta.jar");
        touchJar("release.jar");
        writeModInfo("""
            javaPkgName=some.pkg
            javaJarFile1=release.jar
            KRLVersionMin1=3.0.0

            javaJarFile2=beta.jar
            KRLVersionMin2=3.0.0-beta1
            KRLVersionMax2=3.0.0-beta9
            """);

        setKrlVersion("3.0.0-beta3");
        assertEquals(tempDir.resolve("beta.jar"), JavaModInfo.parse(tempDir).jarPath());

        setKrlVersion("3.0.0");
        assertEquals(tempDir.resolve("release.jar"), JavaModInfo.parse(tempDir).jarPath());
    }
}
