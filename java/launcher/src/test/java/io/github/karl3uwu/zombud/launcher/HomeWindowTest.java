package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The whole window built off screen (headless) from a fixture user folder: pages, cards, details. */
class HomeWindowTest {
    @TempDir
    Path tmp;

    @Test
    void packsSavesAndModDetailsFromAFixture() throws Exception {
        Path user = tmp.resolve("Zomboid");
        DiscoveryTest.write(user.resolve("Saves/Sandbox/Riverside_1/mods.txt"),
            "VERSION = 1,\nmods\n{\n    mod = \\Lib,\n    mod = Shiny,\n}\nmaps\n{\n}\n");
        DiscoveryTest.write(user.resolve("Lua/pz_modlist_settings.cfg"), "!fav!:Shiny;\nMy Pack:\\Shiny;Gone;\n");
        DiscoveryTest.write(user.resolve("mods/Lib/common/mod.info"), "id=Lib\nname=The Library\n");
        DiscoveryTest.write(user.resolve("mods/Shiny/42/mod.info"),
            "id=Shiny\nname=Shiny Things\nauthor=Someone\nmodversion=1.2\nrequire=\\Lib\ndescription=Makes things shiny.<LINE>Really.\n"
                + "url=https://example.com/shiny\n");
        Path game = tmp.resolve("game");
        HomeWindow.Context ctx = new HomeWindow.Context(LaunchCommand.parse(new String[] {"--", game.resolve("ProjectZomboid64.exe").toString()}),
            user, tmp.resolve("KRL"), user.resolve("KRL/sessions"), new LauncherLog(tmp.resolve("KRL/launcher.log")),
            () -> "42.22.2", () -> "0.1.0-alpha", List.of(), tmp.resolve("mod_approvals.json"), null);
        HomeWindow home = new HomeWindow(ctx);
        JComponent[] root = new JComponent[1];
        SwingUtilities.invokeAndWait(() -> root[0] = home.preview("", true));

        List<HomeWindow.Pack> packs = home.previewPacks();
        assertTrue(packs.stream().anyMatch(p -> p.name().equals("My Pack") && p.source().equals(HomeWindow.FROM_GAME_PRESET)),
            "the game's preset is a mod pack");
        assertTrue(texts(root[0]).contains("My Pack"), "and has a card");

        SwingUtilities.invokeAndWait(() -> home.openPack(packs.stream().filter(p -> p.name().equals("My Pack")).findFirst().orElseThrow()));
        ModBrowser b = home.previewDetailBrowser();
        assertEquals(List.of("Lib", "Shiny", "Gone"), ids(b), "load order: Lib (Shiny requires it, added) first");
        SwingUtilities.invokeAndWait(() -> b.select("Shiny"));
        String shown = String.join("\n", texts(b));
        assertTrue(shown.contains("Shiny Things") && shown.contains("by Someone") && shown.contains("version 1.2"), shown);
        assertTrue(shown.contains("★ favorite in game"), "starred in the game's Mods screen");
        assertTrue(shown.contains("The Library  (Lib)"), "its dependency, installed");

        SwingUtilities.invokeAndWait(() -> home.openSave(home.previewFound().save("Sandbox/Riverside_1")));
        assertEquals(List.of("Lib", "Shiny"), ids(home.previewDetailBrowser()));

        SwingUtilities.invokeAndWait(() -> home.showPage(HomeWindow.MODS));
        assertEquals(List.of("Shiny", "Lib"), ids(home.previewLibrary()).stream().sorted(java.util.Comparator.reverseOrder()).toList(),
            "the library lists every installed mod");
    }

    private static List<String> ids(ModBrowser b) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < b.modList().getModel().getSize(); i++) out.add(b.modList().getModel().getElementAt(i).id());
        return out;
    }

    /** Every label's text under {@code c} (HTML tags and entities stripped). */
    static List<String> texts(Component c) {
        List<String> out = new ArrayList<>();
        if (c instanceof JLabel l && l.getText() != null) {
            out.add(l.getText().replaceAll("<[^>]+>", "").replace("&nbsp;", " ").replace("&amp;", "&"));
        }
        if (c instanceof Container k) for (Component child : k.getComponents()) out.addAll(texts(child));
        return out;
    }
}
