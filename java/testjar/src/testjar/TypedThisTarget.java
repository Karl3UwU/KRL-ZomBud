package testjar;

/**
 * Patched with an advice that takes {@code @Patch.This TypedThisTarget} (typed, not Object). Nothing loads
 * this class before the patches are installed, so it is woven on first load.
 */
public class TypedThisTarget {
    public int base = 5;

    public int value() { return base; }
}
