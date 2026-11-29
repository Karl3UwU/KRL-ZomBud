package io.github.karl3uwu.zombud.devtools;

/** Runs when the mod is loaded with the game's mod list (after {@link PreMain}, if that ran, it does nothing more). */
public class Main {
    public static void main(String[] args) {
        boolean first = !DevTools.isStarted();
        DevTools.init();
        if (!first) DevTools.logStatus(); // PreMain already started it before console.txt existed
    }
}
