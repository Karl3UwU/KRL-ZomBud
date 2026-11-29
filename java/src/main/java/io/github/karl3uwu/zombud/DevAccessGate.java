package io.github.karl3uwu.zombud;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;

import io.github.karl3uwu.zombud.api.DevAccess;

/**
 * The checks behind {@link DevAccess}. A grant needs both:
 * <ol>
 *   <li>the user turned it on: agent argument {@code devtools=true} or {@code "devtools": true} in
 *       {@code config.json} (read once at premain), and</li>
 *   <li>the calling class was defined from the jar of the loaded mod with id {@link #DEVTOOLS_MOD_ID}. The caller is
 *       found with a {@link StackWalker}; the loader records which jar each mod class came from when it defines it
 *       ({@link LoaderContext#definedClasses}), or by the jar's own class loader for jars that get one.</li>
 * </ol>
 * Anything else gets a {@link SecurityException}. Each grant is logged once per caller class.
 *
 * <p>Defence in depth, not a sandbox: a Java mod runs with the game's full rights and can reach loader internals
 * through reflection anyway. This keeps the privileged handles off the documented surface, so no mod gets them by
 * accident or by a plain method call.
 */
public final class DevAccessGate {
    /** The only mod id that {@link DevAccess} answers. */
    public static final String DEVTOOLS_MOD_ID = "KRLDevTools";

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private DevAccessGate() {}

    /** The agent's {@link Instrumentation}; throws {@link SecurityException} unless the caller may have it. */
    public static Instrumentation instrumentation() {
        LoaderContext lc = LoaderContext.current();
        check(lc, callerClass(), "instrumentation");
        return lc.instrumentation;
    }

    /** A read-only view of the agent arguments; throws {@link SecurityException} unless the caller may have it. */
    public static Map<String, String> arguments() {
        LoaderContext lc = LoaderContext.current();
        check(lc, callerClass(), "arguments");
        return Collections.unmodifiableMap(lc.arguments);
    }

    /** Whether the user turned DevAccess on for this run (says nothing about who may use it). */
    public static boolean isEnabled() {
        return LoaderContext.current().devtoolsEnabled;
    }

    /** The first class on the stack that is neither this class nor {@link DevAccess}. */
    static Class<?> callerClass() {
        return WALKER.walk(frames -> frames
            .<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
            .filter(c -> c != DevAccessGate.class && c != DevAccess.class)
            .findFirst()
            .orElse(null));
    }

    static void check(LoaderContext lc, Class<?> caller, String what) {
        String callerName = caller != null ? caller.getName() : "<unknown>";
        if (!lc.devtoolsEnabled) {
            throw new SecurityException("DevAccess." + what + "() refused for " + callerName + ": developer access is "
                + "off. Start the game with devtools=true (or set \"devtools\": true in "
                + lc.configDir().resolve(Config.JSON_FILE_NAME) + ") to let the " + DEVTOOLS_MOD_ID + " mod use it.");
        }
        String modId = modIdOf(lc, caller);
        if (!DEVTOOLS_MOD_ID.equals(modId)) {
            throw new SecurityException("DevAccess." + what + "() refused for " + callerName + " ("
                + (modId != null ? "mod " + modId : "not a loaded mod's class") + "): only the " + DEVTOOLS_MOD_ID
                + " mod may use it.");
        }
        if (lc.devAccessLogged.add(what + " " + callerName)) {
            Logger.warn("DevAccess: granted " + what + " to " + modId + " (" + callerName + ")");
        }
    }

    /** Id of the loaded mod whose jar defined {@code c}; null for agent classes, bundled jars and unknown classes. */
    static String modIdOf(LoaderContext lc, Class<?> c) {
        if (c == null) {
            return null;
        }
        Path jar = lc.definedClasses.get(c);
        if (jar == null) {
            ClassLoader cl = c.getClassLoader();
            if (cl != null && cl != ModJarInjector.parentLoader()) {
                for (Map.Entry<Path, ClassLoader> e : lc.modLoaders.entrySet()) {
                    if (e.getValue() == cl) {
                        jar = e.getKey();
                        break;
                    }
                }
            }
        }
        if (jar == null || lc.bundledJars.contains(jar) || lc.disabledJars.contains(jar)) {
            return null;
        }
        return lc.jarModIds.get(jar);
    }
}
