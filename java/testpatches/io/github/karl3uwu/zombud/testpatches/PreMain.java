package io.github.karl3uwu.zombud.testpatches;

/**
 * Runs after this mod's patches are installed and before the next test mod's (testbroken retransform).
 * Loads the two retransform targets so that mod finds them already loaded and must retransform both.
 */
public class PreMain {
    public static void premain(String[] args) {
        testjar.RetransformTargetA.value();
        testjar.RetransformTargetB.value();
    }
}
