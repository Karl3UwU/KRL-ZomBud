package io.github.karl3uwu.zombud.launcher;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.swing.JLabel;
import javax.swing.plaf.basic.BasicHTML;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Image waiters, link schemes, plain labels, mod set names, the hash cache, bad session files, latestSave.ini. */
class LauncherHardeningTest {
    @TempDir
    Path tmp;

    @Test
    void everyWaiterForALoadingImageIsRepainted() throws Exception {
        Path png = tmp.resolve("icon.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", png.toFile());
        CountDownLatch busy = new CountDownLatch(2), release = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) { // hold both loader threads so the two requests overlap
            ModImages.POOL.execute(() -> {
                busy.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(busy.await(10, TimeUnit.SECONDS));
        CountDownLatch repainted = new CountDownLatch(2);
        String key = png + "|test-waiters";
        ModImages.request(key, png, 4, 4, ModImages.Fit.COVER, repainted::countDown);
        ModImages.request(key, png, 4, 4, ModImages.Fit.COVER, repainted::countDown);
        release.countDown();
        assertTrue(repainted.await(10, TimeUnit.SECONDS), "both components that asked get their repaint");
    }

    @Test
    void onlyWebAndSteamLinksAreClickable() {
        assertEquals("https://example.com/mod", ModDetailPanel.safeLink("  https://example.com/mod "));
        assertEquals("HTTP://example.com", ModDetailPanel.safeLink("HTTP://example.com"));
        assertEquals("steam://url/CommunityFilePage/123", ModDetailPanel.safeLink("steam://url/CommunityFilePage/123"));
        for (String bad : new String[] {"file:///C:/Windows/System32/calc.exe", "C:\\Windows\\notepad.exe",
            "javascript:alert(1)", "ms-settings:privacy", "\\\\server\\share\\x.exe", "example.com", "https://", "steam:",
            "http:relative", "http://exa mple.com", "", null}) {
            assertNull(ModDetailPanel.safeLink(bad), String.valueOf(bad));
        }
    }

    @Test
    void modTextIsNeverRenderedAsHtml() {
        String evil = "<html><img src='http://example.com/x.png'>";
        JLabel plain = Widgets.plain(evil);
        assertEquals(evil, plain.getText());
        assertNull(plain.getClientProperty(BasicHTML.propertyKey), "no HTML view");
        assertNull(Widgets.link(evil, () -> { }).getClientProperty(BasicHTML.propertyKey));
        JLabel normal = new JLabel(evil);
        assertNotNull(normal.getClientProperty(BasicHTML.propertyKey), "a normal label would have rendered it");
    }

    @Test
    void modSetNamesKeepEveryScriptAndAvoidDeviceNames() {
        assertEquals("Сборка 日本 ü2", ModCatalog.safeName("Сборка 日本 ü2"));
        assertEquals("a_b_c", ModCatalog.safeName("a/b:c"));
        assertEquals("_con", ModCatalog.safeName("con"));
        assertEquals("_NUL.txt", ModCatalog.safeName("NUL.txt"));
        assertEquals("_com1", ModCatalog.safeName("com1"));
        assertEquals("_lpt9", ModCatalog.safeName("lpt9"));
        assertEquals("console", ModCatalog.safeName("console"));
        assertEquals("com10", ModCatalog.safeName("com10"));
        assertEquals("_", ModCatalog.safeName("  "));
    }

    @Test
    void hashCacheIsWrittenOncePerBatchAndPruned() throws Exception {
        Path krl = tmp.resolve("KRL");
        Path a = Files.writeString(tmp.resolve("a.jar"), "a"), b = Files.writeString(tmp.resolve("b.jar"), "b");
        ModCatalog catalog = ModCatalog.of(krl, "42", "3.0.0", Map.of(), tmp.resolve("approvals.json"));
        Path cache = krl.resolve("cache/sha256.txt");
        String shaA = catalog.sha256(a), shaB = catalog.sha256(b);
        assertFalse(Files.exists(cache), "not written per hash");
        catalog.flushShaCache();
        String text = Files.readString(cache);
        assertTrue(text.contains(shaA) && text.contains(shaB));

        Files.delete(b);
        Path c = Files.writeString(tmp.resolve("c.jar"), "c");
        ModCatalog again = ModCatalog.of(krl, "42", "3.0.0", Map.of(), tmp.resolve("approvals.json"));
        assertEquals(shaA, again.sha256(a), "from the disk cache");
        String shaC = again.sha256(c);
        again.flushShaCache();
        text = Files.readString(cache);
        assertTrue(text.contains(shaA) && text.contains(shaC));
        assertFalse(text.contains(shaB), "the deleted jar's entry is pruned");
    }

    @Test
    void malformedSessionFileIsAnIOException() throws Exception {
        for (String json : new String[] {"{\"mods\": 5}", "{\"mods\": [{\"id\": \"A\"}]}", "{\"mods\": [\"x\"]}",
            "{\"intent\": {\"kind\": \"nonsense\"}}", "{\"intent\": 3}", "{\"krlExtraArgs\": \"x\"}", "[1]", "{ broken"}) {
            Path f = Files.writeString(tmp.resolve("s.json"), json);
            assertThrows(IOException.class, () -> SessionWriter.readRequest(f), json);
        }
    }

    @Test
    void latestSaveInWindows1252() throws Exception {
        Path user = Files.createDirectories(tmp.resolve("Zomboid"));
        Files.write(user.resolve("latestSave.ini"), "Caf\u00e9 run\r\nSandbox\r\n".getBytes(Charset.forName("windows-1252")));
        assertEquals("Sandbox/Caf\u00e9 run", Discovery.latestSave(user));
        Files.write(user.resolve("latestSave.ini"), "\u65e5\u672c\nApocalypse\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("Apocalypse/\u65e5\u672c", Discovery.latestSave(user));
        Files.writeString(user.resolve("latestSave.ini"), "only one line");
        assertNull(Discovery.latestSave(user));
        assertEquals(List.of(), Discovery.saves(user));
    }
}
