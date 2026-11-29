package io.github.karl3uwu.zombud.devtools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.karl3uwu.zombud.Logger;
import io.github.karl3uwu.zombud.api.Callbacks;
import io.github.karl3uwu.zombud.api.DevAccess;
import io.github.karl3uwu.zombud.api.Env;

/**
 * Start-up of KRL DevTools, run once from {@link PreMain} (mod loaded at game start: launcher session, preload) or
 * {@link Main} (mod loaded with the game's mod list), whichever comes first.
 *
 * <p>The agent arguments come from {@link DevAccess}, which answers only when the user started the game with
 * {@code devtools=true} (or {@code "devtools": true} in {@code config.json}). Without it, the tools that need
 * arguments or Instrumentation (HTTP Lua API, Watches, lua_init_script, window_title) stay off.
 */
public final class DevTools {
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile Map<String, String> args = Map.of();
    /** True once DevAccess handed over the agent arguments. */
    private static volatile boolean granted;

    private DevTools() {}

    static boolean isStarted() {
        return started.get();
    }

    static void init() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        if (DevAccess.isEnabled()) {
            try {
                args = DevAccess.arguments();
                granted = true;
            } catch (SecurityException e) {
                Logger.error("[KRLDevTools] " + e.getMessage());
            }
        }
        logStatus();

        JavaStateDumper.init();
        WatchesAPI.init();
        startHttpServer();
    }

    /**
     * Logs whether developer access is on. {@link PreMain} runs before the game opens console.txt, so its lines only
     * reach the stdout console; {@link Main} calls this again so the state is in the game's log too.
     */
    static void logStatus() {
        if (granted) {
            Logger.info("[KRLDevTools] developer access is on (devtools=true): HTTP Lua API, Watches, lua_init_script"
                + " and window_title are available.");
        } else {
            Logger.warn("[KRLDevTools] developer access is off: start the game with devtools=true (or set "
                + "\"devtools\": true in ~/.krl_zombud/config.json, or use the launcher's Settings page). Until then "
                + "the HTTP Lua API, Watches, lua_init_script and window_title don't work.");
        }
    }

    /** An agent argument, or null (also when developer access is off). Read by patch advice, so public. */
    public static String argument(String key) {
        return key == null ? null : args.get(key);
    }

    private static void startHttpServer() {
        String hostValue    = argument("lua_server_host");
        String portValue    = argument("lua_server_port");
        String timeoutValue = argument("lua_task_timeout");

        if (!DevUtils.isBlank(portValue)) {
            try {
                int serverPort;
                boolean isRandomPort = false;
                if ("random".equalsIgnoreCase(portValue)) {
                    serverPort = 0; // 0 means random port
                    isRandomPort = true;
                    Logger.info("Using random port for HTTP server");
                } else {
                    serverPort = Integer.parseInt(portValue);
                    if (serverPort == 0) {
                        isRandomPort = true;
                        Logger.info("Using random port for HTTP server");
                    }
                }

                HttpServer.g_verbosity = Logger.getLevel();
                String bindHost = (!DevUtils.isBlank(hostValue)) ? hostValue : "127.0.0.1";
                HttpServer httpServer = new HttpServer(bindHost, serverPort, isRandomPort);
                httpServer.start();

                // Register hook to write the random port file on game init
                if (isRandomPort) {
                    Callbacks.onGameInitComplete.register(() -> {
                        HttpServer server = HttpServer.getInstance();
                        if (server != null && server.wasRandomPort()) {
                            writePortFile(server.getPort());
                        }
                    });
                }
            } catch (NumberFormatException e) {
                Logger.error("invalid server_port value: " + portValue);
            } catch (Exception e) {
                Logger.error("failed to start HTTP server: " + e.getMessage());
            }
        }

        if (!DevUtils.isBlank(timeoutValue)) {
            try {
                HttpServer.luaTaskTimeoutMs = Long.parseLong(timeoutValue);
                Logger.info("Lua task timeout set to " + HttpServer.luaTaskTimeoutMs + "ms");
            } catch (NumberFormatException e) {
                Logger.error("invalid lua_task_timeout value: " + timeoutValue);
            }
        }
    }

    private static void writePortFile(int port) {
        try {
            Path portFile = Path.of(Env.cacheDir(), "krlLuaAPI.txt");
            Files.writeString(portFile, String.valueOf(port));
            Logger.info("Wrote random API port " + port + " to " + portFile.toAbsolutePath());
        } catch (IOException e) {
            Logger.error("Failed to write port file: " + e.getMessage());
            Logger.printStackTrace(e);
        }
    }
}
