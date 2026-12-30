package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import WayFarMap.Config;

@ResourceLock("dev-report")
class HudSweepTest {

    @TempDir
    Path folder;

    private final HudSweep.Settings original = new HudSweep.Settings();

    @AfterEach
    void reset() {
        original.restore();
        TestSettings.from(new Properties());
    }

    @Test
    void ordinaryScenariosDoNotTriggerSweep() {
        Properties p = new Properties();
        p.setProperty("nature", "true");
        TestSettings.from(p);
        assertFalse(TestSettings.sweep);
        p.setProperty("sweep", "true");
        TestSettings.from(p);
        TestSettings.save(folder.toFile());
        TestSettings.from(new Properties());
        assertFalse(TestSettings.sweep);
        TestSettings.load(folder.toFile());
        assertTrue(TestSettings.sweep);
        assertTrue(TestSettings.nature);
    }

    @Test
    void exactlyOnePairForEveryShapeSizeAndZoom() {
        Set<String> combinations = new HashSet<>(), names = new HashSet<>(), views = new HashSet<>();
        for (int i = 0; i < HudSweep.CYCLES; i++) {
            views.add(HudSweep.configure(i));
            assertTrue(Config.minimapEnabled);
            assertFalse(Config.minimapOwnView);
            assertFalse(Config.minimapOwnGrid);
            assertFalse(Config.isometric);
            if (i >= 27) continue;
            assertTrue(combinations.add(Config.minimapShape + "/" + Config.minimapSize + "/" + Config.minimapZoom));
            assertTrue(names.add(HudSweep.picture(2 * i)));
            assertTrue(names.add(HudSweep.picture(2 * i + 1)));
        }
        assertEquals(100, HudSweep.CYCLES);
        assertEquals(27, combinations.size());
        assertEquals(54, names.size());
        assertEquals(new HashSet<>(Arrays.asList("flat", "bare", "biomes", "topo", "caves")), views);
        assertThrows(IllegalArgumentException.class, () -> HudSweep.configure(100));
        assertThrows(IllegalArgumentException.class, () -> HudSweep.picture(54));
    }

    @Test
    void savesWithPlayerValuesAndRestoresTemporaryStateEvenOnFailure() {
        Config.isometric = true;
        Config.mapDisplayMode = Config.DISPLAY_TOPO;
        Config.minimapOwnView = Config.minimapOwnGrid = true;
        Config.minimapEnabled = false;
        Config.minimapSize = 84;
        Config.minimapZoom = 1;
        Config.chunkGrid = Config.mapFollowPlayer = false;
        HudSweep.Settings player = new HudSweep.Settings();
        HudSweep.configure(25);
        assertThrows(IllegalStateException.class, () -> player.write(write -> {
            assertTrue(Config.isometric);
            assertEquals(Config.DISPLAY_TOPO, Config.mapDisplayMode);
            write.run();
        }, () -> {
            assertTrue(Config.minimapOwnView && Config.minimapOwnGrid);
            assertFalse(Config.minimapEnabled);
            assertEquals(84, Config.minimapSize);
            throw new IllegalStateException("simulated write failure");
        }));
        assertFalse(Config.isometric);
        assertTrue(Config.minimapEnabled);
        assertEquals(Config.SHAPE_DIORAMA, Config.minimapShape);
        assertEquals(256, Config.minimapSize);
        player.restore();
        assertTrue(Config.isometric);
        assertEquals(1, Config.minimapZoom);
        assertFalse(Config.minimapEnabled || Config.chunkGrid || Config.mapFollowPlayer);
    }

    @Test
    void rejectsMissingTimingsAndMissingLastScreenshotBeforePublishing() throws IOException {
        TestSettings.sweep = true;
        Files.createFile(folder.resolve("allblocks.log"));
        Path report = folder.resolve(HudSweep.REPORT);
        assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
        Files.write(report, Collections.singleton("header"), StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
        Files.write(report, Collections.nCopies(HudSweep.CYCLES * 2 + 1, "row"), StandardCharsets.UTF_8);
        Path screenshots = Files.createDirectory(folder.resolve("screenshots"));
        for (int i = 0; i < HudSweep.PICTURES; i++) {
            if (i == HudSweep.PICTURES - 1) {
                assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
                assertFalse(Files.exists(folder.resolve("DONE")));
            }
            ShotSaver.write(
                new int[] { i },
                1,
                1,
                1,
                screenshots.resolve(HudSweep.picture(i))
                    .toFile());
        }
        TestReport.publish(folder.toFile(), Collections.emptyList());
        assertTrue(Files.exists(folder.resolve("DONE")));
        try (ZipFile zip = new ZipFile(
            folder.resolve(TestReport.ZIP)
                .toFile())) {
            assertEquals(56, zip.size());
        }
        TestReport.prepare(folder.toFile());
        assertFalse(Files.exists(report));
    }
}
