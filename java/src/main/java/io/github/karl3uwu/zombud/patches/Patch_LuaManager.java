package io.github.karl3uwu.zombud.patches;

import io.github.karl3uwu.zombud.api.Callbacks;
import io.github.karl3uwu.zombud.api.Patch;

/**
 * Fires {@link Callbacks#beforeLuaInit} and {@link Callbacks#afterLuaInit} around {@code LuaManager.init}. These were
 * fired only by the experimental patches before; they are public API, so the core fires them now.
 */
public class Patch_LuaManager {
    @Patch(className = "zombie.Lua.LuaManager", methodName = "init")
    public static class Patch_init {
        @Patch.OnEnter
        static void enter() {
            Callbacks.beforeLuaInit.run();
        }

        @Patch.OnExit
        static void exit() {
            Callbacks.afterLuaInit.run();
        }
    }
}
