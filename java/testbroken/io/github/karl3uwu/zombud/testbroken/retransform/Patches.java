package io.github.karl3uwu.zombud.testbroken.retransform;

import io.github.karl3uwu.zombud.api.Patch;

/**
 * Not broken: one mod patching two classes that are both already loaded (testpatches' PreMain loads them),
 * so both must be retransformed. Upstream ZombieBuddy issue 119: the second one was silently left unpatched.
 */
public class Patches {
    @Patch(className = "testjar.RetransformTargetA", methodName = "value")
    public static class A {
        @Patch.OnExit
        public static void exit(@Patch.Return(readOnly = false) int ret) {
            ret = 101;
        }
    }

    @Patch(className = "testjar.RetransformTargetB", methodName = "value")
    public static class B {
        @Patch.OnExit
        public static void exit(@Patch.Return(readOnly = false) int ret) {
            ret = 102;
        }
    }
}
