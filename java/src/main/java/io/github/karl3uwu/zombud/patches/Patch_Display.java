package io.github.karl3uwu.zombud.patches;

import io.github.karl3uwu.zombud.api.Callbacks;
import io.github.karl3uwu.zombud.api.Patch;

public class Patch_Display {
    // create() runs create(PixelFormat) too: in game the callback fired twice without a descriptor (log 2026-11-29).
    @Patch(className = "org.lwjglx.opengl.Display", methodName = "create", descriptor = "(Lorg/lwjglx/opengl/PixelFormat;)V")
    public static class Patch_create {
        @Patch.OnExit
        public static void exit() {
            Callbacks.onDisplayCreate.run();
        }
    }
}
