package io.github.karl3uwu.zombud.api;

import java.lang.instrument.Instrumentation;
import java.util.Map;

import io.github.karl3uwu.zombud.DevAccessGate;

/**
 * Privileged access for the KRL DevTools mod (mod id {@code KRLDevTools}), and nothing else.
 *
 * <p>Both methods throw {@link SecurityException} unless
 * <ol>
 *   <li>the user turned developer access on: agent argument {@code devtools=true}, or {@code "devtools": true} in
 *       {@code ~/.krl_zombud/config.json} (the launcher's Settings page has a toggle); off by default, read once at
 *       game start, and</li>
 *   <li>the class calling the method was loaded from the jar of the mod with id {@code KRLDevTools}.</li>
 * </ol>
 * Each grant is written to the log once per calling class. Call these from the mod's own classes, not from patch
 * advice (advice code is copied into the game class, which then counts as the caller), and don't hand the results to
 * other mods.
 *
 * <p>This is defence in depth, not a sandbox: see doc/SecurityModel.md.
 */
public final class DevAccess {
    /** The only mod id these methods answer. */
    public static final String MOD_ID = DevAccessGate.DEVTOOLS_MOD_ID;

    private DevAccess() {}

    /** The agent's {@link Instrumentation} (retransform classes, add transformers). */
    public static Instrumentation instrumentation() {
        return DevAccessGate.instrumentation();
    }

    /** The agent arguments of this run, read-only ({@code -javaagent:KRLZomBud.jar=key=value,...}). */
    public static Map<String, String> arguments() {
        return DevAccessGate.arguments();
    }

    /** Whether the user turned developer access on for this run. Any mod may ask; it grants nothing. */
    public static boolean isEnabled() {
        return DevAccessGate.isEnabled();
    }
}
