package io.github.karl3uwu.zombud;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.karl3uwu.zombud.api.Callbacks;

/**
 * Runs the bundled {@code session.lua} in launcher sessions: stage markers, the mods menus' note and the
 * "continue" intent, without needing the KRLZomBud mod enabled. It runs after the game exposes its Java API to Lua
 * ({@link Callbacks#afterExposeAll}, also after every Lua reset), before the game's Lua files load, so it only
 * registers event handlers.
 */
public final class SessionLua {
    private SessionLua() {}

    static final String RESOURCE = "session.lua";
    private static final AtomicBoolean registered = new AtomicBoolean();
    private static final AtomicBoolean intentTaken = new AtomicBoolean();

    /** Called from session premain. */
    static void register() {
        if (registered.compareAndSet(false, true)) {
            Callbacks.afterExposeAll.register(SessionLua::run);
        }
    }

    /** The script's text, or null when it isn't in the jar. */
    static String script() {
        try (InputStream in = SessionLua.class.getResourceAsStream(RESOURCE)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void run() {
        String code = script();
        if (code == null) {
            Logger.error("Session mode: " + RESOURCE + " missing from the agent jar");
            return;
        }
        try {
            var env = zombie.Lua.LuaManager.env;
            var thread = zombie.Lua.LuaManager.thread;
            if (env == null || thread == null) {
                Logger.warn("Session mode: Lua is not ready, " + RESOURCE + " not run");
                return;
            }
            var closure = se.krka.kahlua.luaj.compiler.LuaCompiler.loadstring(code, "KRLZomBud/" + RESOURCE, env);
            var coroutine = thread.getCurrentCoroutine();
            int top = coroutine.getTop();
            try {
                thread.call(closure, null, null, null);
            } finally {
                coroutine.setTop(top);
            }
            Logger.info("Session mode: " + RESOURCE + " loaded");
        } catch (Throwable t) {
            Logger.error("Session mode: " + RESOURCE + " failed: " + t);
        }
    }

    /** The session's intent the first time it's asked for in this game process, else null. */
    public static io.github.karl3uwu.zombud.session.Session.Intent takeIntent() {
        var s = SessionLoader.session();
        if (s == null || !SessionLoader.controlsMods() || !intentTaken.compareAndSet(false, true)) return null;
        return s.intent();
    }
}
