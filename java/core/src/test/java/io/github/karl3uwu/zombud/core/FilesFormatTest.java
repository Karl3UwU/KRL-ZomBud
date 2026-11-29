package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** mod.info, mods.txt, server .ini, libraryfolders.vdf, JSON. */
class FilesFormatTest {
    @TempDir
    Path tmp;

    @Test
    void modInfo() {
        ModInfo i = ModInfo.parse("""
            name=Better Things
            id=\\BetterThings
            require=\\ModA, ModB
            require=\\ModC
            loadModAfter=ModB
            incompatible=\\Bad
            versionMin=42.0
            poster=poster.png
            javaJarFile=media/java/a.jar
            KRLVersionMin=3.0.0
            javaJarFile1=media/java/b.jar
            KRLVersionMax1=2.9
            javaPkgName=com.example.better
            """);
        assertEquals("BetterThings", i.id());
        assertEquals("Better Things", i.displayName());
        assertEquals(List.of("ModA", "ModB", "ModC"), i.require());
        assertEquals(List.of("ModB"), i.loadModAfter());
        assertEquals(List.of("Bad"), i.incompatible());
        assertEquals("42.0", i.versionMin());
        assertEquals(2, i.jars().size());
        assertEquals("media/java/a.jar", i.jarFor("3.0.0").path());
        assertEquals("media/java/b.jar", i.jarFor("2.5").path());
        assertNull(i.jarFor("3.0.0-beta3"), "3.0.0-beta3 < 3.0.0 and > 2.9");
        assertFalse(i.madeForZombieBuddy());
    }

    @Test
    void modInfoWhatTheModsPanelShows() {
        ModInfo i = ModInfo.parse("""
            id=Shiny
            name=Shiny Things
            poster=poster.png
            poster=poster2.png
            icon=old.png
            icon=icon.png
            description=First part.<LINE>
            description= Second part.
            author=Someone
            url=https://example.com/shiny
            modversion=1.2
            category=QoL
            """);
        assertEquals(List.of("poster.png", "poster2.png"), i.posters());
        assertEquals("poster.png", i.poster());
        assertEquals("icon.png", i.icon(), "the last icon= counts");
        assertEquals("First part.<LINE> Second part.", i.description(), "description lines are appended");
        assertEquals("Someone", i.author());
        assertEquals("https://example.com/shiny", i.url());
        assertEquals("1.2", i.modVersion());
        assertEquals("QoL", i.category());
        ModInfo bare = ModInfo.parse("id=Bare\n");
        assertEquals(List.of(), bare.posters());
        assertNull(bare.poster());
        assertNull(bare.description());
    }

    @Test
    void imagesComeFromTheModInfoFolderThenCommon() throws Exception {
        Path folder = tmp.resolve("Shiny");
        Path v42 = Files.createDirectories(folder.resolve("42"));
        Path common = Files.createDirectories(folder.resolve("common"));
        Files.writeString(v42.resolve("poster.png"), "x");
        Files.writeString(common.resolve("icon.png"), "x");
        Files.writeString(common.resolve("poster.png"), "x");
        ModInfo info = ModInfo.parse("id=Shiny\nicon=icon.png\nposter=poster.png\nposter=missing.png\n");
        InstalledMod m = new InstalledMod("Shiny", info, folder, v42, common, "42", null, InstalledMod.Source.LOCAL);
        assertEquals(common.resolve("icon.png"), m.iconFile());
        assertEquals(List.of(v42.resolve("poster.png")), m.posterFiles(), "version folder first; missing files left out");
        ModInfo noIcon = ModInfo.parse("id=Shiny\nposter=poster.png\n");
        assertEquals(v42.resolve("poster.png"), new InstalledMod("Shiny", noIcon, folder, v42, common, "42", null,
            InstalledMod.Source.LOCAL).iconFile(), "no icon: the poster stands in");
        assertNull(m.asset(null));
        assertNull(m.asset("nope.png"));
    }

    @Test
    void gameModPresets() throws Exception {
        // the shape the game's Mods screen writes: favorites first, then Name:ids, ids with or without a backslash
        Path lua = Files.createDirectories(tmp.resolve("Zomboid").resolve("Lua"));
        Files.writeString(lua.resolve(ModPresets.FILE), """
            !fav!:\\CleanUI;ModB;
            Vanilla Plus:ZombieBuddy;zdk;CleanUI;zdk;
            Coi:\\86chevyCUCV;\\damnlib;
            Empty:
            :NoName;
            no separator line
            alpha:A;
            """);
        ModPresets.Result r = ModPresets.read(tmp.resolve("Zomboid"));
        assertEquals(List.of("alpha", "Coi", "Empty", "Vanilla Plus"), r.presets().stream().map(ModPresets.Preset::name).toList());
        assertEquals(List.of("ZombieBuddy", "zdk", "CleanUI"), r.preset("Vanilla Plus").mods(), "duplicates dropped");
        assertEquals(List.of("86chevyCUCV", "damnlib"), r.preset("Coi").mods(), "backslashes dropped");
        assertEquals(List.of(), r.preset("Empty").mods());
        assertEquals(java.util.Set.of("CleanUI", "ModB"), r.favorites());
        assertSame(ModPresets.Result.EMPTY, ModPresets.read(tmp.resolve("nowhere")));
        // "!fav!" only means favorites on the first line
        assertEquals(List.of("!fav!"), ModPresets.parse("X:a\n!fav!:b\n").presets().stream().map(ModPresets.Preset::name)
            .filter(n -> n.startsWith("!")).toList());
    }

    @Test
    void modInfoMadeForZombieBuddy() {
        assertTrue(ModInfo.parse("id=X\njavaJarFile=x.jar\njavaPkgName=a.b\nZBVersionMin=2.4.0\n").madeForZombieBuddy());
        assertTrue(ModInfo.parse("id=X\njavaJarFile=x.jar\nrequire=\\ZombieBuddy\n").madeForZombieBuddy());
        assertFalse(ModInfo.parse("id=X\njavaJarFile=x.jar\nZBVersionMin=2.4\nKRLVersionMin=3.0\n").madeForZombieBuddy());
        assertFalse(ModInfo.parse("id=X\nZBVersionMin=2.4\n").madeForZombieBuddy(), "no Java part, nothing to say");
    }

    @Test
    void modInfoInWindows1252() {
        byte[] b = "id=Caf\u00e9\nname=Caf\u00e9 mod\n".getBytes(java.nio.charset.Charset.forName("windows-1252"));
        assertEquals("Caf\u00e9", ModInfo.parse(ModInfo.decode(b)).id());
    }

    @Test
    void modsTxtReadAndWrite() throws Exception {
        String text = "VERSION = 1,\r\n\r\nmods\r\n{\r\n    mod = \\ModA,\r\n    mod = ModB,\r\n}\r\n\r\nmaps\r\n{\r\n    map = Muldraugh, KY,\r\n}\r\n";
        ModListFile f = ModListFile.parse(text);
        assertEquals(List.of("ModA", "ModB"), f.mods());
        assertEquals(List.of("Muldraugh, KY"), f.maps());
        assertEquals(f, ModListFile.parse(f.format()));
        assertTrue(f.format().contains("mod = \\ModB,"), "written in the Build 42 form");

        Path file = Fixture.write(tmp.resolve("mods.txt"), text);
        new ModListFile(List.of("ModA"), f.maps()).writeWithBackup(file);
        assertEquals(text, Files.readString(tmp.resolve("mods.txt.krl-bak")));
        assertEquals(List.of("ModA"), ModListFile.read(file).mods());
        assertEquals(List.of(), ModListFile.parse("VERSION = 1,\nmods\n{\n}\n").mods());
    }

    @Test
    void serverIni() {
        ServerIni s = ServerIni.parse("diddy", "# comment\nPVP=true\nMods=\\damnlib;\\ArmoredVests;;Plain\nWorkshopItems=3171167894;123;x\nMap=Muldraugh, KY\n");
        assertEquals(List.of("damnlib", "ArmoredVests", "Plain"), s.mods());
        assertEquals(List.of(3171167894L, 123L), s.workshopItems());
        assertEquals("Muldraugh, KY", s.map());
    }

    @Test
    void libraryFolders() throws Exception {
        String vdf = """
            "libraryfolders"
            {
            	"0"
            	{
            		"path"		"D:\\\\Steam"
            		"apps" { "108600" "123" }
            	}
            	"1"
            	{
            		"path"		"E:\\\\Games\\\\SteamLibrary"
            	}
            }
            """;
        assertEquals(List.of("D:\\Steam", "E:\\Games\\SteamLibrary"), SteamLibraries.parse(vdf));

        Path lib = tmp.resolve("lib");
        Path game = Files.createDirectories(lib.resolve("steamapps").resolve("common").resolve("ProjectZomboid"));
        Path other = Files.createDirectories(tmp.resolve("other").resolve("steamapps"));
        Fixture.write(lib.resolve("steamapps").resolve("libraryfolders.vdf"),
            "\"libraryfolders\" { \"0\" { \"path\" \"" + other.getParent().toString().replace("\\", "\\\\") + "\" } \"1\" { \"path\" \"Z:\\\\gone\" } }");
        assertEquals(List.of(lib.toAbsolutePath().normalize(), other.getParent().toAbsolutePath().normalize()),
            SteamLibraries.find(game, List.of()));
        assertNull(SteamLibraries.libraryOf(tmp.resolve("somewhere")));
    }

    @Test
    void json() {
        Map<String, Object> o = Json.parseObject("\uFEFF{\"a\": [1, 2.5, true, null, \"x\\n\\u00e9\"], \"b\": {}, \"big\": 76561198043849998}");
        assertEquals(java.util.Arrays.asList(1L, 2.5, true, null, "x\n\u00e9"), o.get("a"));
        assertEquals(76561198043849998L, o.get("big"));
        assertEquals(o, Json.parseObject(Json.write(o)));
        assertThrows(Json.ParseException.class, () -> Json.parse("{\"a\": }"));
        assertThrows(Json.ParseException.class, () -> Json.parse("[1] x"));
    }
}
