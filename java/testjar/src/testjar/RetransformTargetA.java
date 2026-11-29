package testjar;

/**
 * First of two targets that are already loaded when the retransform test mod applies its patches
 * (testpatches' PreMain loads both; see PatchedTestRetransformTwoLoaded).
 */
public class RetransformTargetA {
    public static int value() { return 1; }
}
