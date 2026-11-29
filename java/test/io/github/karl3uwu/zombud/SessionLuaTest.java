package io.github.karl3uwu.zombud;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;

/**
 * The bundled session.lua is in the jar's resources and compiles with the game's Lua compiler (Kahlua is on the
 * unitTest runtime class path through the game jar, not on its compile path, hence reflection).
 */
class SessionLuaTest {
    static Object compile(String code, String name) throws Throwable {
        Class<?> platform = Class.forName("se.krka.kahlua.j2se.J2SEPlatform");
        Object env = platform.getMethod("newTable").invoke(platform.getConstructor().newInstance());
        Class<?> table = Class.forName("se.krka.kahlua.vm.KahluaTable");
        Method load = Class.forName("se.krka.kahlua.luaj.compiler.LuaCompiler").getMethod("loadstring", String.class, String.class, table);
        try {
            return load.invoke(null, code, name, env);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @Test
    void scriptIsBundledAndCompiles() throws Throwable {
        String code = SessionLua.script();
        assertNotNull(code, "session.lua missing from resources");
        assertTrue(code.contains("KRLZomBud_SessionLua = true"));
        assertNotNull(compile(code, "session.lua"));
    }

    @Test
    void brokenLuaIsRejectedByTheSameCheck() {
        assertThrows(Throwable.class, () -> compile("function (", "x.lua"));
    }
}
