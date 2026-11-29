package io.github.karl3uwu.zombud.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Version strings as mods and the loader write them: {@code 1.2.3}, {@code 3.0.0-beta3}, {@code 42.13}.
 * Missing parts count as 0 ({@code 42 == 42.0.0}); a non-numeric tail in a part is ignored ({@code 2b == 2}).
 * A prerelease sorts before its release, and prereleases sort {@code dev < alpha < beta < pre < rc}, then by
 * number ({@code beta < beta1 < beta2}); unknown names sort before all known ones, then by name.
 * {@code null} or {@code "unknown"} sorts before everything.
 */
public final class Version {
    private Version() {}

    private static final Pattern PRERELEASE = Pattern.compile("^([a-z]+)\\.?(\\d*)");

    /** -1, 0 or 1. */
    public static int compare(String v1, String v2) {
        boolean u1 = isUnknown(v1), u2 = isUnknown(v2);
        if (u1 || u2) return u1 == u2 ? 0 : (u1 ? -1 : 1);
        String[] a = split(v1.trim()), b = split(v2.trim());
        int c = compareCore(a[0], b[0]);
        if (c != 0) return c;
        return comparePrerelease(a[1], b[1]);
    }

    /** Only the numeric parts, prerelease ignored ({@code 3.0.0-beta3} equals {@code 3.0.0}). */
    public static int compareCore(String v1, String v2) {
        boolean u1 = isUnknown(v1), u2 = isUnknown(v2);
        if (u1 || u2) return u1 == u2 ? 0 : (u1 ? -1 : 1);
        String[] p1 = split(v1.trim())[0].split("\\."), p2 = split(v2.trim())[0].split("\\.");
        int n = Math.max(p1.length, p2.length);
        for (int i = 0; i < n; i++) {
            long x = i < p1.length ? leadingNumber(p1[i]) : 0, y = i < p2.length ? leadingNumber(p2[i]) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    /** {@code min <= v <= max}; a blank bound is open. */
    public static boolean inRange(String v, String min, String max) {
        if (!isBlank(min) && compare(v, min) < 0) return false;
        return isBlank(max) || compare(v, max) <= 0;
    }

    public static boolean isUnknown(String v) {
        return v == null || v.isBlank() || v.trim().equalsIgnoreCase("unknown");
    }

    private static String[] split(String v) {
        int dash = v.indexOf('-');
        return dash < 0 ? new String[] {v, ""} : new String[] {v.substring(0, dash), v.substring(dash + 1)};
    }

    private static long leadingNumber(String s) {
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i)) && i < 18) i++;
        return i == 0 ? 0 : Long.parseLong(s.substring(0, i));
    }

    private static int comparePrerelease(String p1, String p2) {
        boolean r1 = p1.isBlank(), r2 = p2.isBlank();
        if (r1 || r2) return r1 == r2 ? 0 : (r1 ? 1 : -1);
        String n1 = p1.toLowerCase(Locale.ROOT), n2 = p2.toLowerCase(Locale.ROOT);
        Matcher m1 = PRERELEASE.matcher(n1), m2 = PRERELEASE.matcher(n2);
        String name1 = m1.find() ? m1.group(1) : n1, name2 = m2.find() ? m2.group(1) : n2;
        int c = Integer.compare(rank(name1), rank(name2));
        if (c != 0) return c;
        c = name1.compareTo(name2);
        if (c != 0) return Integer.signum(c);
        long num1 = m1.hasMatch() && !m1.group(2).isEmpty() ? Long.parseLong(m1.group(2)) : -1;
        long num2 = m2.hasMatch() && !m2.group(2).isEmpty() ? Long.parseLong(m2.group(2)) : -1;
        return Long.compare(num1, num2);
    }

    private static int rank(String name) {
        return switch (name) {
            case "dev", "snapshot" -> 1;
            case "alpha", "a" -> 2;
            case "beta", "b" -> 3;
            case "pre", "preview" -> 4;
            case "rc" -> 5;
            default -> 0;
        };
    }

    static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
