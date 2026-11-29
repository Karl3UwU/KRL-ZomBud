package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class VersionTest {
    @Test
    void numericParts() {
        assertEquals(0, Version.compare("42", "42.0.0"));
        assertEquals(-1, Version.compare("42.9", "42.13"));
        assertEquals(1, Version.compare("42.22.2", "42.22"));
        assertEquals(0, Version.compare("2b", "2"));
        assertEquals(1, Version.compare("10.0", "9.99"));
    }

    @Test
    void prereleaseOrdering() {
        String[] ascending = {"3.0.0-dev", "3.0.0-alpha", "3.0.0-alpha2", "3.0.0-beta", "3.0.0-beta1", "3.0.0-beta3",
            "3.0.0-beta10", "3.0.0-pre1", "3.0.0-rc1", "3.0.0-rc2", "3.0.0", "3.0.1-alpha", "3.0.1"};
        for (int i = 0; i < ascending.length; i++) {
            for (int j = 0; j < ascending.length; j++) {
                assertEquals(Integer.compare(i, j), Version.compare(ascending[i], ascending[j]), ascending[i] + " vs " + ascending[j]);
            }
        }
        assertEquals(-1, Version.compare("1.0-foo", "1.0-alpha"), "unknown prerelease names sort first");
        assertEquals(0, Version.compare("1.0-RC1", "1.0-rc1"));
    }

    @Test
    void matchesTheAgentsExistingRules() {
        // same cases as the agent's VersionCheckTest for compareVersionsForUpdate
        assertEquals(1, Version.compare("1.2.3-beta", "1.2.3-alpha"));
        assertEquals(1, Version.compare("1.2.3-beta1", "1.2.3-beta"));
        assertEquals(1, Version.compare("1.2.3-beta1", "1.2.3-beta0"));
        assertEquals(1, Version.compare("1.2.3", "1.2.3-alpha1"));
        assertEquals(-1, Version.compare("1.2.3-alpha", "1.2.3"));
    }

    @Test
    void coreIgnoresPrerelease() {
        assertEquals(0, Version.compareCore("3.0.0-beta3", "3.0.0"));
        assertEquals(-1, Version.compare("3.0.0-beta3", "3.0.0"));
    }

    @Test
    void unknownSortsFirst() {
        assertEquals(-1, Version.compare(null, "1"));
        assertEquals(-1, Version.compare("unknown", "0"));
        assertEquals(0, Version.compare("unknown", null));
        assertEquals(1, Version.compare("0.1", ""));
    }

    @Test
    void ranges() {
        assertTrue(Version.inRange("3.0.0", "3.0.0", null));
        assertFalse(Version.inRange("3.0.0-beta3", "3.0.0", null), "a prerelease is below its release");
        assertTrue(Version.inRange("3.0.0-beta3", "3.0.0-beta1", "3.0.0"));
        assertFalse(Version.inRange("3.1", null, "3.0.9"));
        assertTrue(Version.inRange("1", " ", ""));
    }
}
