package io.github.karl3uwu.zombud.devtools;

/** Runs when the mod is loaded at game start (launcher session or preload). */
public class PreMain {
    public static void premain(String[] args) {
        DevTools.init();
    }
}
