package io.github.karl3uwu.zombud.api;

import io.github.karl3uwu.zombud.Utils;

/** Read-only facts about the running game, for mods. */
public final class Env {
    private Env() {}

    /** The game's cache directory ({@code ZomboidFileSystem.getCacheDir()}, usually {@code ~/Zomboid}); null if unknown. */
    public static String cacheDir() {
        return Utils.getCacheDir();
    }

    /** True in a multiplayer client ({@code isClient()} in Lua). */
    public static boolean isClient() {
        return Utils.isClient();
    }

    /** True on a server ({@code isServer()} in Lua). */
    public static boolean isServer() {
        return Utils.isServer();
    }

    /** True when the game window is wider than 2000 pixels (used to scale overlays). */
    public static boolean isHiRes() {
        return Utils.isHiRes();
    }
}
