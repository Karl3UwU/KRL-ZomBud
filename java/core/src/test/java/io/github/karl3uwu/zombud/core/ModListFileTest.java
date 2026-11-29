package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** mods.txt in every layout the game and players write, the guarded removal, and corrupt-input hardening in core. */
class ModListFileTest {
    @TempDir
    Path tmp;

    @Test
    void singleLineForm() {
        ModListFile f = ModListFile.parse("VERSION = 1,\nmods { mod = \\ModA, mod = ModB, }\nmaps { map = Muldraugh, KY, map = Riverside, KY, }\n");
        assertEquals(List.of("ModA", "ModB"), f.mods());
        assertEquals(List.of("Muldraugh, KY", "Riverside, KY"), f.maps());
    }

    @Test
    void multiLineForm() {
        ModListFile f = ModListFile.parse("VERSION = 1,\r\n\r\nmods\r\n{\r\n    mod = \\ModA,\r\n    mod = ModB,\r\n}\r\n\r\n"
            + "maps\r\n{\r\n    map = Muldraugh, KY,\r\n}\r\n");
        assertEquals(List.of("ModA", "ModB"), f.mods());
        assertEquals(List.of("Muldraugh, KY"), f.maps());
        assertEquals(f, ModListFile.parse(f.format()));
    }

    @Test
    void oddWhitespaceAndMixedLayout() {
        ModListFile f = ModListFile.parse("VERSION=1,\nMODS{\tMOD=\\\\ModA ,mod   =   Mod B,\n\n  mod=ModC\nmod = ModA,,\r"
            + "mod =   ,}\nmaps{map=Muldraugh, KY}");
        assertEquals(List.of("ModA", "Mod B", "ModC"), f.mods(), "duplicates and empty entries dropped, inner space kept");
        assertEquals(List.of("Muldraugh, KY"), f.maps());
        assertEquals(List.of(), ModListFile.parse("mods{}").mods());
        assertEquals(List.of(), ModListFile.parse("").mods());
    }

    @Test
    void removeModFromSingleLineFile() throws Exception {
        String text = "VERSION = 1,\nmods { mod = \\ModA, mod = ModB, mod = \\ModC, }\nmaps { map = Muldraugh, KY, }\n";
        Path file = Files.writeString(tmp.resolve("mods.txt"), text);
        ModListFile after = ModListFile.removeMod(file, "\\ModB");
        assertEquals(List.of("ModA", "ModC"), after.mods());
        assertEquals(List.of("ModA", "ModC"), ModListFile.read(file).mods());
        assertEquals(List.of("Muldraugh, KY"), ModListFile.read(file).maps());
        assertEquals(text, Files.readString(tmp.resolve("mods.txt.krl-bak")), "backup of the original");
    }

    @Test
    void removeModRefusesAndLeavesTheFileAlone() throws Exception {
        String text = "mods {\n mod = ModA,\n}\n";
        Path file = Files.writeString(tmp.resolve("mods.txt"), text);
        assertThrows(IOException.class, () -> ModListFile.removeMod(file, "NotThere"));
        assertThrows(IOException.class, () -> ModListFile.removeMod(file, "  "));
        // an entry that can't be an id: the file was misread, so nothing is written
        String odd = "mods {\n mod = A {weird,\n mod = B,\n}\n";
        Path oddFile = Files.writeString(tmp.resolve("odd.txt"), odd);
        assertThrows(IOException.class, () -> ModListFile.removeMod(oddFile, "B"));
        assertEquals(text, Files.readString(file));
        assertEquals(odd, Files.readString(oddFile));
        assertFalse(Files.exists(tmp.resolve("mods.txt.krl-bak")));
        assertFalse(Files.exists(tmp.resolve("odd.txt.krl-bak")));
    }

    @Test
    void hugeJarIndexSkipsOnlyThatKey() {
        ModInfo i = ModInfo.parse("id=Big\nname=Big\njavaJarFile99999999999999999999=media/java/x.jar\njavaJarFile=media/java/a.jar\n");
        assertEquals("Big", i.id());
        assertEquals(1, i.jars().size());
        assertEquals("media/java/a.jar", i.jars().get(0).path());
    }

    @Test
    void corruptIndexIsDroppedNotAllocated() throws Exception {
        Path bin = tmp.resolve("mod-index.bin");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(bin))) {
            out.writeInt(0x4B524C31);
            out.writeInt(1);
            out.writeUTF("C:\\x\\mod.info");
            out.writeLong(1);
            out.writeLong(1);
            out.writeInt(Integer.MAX_VALUE); // would be a 2 GB array
        }
        assertEquals(0, ModScanner.Index.load(bin).size());
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(bin))) {
            out.writeInt(0x4B524C31);
            out.writeInt(-5);
        }
        assertEquals(0, ModScanner.Index.load(bin).size());

        // a good index still round-trips
        Path info = Files.writeString(tmp.resolve("mod.info"), "id=A\n", StandardCharsets.UTF_8);
        ModScanner.Index idx = new ModScanner.Index();
        assertEquals("id=A\n", idx.text(info));
        idx.save(bin);
        ModScanner.Index again = ModScanner.Index.load(bin);
        assertEquals(1, again.size());
        assertEquals("id=A\n", again.text(info));
        assertEquals(1, again.hits());
    }
}
