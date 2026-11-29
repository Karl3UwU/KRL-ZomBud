package io.github.karl3uwu.zombud.testpatches;

import io.github.karl3uwu.zombud.api.Patch;

/**
 * Advice with a typed {@code @Patch.This} on a class that is not loaded yet when the patch is installed.
 * Building the advice must not load {@code TypedThisTarget} while that class is being defined
 * (that used to fail with "duplicate class definition").
 */
@Patch(className = "testjar.TypedThisTarget", methodName = "value")
public class TargetPatchTypedThis {
    @Patch.OnExit
    public static void exit(@Patch.This testjar.TypedThisTarget self, @Patch.Return(readOnly = false) int ret) {
        ret = self.base + 100;
    }
}
