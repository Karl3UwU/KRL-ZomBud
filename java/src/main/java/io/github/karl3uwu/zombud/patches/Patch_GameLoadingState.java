package io.github.karl3uwu.zombud.patches;

import io.github.karl3uwu.zombud.api.Exposer;
import io.github.karl3uwu.zombud.api.Patch;

/**
 * Suppresses sandbox options logging that occurs in GameLoadingState.exit().
 *
 * Strategy: set a flag while inside exit(), then skip all DebugLog.log() calls
 * during that window when suppression is enabled.
 *
 * Exposed to Lua as KRLZomBud.Patches.GameLoadingState.
 */
@Exposer.LuaClass(name = "KRLZomBud.Patches.GameLoadingState")
public class Patch_GameLoadingState {

    public static boolean _suppress = false;
    public static boolean _in_exit = false;

    public static void setSuppressSandboxLog(boolean value) {
        _suppress = value;
    }

    // -------------------------------------------------------------------------
    // Track entry/exit of GameLoadingState.exit()
    // -------------------------------------------------------------------------

    @Patch(className = "zombie.gameStates.GameLoadingState", methodName = "exit")
    public static class Patch_exit {
        @Patch.OnEnter
        public static void enter() {
            _in_exit = true;
        }

        @Patch.OnExit
        public static void exit() {
            _in_exit = false;
        }
    }

    // -------------------------------------------------------------------------
    // Skip DebugLog.log(String) calls while inside exit() and suppression is enabled.
    // Only log(String) is called from exit(), so the descriptor pins that overload.
    //
    // _suppress and _in_exit stay public: this advice is inlined into the game's
    // DebugLog and GameLoadingState, which read them directly.
    // -------------------------------------------------------------------------

    @Patch(className = "zombie.debug.DebugLog", methodName = "log", descriptor = "(Ljava/lang/String;)V")
    public static class Patch_log {
        @Patch.OnEnter(skipOn = true)
        public static boolean enter() {
            return _suppress && _in_exit;
        }
    }
}
