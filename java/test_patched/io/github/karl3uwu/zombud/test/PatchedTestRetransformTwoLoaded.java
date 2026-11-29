package io.github.karl3uwu.zombud.test;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.LoaderContext;
import testjar.RetransformTargetA;
import testjar.RetransformTargetB;

/**
 * The testbroken "retransform" mod patches two classes that testpatches' PreMain already loaded,
 * so both are retransformed (upstream ZombieBuddy issue 119: only the first one was patched).
 */
public class PatchedTestRetransformTwoLoaded {

    @Test
    void bothAlreadyLoadedTargetsArePatched() {
        assertEquals(101, RetransformTargetA.value(), "advice on the first already-loaded class");
        assertEquals(102, RetransformTargetB.value(), "advice on the second already-loaded class");
    }

    @Test
    void bothAreRecordedAsRetransformed() {
        var retransformed = LoaderContext.current().retransformedClasses();
        assertTrue(retransformed.contains("testjar.RetransformTargetA"), retransformed.toString());
        assertTrue(retransformed.contains("testjar.RetransformTargetB"), retransformed.toString());
    }
}
