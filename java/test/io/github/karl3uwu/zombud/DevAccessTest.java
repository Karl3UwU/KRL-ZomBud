package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.api.DevAccess;

/** {@link DevAccess}: off unless the user turned it on, and then only for classes of the KRLDevTools mod. */
class DevAccessTest {
    private static final Path DEVTOOLS_JAR = Path.of("mods", "KRLDevTools", "42", "media", "java", "KRLDevTools.jar");
    private static final Path OTHER_JAR = Path.of("mods", "Other", "42", "media", "java", "Other.jar");

    /** Stands in for a class of the KRL DevTools mod. */
    static final class DevtoolsCaller {
        static Instrumentation instrumentation() { return DevAccess.instrumentation(); }
        static Map<String, String> arguments() { return DevAccess.arguments(); }
        static Instrumentation viaLambda() {
            java.util.function.Supplier<Instrumentation> s = DevAccess::instrumentation;
            return s.get();
        }
    }

    /** Stands in for a class of some other loaded mod. */
    static final class OtherModCaller {
        static Instrumentation instrumentation() { return DevAccess.instrumentation(); }
        static Map<String, String> arguments() { return DevAccess.arguments(); }
        /** Another mod calling the internal gate directly gets the same answer. */
        static Instrumentation viaGate() { return DevAccessGate.instrumentation(); }
    }

    private Instrumentation inst;
    private LoaderContext lc;

    @BeforeEach
    void setUp() {
        inst = mock(Instrumentation.class);
        lc = LoaderContext.start(inst);
        lc.arguments.put("lua_server_port", "random");
        lc.jarModIds.put(DEVTOOLS_JAR, DevAccess.MOD_ID);
        lc.jarModIds.put(OTHER_JAR, "Other");
        lc.definedClasses.put(DevtoolsCaller.class, DEVTOOLS_JAR);
        lc.definedClasses.put(OtherModCaller.class, OTHER_JAR);
    }

    @AfterEach
    void tearDown() {
        LoaderContext.reset();
    }

    @Test
    void disabled_refusesEvenTheDevtoolsMod() {
        assertFalse(DevAccess.isEnabled());
        SecurityException e = assertThrows(SecurityException.class, DevtoolsCaller::instrumentation);
        assertTrue(e.getMessage().contains("devtools=true"), e.getMessage());
        assertThrows(SecurityException.class, DevtoolsCaller::arguments);
    }

    @Test
    void enabled_wrongCaller_refused() {
        lc.devtoolsEnabled = true;
        SecurityException e = assertThrows(SecurityException.class, OtherModCaller::instrumentation);
        assertTrue(e.getMessage().contains("mod Other"), e.getMessage());
        assertTrue(e.getMessage().contains(OtherModCaller.class.getName()), e.getMessage());
        assertThrows(SecurityException.class, OtherModCaller::arguments);
        assertThrows(SecurityException.class, OtherModCaller::viaGate);
        // a class that belongs to no mod (here: the test itself, like agent code or the game)
        e = assertThrows(SecurityException.class, DevAccess::instrumentation);
        assertTrue(e.getMessage().contains("not a loaded mod's class"), e.getMessage());
    }

    @Test
    void enabled_devtoolsCaller_granted() {
        lc.devtoolsEnabled = true;
        assertTrue(DevAccess.isEnabled());
        assertSame(inst, DevtoolsCaller.instrumentation());
        assertSame(inst, DevtoolsCaller.viaLambda(), "a lambda in a devtools class counts as that class");

        Map<String, String> args = DevtoolsCaller.arguments();
        assertEquals("random", args.get("lua_server_port"));
        assertThrows(UnsupportedOperationException.class, () -> args.put("config_dir", "/elsewhere"));
        assertFalse(lc.arguments.containsKey("config_dir"));

        assertTrue(lc.devAccessLogged.contains("instrumentation " + DevtoolsCaller.class.getName()), "grants are logged");
    }

    @Test
    void devtoolsJarTurnedOffOrBundled_refused() {
        lc.devtoolsEnabled = true;
        lc.disabledJars.add(DEVTOOLS_JAR);
        assertThrows(SecurityException.class, DevtoolsCaller::instrumentation);
        lc.disabledJars.clear();
        lc.bundledJars.add(DEVTOOLS_JAR);
        assertThrows(SecurityException.class, DevtoolsCaller::instrumentation);
    }

    @Test
    void ownJarClassLoader_identifiesTheMod() {
        // a jar defined in its own (child-first) loader is recognised by that loader
        Class<?> c = new net.bytebuddy.ByteBuddy().subclass(Object.class).name("devaccess.test.OwnLoaderClass").make()
            .load(getClass().getClassLoader(), net.bytebuddy.dynamic.loading.ClassLoadingStrategy.Default.WRAPPER)
            .getLoaded();
        lc.modLoaders.put(DEVTOOLS_JAR, c.getClassLoader());
        assertEquals(DevAccess.MOD_ID, DevAccessGate.modIdOf(lc, c));
        assertNull(DevAccessGate.modIdOf(lc, String.class), "JDK classes belong to no mod");

        // merged jars share the agent's loader, so the loader alone never names a mod
        lc.modLoaders.put(OTHER_JAR, ModJarInjector.parentLoader());
        assertNull(DevAccessGate.modIdOf(lc, DevAccessTest.class));
    }
}
