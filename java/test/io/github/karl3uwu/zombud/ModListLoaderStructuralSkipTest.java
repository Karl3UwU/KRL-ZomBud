package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ModListLoaderStructuralSkipTest {

    @Test
    void ownAndUpstreamPackages_areNeverLoaded() {
        assertEquals(ModListLoader.StructuralSkip.SELF_OR_UPSTREAM,
            ModListLoader.structuralSkip(ModIdentity.AGENT_PKG, 0, Map.of()));
        assertEquals(ModListLoader.StructuralSkip.SELF_OR_UPSTREAM,
            ModListLoader.structuralSkip(ModIdentity.LEGACY_JAVA_PKG, 0, Map.of()));
        assertEquals(Loader.class.getPackage().getName(), ModIdentity.AGENT_PKG);
    }

    @Test
    void earlierCopyOfAPackage_isOverriddenByTheLaterOne() {
        Map<String, Integer> last = Map.of("a.b", 2);
        assertEquals(ModListLoader.StructuralSkip.OVERRIDDEN_BY_LATER, ModListLoader.structuralSkip("a.b", 0, last));
        assertNull(ModListLoader.structuralSkip("a.b", 2, last));
        assertNull(ModListLoader.structuralSkip("c.d", 0, last));
    }
}
