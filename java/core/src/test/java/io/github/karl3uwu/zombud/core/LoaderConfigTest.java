package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoaderConfigTest {
    @TempDir
    Path tmp;

    @Test
    void missingFile_defaultsOff_andSaveCreatesIt() throws IOException {
        Path f = tmp.resolve(".krl_zombud/config.json");
        LoaderConfig c = LoaderConfig.load(f);
        assertFalse(c.blockInvalidSignatures());
        c.setBlockInvalidSignatures(true);
        c.save();
        assertTrue(LoaderConfig.load(f).blockInvalidSignatures());
        assertEquals(f, LoaderConfig.defaultFile(tmp));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsTheAgentsOtherKeys() throws IOException {
        Path f = tmp.resolve("config.json");
        Files.writeString(f, "{\n  \"trusted_authors\": [76561198043849998],\n  \"preload_mods\": {\"X\": {\"infPath\": "
            + "\"C:\\\\mods\\\\X\\\\mod.info\", \"jarPath\": \"C:\\\\mods\\\\X\\\\x.jar\"}},\n  \"auto_fix_mod_order\": false\n}\n");
        LoaderConfig c = LoaderConfig.load(f);
        c.setBlockInvalidSignatures(true);
        c.save();
        Map<String, Object> back = Json.parseObject(Files.readString(f));
        assertEquals(List.of(76561198043849998L), back.get("trusted_authors"));
        assertEquals("C:\\mods\\X\\x.jar", ((Map<String, Object>) ((Map<String, Object>) back.get("preload_mods")).get("X")).get("jarPath"));
        assertEquals(false, back.get("auto_fix_mod_order"));
        assertEquals(true, back.get(LoaderConfig.BLOCK_INVALID_SIGNATURES));

        c.setBlockInvalidSignatures(false);
        c.save();
        assertFalse(LoaderConfig.load(f).blockInvalidSignatures());
    }

    @Test
    void devtools_defaultsOff_andIsKeptNextToTheOtherKeys() throws IOException {
        Path f = tmp.resolve("config.json");
        Files.writeString(f, "{\n  \"block_invalid_signatures\": true\n}\n");
        LoaderConfig c = LoaderConfig.load(f);
        assertFalse(c.devtools());
        c.setDevtools(true);
        c.save();
        LoaderConfig back = LoaderConfig.load(f);
        assertTrue(back.devtools());
        assertTrue(back.blockInvalidSignatures(), "other keys stay");
        assertEquals(true, Json.parseObject(Files.readString(f)).get(LoaderConfig.DEVTOOLS));
    }

    @Test
    void unreadableFile_isRefused_neverOverwritten() throws IOException {
        Path f = tmp.resolve("config.json");
        Files.writeString(f, "{ not json");
        assertThrows(IOException.class, () -> LoaderConfig.load(f));
        assertEquals("{ not json", Files.readString(f));
    }
}
