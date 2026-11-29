package io.github.karl3uwu.zombud;
import io.github.karl3uwu.zombud.api.ZomBud;
import io.github.karl3uwu.zombud.api.Callbacks;
import io.github.karl3uwu.zombud.api.Reflect;
import io.github.karl3uwu.zombud.api.Exposer;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.karl3uwu.zombud.AgentConflicts;
import io.github.karl3uwu.zombud.ModIdentity;
import io.github.karl3uwu.zombud.frontend.ModApprovalFrontends;
import zombie.core.Core;

public class Agent {
    /**
     * Agent arguments of the current run (see {@link LoaderContext#arguments}), read-only. Package-private: mods
     * read them only through {@link io.github.karl3uwu.zombud.api.DevAccess} (KRL DevTools).
     */
    static Map<String, String> arguments() {
        return Collections.unmodifiableMap(LoaderContext.current().arguments);
    }

    /** Agent option that turns on {@link io.github.karl3uwu.zombud.api.DevAccess} (also {@code config.json}). */
    static final String ARG_DEVTOOLS = "devtools";

    private static final AtomicBoolean initialized = new AtomicBoolean(false);
    private static final ClassLoader _systemLoader = ClassLoader.getSystemClassLoader();

    public static void premain(String agentArgs, Instrumentation inst) {
        if (!initialized.compareAndSet(false, true)) {
            Logger.warn(ModIdentity.DISPLAY_NAME + " agent already installed; ignoring duplicate -javaagent entry.");
            return;
        }

        Logger.info("activating " + ZomBud.getFullVersionString());
        warnAboutOtherAgentJars();
        LoaderContext ctx = LoaderContext.start(inst);
        Map<String, String> arguments = ctx.arguments;
        Reflect.init(inst);

        if (!Utils.isBlank(agentArgs)) {
            String[] args = agentArgs.split(",");
            for (String arg : args) {
                String[] kv = arg.split("=", 2);
                String key = kv[0].toLowerCase();
                String value = (kv.length > 1) ? kv[1] : "";

                arguments.put(key, value);
            }
        }

        // prop_prefix=<p> copies -D<p>.key=value system properties into the arguments.
        // A bare "prop_prefix" (no value) uses the default prefix "krl".
        String propPrefix = arguments.containsKey("prop_prefix")
            ? (Utils.isBlank(arguments.get("prop_prefix")) ? ModIdentity.PROP_PREFIX : arguments.get("prop_prefix").trim())
            : null;
        if (!Utils.isBlank(propPrefix)) {
            final String propertyPrefix = propPrefix.endsWith(".") ? propPrefix : propPrefix + ".";
            // Snapshot property names to avoid ConcurrentModificationException; null values skipped.
            System.getProperties().stringPropertyNames().stream()
                .filter(key -> key.startsWith(propertyPrefix))
                .forEach(key -> {
                    String value = System.getProperty(key);
                    if (value != null) {
                        arguments.put(key.substring(propertyPrefix.length()), value);
                    }
                });
        }

        // ~/.zombie_buddy -> ~/.krl_zombud, once, before anything reads the config dir.
        if (Utils.isBlank(arguments.get("config_dir"))) {
            ConfigDirMigration.migrate(ConfigDirMigration.legacyDefaultDir(), ConfigDirMigration.defaultDir());
        }
        // Fix the config dir now: config, approvals and author keys are always read from here in this run.
        Logger.debug("config dir: " + ctx.configDir());

        // KRL_VERBOSITY (read once by Logger) overrides the verbosity argument; both set the Logger level.
        Integer envLevel = Logger.envLevel();
        if (envLevel != null) {
            ctx.verbosity = envLevel;
            Logger.setLevel(ctx.verbosity);
            Logger.info("set Loader verbosity to " + ctx.verbosity + " from " + ModIdentity.ENV_VERBOSITY + " environment variable");
        } else if (arguments.containsKey("verbosity")) {
            try {
                ctx.verbosity = Integer.parseInt(arguments.get("verbosity"));
                Logger.setLevel(ctx.verbosity);
                Logger.info("set verbosity to " + ctx.verbosity);
            } catch (NumberFormatException e) {
                Logger.error("invalid verbosity value: " + arguments.get("verbosity"));
            }
        }

        // Shift held while the display is created forces the Java mod approval dialog. Registered here, before the
        // bundled and other patch jars load, so it runs first (it used to be in Loader's static initializer, which
        // ran at the setPolicy call just below).
        Callbacks.onDisplayCreate.register(ModApprovals::checkShiftKey);

        // Java mod loading policy for unknown/changed JARs.
        // Values: prompt (default), deny-new, allow-all
        // Always lock, even if no arg was passed, so a later-loading Java mod
        // can't be the first to call ModApprovals.setPolicy().
        ModApprovals.setPolicy(arguments.getOrDefault("policy", "prompt"));

        // When false, a missing .zbs sidecar is treated like an invalid signature (except policy=allow-all skips ZBS).
        ctx.allowUnsignedMods = Boolean.parseBoolean(arguments.getOrDefault("allow_unsigned_mods", "true"));
        Logger.info("allow_unsigned_mods=" + ctx.allowUnsignedMods);

        // Java mod UI: auto (default), swing (Swing batch + TinyFD per-mod), tinyfd, console (stdin/headless).
        ModApprovals.configureApprovalFrontend(arguments.getOrDefault("frontend", ModApprovalFrontends.ARG_AUTO));

        String basePkg = Agent.class.getPackage().getName();
        Exposer.exposeAnnotatedClasses(basePkg);
        Exposer.exposeAnnotatedClasses(ZomBud.class.getPackage().getName());

        JarLoader.loadResourceJar(JarLoader.BUNDLED_PATCHES_JAR, basePkg + ".patches", Loader.Phase.PREMAIN);
        if (arguments.containsKey("experimental")) {
            Logger.warn(EXPERIMENTAL_MOVED);
        }

        if( arguments.containsKey("patches_jar")) {
            // Support multiple JARs separated by semicolon
            // Each entry must be in format <path>:<package_name>
            List<PatchesJarEntry> patchesJarEntries = new ArrayList<>();
            String[] entries = arguments.get("patches_jar").split(";");
            for (String entry : entries) {
                entry = entry.trim();
                if (!entry.isEmpty()) {
                    int separator = entry.lastIndexOf(':');
                    if (separator <= 0 || separator >= entry.length() - 1) {
                        Logger.error("patches_jar entry must be in format <path>:<package_name>, got: " + entry);
                        continue;
                    }
                    String jarPath = entry.substring(0, separator).trim();
                    String packageName = entry.substring(separator + 1).trim();
                    if (jarPath.isEmpty() || packageName.isEmpty()) {
                        Logger.error("patches_jar entry must have non-empty path and package name, got: " + entry);
                        continue;
                    }
                    patchesJarEntries.add(new PatchesJarEntry(jarPath, packageName));
                }
            }

            for (PatchesJarEntry entry : patchesJarEntries) {
                JarLoader.loadJar(entry.jarPath, entry.packageName, null, Loader.Phase.PREMAIN);
            }
        }
        
        // Register onGameInitComplete hooks based on arguments
        if (arguments().containsKey("exit_after_game_init")) {
            Callbacks.onGameInitComplete.register(Agent::exitOnGameInitComplete);
        }

        if (arguments.containsKey("expose_classes")) {
            for (String className : parseClassNames(arguments.get("expose_classes"))) {
                Exposer.exposeClass(className);
            }
        }

        Loader.initConfig();
        // Invalid .zbs signatures: hard-block (true) or allow an explicit "load anyway as unsigned" (false, default).
        // The launcher's Settings page writes config.json; the agent argument can only make it stricter.
        ctx.blockInvalidSignatures = Boolean.parseBoolean(arguments.getOrDefault("block_invalid_signatures", "false"))
            || ctx.config.block_invalid_signatures();
        Logger.info("block_invalid_signatures=" + ctx.blockInvalidSignatures);
        // DevAccess (Instrumentation and the arguments for the KRL DevTools mod): off unless asked for.
        ctx.devtoolsEnabled = Boolean.parseBoolean(arguments.getOrDefault(ARG_DEVTOOLS, "false"))
            || ctx.config.devtools();
        if (ctx.devtoolsEnabled) {
            Logger.info("devtools=true: the " + DevAccessGate.DEVTOOLS_MOD_ID + " mod may use DevAccess");
        }
        Logger.info("Agent installed.");

        Logger.debug("system classloader: " + _systemLoader);
        Logger.debug("Agent  classloader: " + Agent.class.getClassLoader());
        Logger.debug("KRL    classloader: " + ZomBud.class.getClassLoader());

        // Session mode (launcher session file) replaces the preload list and the in-game Java loading path.
        if (!SessionLoader.premain(LoaderContext.current())) {
            PreloadMods.loadAll();
        }
        LoaderContext.current().patchReport().publish();
        Reflect.clearCaches();
    }

    /** Logs a warning when upstream ZombieBuddy.jar (or another copy) is also on the class path. */
    private static void warnAboutOtherAgentJars() {
        try {
            var locations = AgentConflicts.agentClassLocations(_systemLoader);
            for (String line : AgentConflicts.describeConflict(locations, Agent.class.getResource("Agent.class"))) {
                Logger.warn(line);
            }
        } catch (Throwable t) {
            Logger.debug("agent conflict check failed: " + t);
        }
    }

    static List<String> parseClassNames(String value) {
        List<String> classes = new ArrayList<>();
        for (String className : value.split(";")) {
            className = className.trim();
            if (!className.isEmpty()) {
                classes.add(className);
            }
        }
        return classes;
    }

    /** Logged when the removed {@code experimental} option is given. */
    static final String EXPERIMENTAL_MOVED = "The 'experimental' option no longer does anything: the experimental "
        + "developer tools moved to the separate KRL DevTools mod (mod id " + DevAccessGate.DEVTOOLS_MOD_ID + "). "
        + "Enable that mod and start the game with devtools=true (or set \"devtools\": true in config.json). "
        + "See doc/CommandLine.md.";

    static int getArgInt(String key, int defaultVal) {
        String v = arguments().get(key);
        if (v == null) return defaultVal;
        try { return Integer.parseInt(v.trim()); }
        catch (NumberFormatException e) { return defaultVal; }
    }

    /** The config directory of this run, fixed at premain (see {@link LoaderContext#configDir()}). */
    public static Path configDir() {
        return LoaderContext.current().configDir();
    }

    /** Called from Callbacks when exit_after_game_init was requested. */
    private static void exitOnGameInitComplete() {
        if (arguments().containsKey("exit_after_game_init")) {
            Logger.info("Exiting after game init as requested.");
            Core.getInstance().quit();
        }
    }
    
    private static class PatchesJarEntry {
        final Path jarPath;
        final String packageName;
        
        PatchesJarEntry(String jarPath, String packageName) {
            this.jarPath = Path.of(jarPath);
            this.packageName = packageName;
        }
    }

}
