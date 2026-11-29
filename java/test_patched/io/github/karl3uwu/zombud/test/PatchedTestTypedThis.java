package io.github.karl3uwu.zombud.test;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import io.github.karl3uwu.zombud.LoaderContext;
import testjar.TypedThisTarget;

/** A typed {@code @Patch.This} advice on a class that is woven on first load (see TargetPatchTypedThis). */
public class PatchedTestTypedThis {

    @Test
    void typedThisAdviceFires() {
        TypedThisTarget target = new TypedThisTarget();
        target.base = 7;
        assertEquals(107, target.value());
    }

    @Test
    void wovenOnFirstLoadNotRetransformed() {
        new TypedThisTarget(); // make sure it is loaded; JUnit may run this test first
        assertTrue(LoaderContext.current().firstLoadClasses().contains("testjar.TypedThisTarget"),
            "TypedThisTarget must be woven when first defined, not loaded early by the patch engine");
    }
}
