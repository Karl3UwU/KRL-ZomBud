package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoaderContextTest {

    @BeforeEach
    @AfterEach
    void resetContext() {
        LoaderContext.reset();
    }

    @Test
    void currentWithoutStart_isOneDefaultContextWithoutInstrumentation() {
        LoaderContext a = LoaderContext.current();
        LoaderContext b = LoaderContext.current();
        assertSame(a, b);
        assertNull(a.instrumentation());
        assertNull(Loader.getInstrumentation());
        assertEquals(ModApprovals.POLICY_PROMPT, a.jarPolicy);
        assertFalse(a.jarPolicyLocked);
    }

    @Test
    void start_replacesTheDefaultContext() {
        LoaderContext before = LoaderContext.current();
        before.arguments.put("verbosity", "2");

        Instrumentation inst = mock(Instrumentation.class);
        LoaderContext started = LoaderContext.start(inst);

        assertNotSame(before, started);
        assertSame(started, LoaderContext.current());
        assertSame(inst, Loader.getInstrumentation());
        assertTrue(started.arguments.isEmpty(), "a started context begins with no arguments");
        started.arguments.put("verbosity", "1");
        assertEquals(Map.of("verbosity", "1"), Agent.arguments());
    }

    @Test
    void agentArguments_areReadOnly() {
        LoaderContext lc = LoaderContext.start(null);
        lc.arguments.put("config_dir", "/somewhere");
        Map<String, String> view = Agent.arguments();
        assertThrows(UnsupportedOperationException.class, () -> view.put("config_dir", "/elsewhere"));
        assertThrows(UnsupportedOperationException.class, () -> view.remove("config_dir"));
        assertThrows(UnsupportedOperationException.class, view::clear);
        assertEquals("/somewhere", lc.arguments.get("config_dir"));
    }

    @Test
    void loaderInternals_areNotPublic() throws Exception {
        // mods (other packages) must not reach these with a plain call; DevAccess is the one way in
        assertFalse(java.lang.reflect.Modifier.isPublic(Loader.class.getDeclaredMethod("getInstrumentation").getModifiers()));
        assertFalse(java.lang.reflect.Modifier.isPublic(LoaderContext.class.getDeclaredMethod("instrumentation").getModifiers()));
        assertFalse(java.lang.reflect.Modifier.isPublic(LoaderContext.class.getDeclaredMethod("argument", String.class).getModifiers()));
        assertFalse(java.lang.reflect.Modifier.isPublic(Agent.class.getDeclaredMethod("arguments").getModifiers()));
        assertFalse(java.lang.reflect.Modifier.isPublic(Agent.class.getDeclaredMethod("getArgInt", String.class, int.class).getModifiers()));
    }

    @Test
    void reset_dropsTheContext() {
        LoaderContext started = LoaderContext.start(mock(Instrumentation.class));
        LoaderContext.reset();
        LoaderContext fresh = LoaderContext.current();
        assertNotSame(started, fresh);
        assertNull(fresh.instrumentation());
    }

    @Test
    void policyIsWriteOncePerContext() {
        ModApprovals.setPolicy("deny-new");
        assertEquals("deny-new", ModApprovals.getPolicy());

        ModApprovals.setPolicy("allow-all");
        assertEquals("deny-new", ModApprovals.getPolicy(), "a locked policy can't be changed");

        LoaderContext.start(null);
        assertEquals("prompt", ModApprovals.getPolicy(), "a new context starts unlocked");
        ModApprovals.setPolicy("allow-all");
        assertEquals("allow-all", ModApprovals.getPolicy());
    }

    @Test
    void invalidPolicyDoesNotLock() {
        ModApprovals.setPolicy("bogus");
        assertEquals("prompt", ModApprovals.getPolicy());
        assertFalse(LoaderContext.current().jarPolicyLocked);
    }

    @Test
    void replaceConfig_marksDirtyOnlyOnChange() {
        LoaderContext lc = LoaderContext.current();
        assertFalse(lc.replaceConfig(lc.config));
        assertFalse(lc.configDirty);

        Config next = lc.config.withAutoFixModOrder(!lc.config.auto_fix_mod_order());
        assertTrue(lc.replaceConfig(next));
        assertTrue(lc.configDirty);
        assertSame(next, lc.config);
    }

    @Test
    void sessionDecisionsAndLoadStatusDoNotLeakBetweenContexts() {
        LoaderContext first = LoaderContext.start(null);
        first.sessionJarDecisions.put("abc", Boolean.TRUE);
        Path jar = Path.of("some.jar");
        first.jarLoadStatus.put(jar, new Loader.JavaModLoadState("Mod", jar,
            new ModFlags(ModFlags.MF_ACTIVE), "loaded", "abc", Boolean.TRUE));
        assertEquals(1, Loader.getActiveJavaMods().size());

        LoaderContext second = LoaderContext.start(null);
        assertNull(second.sessionJarDecisions.get("abc"));
        assertTrue(Loader.getActiveJavaMods().isEmpty());
    }

    @Test
    void gameFacingFlagsGoThroughCurrent() {
        assertFalse(LoaderContext.current().hasDoLoadingText());
        LoaderContext.current().setHasDoLoadingText(true);
        assertTrue(LoaderContext.current().hasDoLoadingText());

        DirHider.setEnabled(false);
        assertFalse(DirHider.isEnabled());
        LoaderContext.reset();
        assertTrue(DirHider.isEnabled(), "settings belong to the context");
    }
}
