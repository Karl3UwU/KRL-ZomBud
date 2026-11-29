package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.karl3uwu.zombud.core.LoaderConfig;

/** The Settings page, built off screen (headless) inside the whole window, writing the loader's config.json. */
class SettingsPageTest {
    @TempDir
    Path tmp;

    private HomeWindow window(Path approvals) {
        Path user = tmp.resolve("Zomboid");
        Path game = tmp.resolve("game");
        return new HomeWindow(new HomeWindow.Context(
            LaunchCommand.parse(new String[] {"--", game.resolve("ProjectZomboid64.exe").toString()}),
            user, tmp.resolve("KRL"), user.resolve("KRL/sessions"), new LauncherLog(tmp.resolve("KRL/launcher.log")),
            () -> "42.22.2", () -> "0.1.0-alpha", List.of(), approvals, null));
    }

    @Test
    void settingsPage_inSidebar_togglePersistsWhereTheAgentReadsIt() throws Exception {
        Path krlZombud = Files.createDirectories(tmp.resolve(".krl_zombud"));
        Path config = krlZombud.resolve("config.json");
        Files.writeString(config, "{\n  \"trusted_authors\": [76561198043849998],\n  \"preload_mods\": {}\n}\n");
        HomeWindow home = window(krlZombud.resolve("mod_approvals.json"));
        JComponent[] root = new JComponent[1];
        SwingUtilities.invokeAndWait(() -> root[0] = home.preview("", true));
        assertEquals(config, home.configFile(), "next to mod_approvals.json, in ~/.krl_zombud");

        List<String> labels = HomeWindowTest.texts(root[0]);
        assertTrue(labels.contains("Settings"), "page title");
        assertTrue(labels.stream().anyMatch(t -> t.startsWith("For people who worry about accepting one by mistake")), labels.toString());

        SettingsPage page = home.previewSettings();
        SwingUtilities.invokeAndWait(() -> home.showPage(HomeWindow.SETTINGS));
        assertEquals(SettingsPage.BLOCK_INVALID_LABEL, page.blockInvalidCheckBox().getText());
        assertEquals("Hard-block mods with an invalid signature", page.blockInvalidCheckBox().getText());
        assertFalse(page.blockInvalidCheckBox().isSelected(), "off by default");
        assertTrue(page.blockInvalidCheckBox().isEnabled());

        SwingUtilities.invokeAndWait(() -> page.blockInvalidCheckBox().doClick());
        assertTrue(LoaderConfig.load(config).blockInvalidSignatures());
        String json = Files.readString(config);
        assertTrue(json.contains("\"block_invalid_signatures\": true"), json);
        assertTrue(json.contains("76561198043849998"), "the agent's other keys are kept: " + json);

        // a new window reads it back
        HomeWindow again = window(krlZombud.resolve("mod_approvals.json"));
        SwingUtilities.invokeAndWait(() -> again.preview("", true));
        assertTrue(again.previewSettings().blockInvalidCheckBox().isSelected());

        SwingUtilities.invokeAndWait(() -> again.previewSettings().blockInvalidCheckBox().doClick());
        assertFalse(LoaderConfig.load(config).blockInvalidSignatures());
    }

    @Test
    void devtoolsToggle_offByDefault_writesDevtoolsKey() throws Exception {
        Path krlZombud = Files.createDirectories(tmp.resolve(".krl_zombud"));
        Path config = krlZombud.resolve("config.json");
        Files.writeString(config, "{\n  \"block_invalid_signatures\": true\n}\n");
        HomeWindow home = window(krlZombud.resolve("mod_approvals.json"));
        SwingUtilities.invokeAndWait(() -> home.preview("", true));
        SettingsPage page = home.previewSettings();
        assertEquals(SettingsPage.DEVTOOLS_LABEL, page.devtoolsCheckBox().getText());
        assertFalse(page.devtoolsCheckBox().isSelected(), "off by default");

        SwingUtilities.invokeAndWait(() -> page.devtoolsCheckBox().doClick());
        LoaderConfig back = LoaderConfig.load(config);
        assertTrue(back.devtools());
        assertTrue(back.blockInvalidSignatures(), "the other setting is untouched");

        SwingUtilities.invokeAndWait(() -> page.devtoolsCheckBox().doClick());
        assertFalse(LoaderConfig.load(config).devtools());
    }

    @Test
    void unreadableConfig_disablesTheToggle_andKeepsTheFile() throws Exception {
        Path krlZombud = Files.createDirectories(tmp.resolve(".krl_zombud"));
        Path config = krlZombud.resolve("config.json");
        Files.writeString(config, "{ broken");
        HomeWindow home = window(krlZombud.resolve("mod_approvals.json"));
        SwingUtilities.invokeAndWait(() -> home.preview("", true));
        assertFalse(home.previewSettings().blockInvalidCheckBox().isEnabled());
        assertFalse(home.previewSettings().devtoolsCheckBox().isEnabled());
        assertTrue(home.previewSettings().statusText().startsWith("Can't change settings"));
        assertEquals("{ broken", Files.readString(config));
    }
}
