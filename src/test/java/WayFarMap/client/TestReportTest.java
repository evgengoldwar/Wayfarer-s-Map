package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

@ResourceLock("dev-report")
class TestReportTest {

    @Test
    void includesRotatedSessionLogsOnly() {
        assertTrue(TestReport.gameLog("view3d-2026-03-01_06-40-35.log"));
        assertTrue(TestReport.gameLog("2d-2026-03-01_06-40-35-21.log"));
        assertFalse(TestReport.gameLog("3d-2026-03-01_06-40-35-other.log"));
    }

    @TempDir
    Path folder;

    @AfterEach
    void reset() throws IOException {
        TestSettings.from(new Properties());
        ShotSaver.flush();
    }

    @Test
    void invalidSettingsCannotStartAPartiallyLoadedRun() throws IOException {
        Path settings = folder.resolve(TestSettings.FILE);
        byte[] source = "auto=true\nnature=true\nmods=\\u12ZZ".getBytes(StandardCharsets.UTF_8);
        Files.write(settings, source);
        TestSettings.load(folder.toFile());
        assertFalse(TestSettings.auto);
        assertTrue(TestSettings.nothing());
        assertArrayEquals(source, Files.readAllBytes(settings));
        TestSettings.nature = true;
        TestSettings.game = false;
        TestSettings.save(folder.toFile());
        TestSettings.load(folder.toFile());
        assertTrue(TestSettings.nature);
        assertFalse(TestSettings.game);
    }

    @Test
    void unmatchedGridFailsButNatureAndMultiblocksCanRunByThemselves() throws IOException {
        Properties p = new Properties();
        p.setProperty("blocks", "minecraft:stone minecraft:glass");
        TestSettings.from(p);
        assertThrows(IOException.class, () -> TestSettings.checkSelection(0));
        p.setProperty("blocks", "minecraft:stone,minecraft:glass");
        TestSettings.from(p);
        assertTrue(TestSettings.selected("minecraft", "minecraft:stone@0", "Stone"));
        TestSettings.checkSelection(1);
        p.clear();
        p.setProperty("nature", "true");
        TestSettings.from(p);
        TestSettings.checkSelection(0);
        p.clear();
        p.setProperty("multiblocks", "ALL");
        TestSettings.from(p);
        TestSettings.checkSelection(0);
    }

    @Test
    void blockedWorkerMustFinishBeforeAnotherRun() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        ShotSaver.submit(() -> {
            running.countDown();
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                throw new IOException(e);
            }
        });
        try {
            assertTrue(running.await(5, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> ShotSaver.flush(0, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> ShotSaver.submit(() -> {}));
            Thread.currentThread()
                .interrupt();
            try {
                assertThrows(IOException.class, ShotSaver::flush);
                assertTrue(
                    Thread.currentThread()
                        .isInterrupted());
            } finally {
                Thread.interrupted();
            }
        } finally {
            gate.countDown();
        }
        ShotSaver.flush();
    }

    @Test
    void failedScreenshotIsReportedAndTheNextBatchCanSucceed() throws IOException {
        Path blocked = Files.createDirectory(folder.resolve("blocked"));
        Path keep = Files.createFile(blocked.resolve("keep"));
        ShotSaver.submit(() -> ShotSaver.write(new int[1], 1, 1, 1, blocked.toFile()));
        assertThrows(IOException.class, ShotSaver::flush);
        assertTrue(Files.exists(keep));
        Path shot = folder.resolve("shot.png");
        ShotSaver.submit(() -> ShotSaver.write(new int[] { 0x112233, 0x445566 }, 1, 1, 2, shot.toFile()));
        ShotSaver.flush();
        assertTrue(TestReport.completeShot(shot.toFile()));
        assertEquals(
            0xff445566,
            ImageIO.read(shot.toFile())
                .getRGB(0, 0));
    }

    @Test
    void failedArchiveAndMissingOrTruncatedScreenshotsNeverPublishDone() throws IOException {
        Files.createFile(folder.resolve("allblocks.log"));
        Path done = folder.resolve("DONE");
        Path archive = Files.createDirectory(folder.resolve(TestReport.ZIP));
        assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
        assertFalse(Files.exists(done));
        Files.delete(archive);
        Path shot = Files.createDirectories(folder.resolve("screenshots"))
            .resolve("ab-map.png");
        assertThrows(
            IOException.class,
            () -> TestReport.publish(folder.toFile(), Collections.singletonList("ab-map.png")));
        Files.write(shot, new byte[128]);
        assertFalse(TestReport.completeShot(shot.toFile()));
        assertThrows(
            IOException.class,
            () -> TestReport.publish(folder.toFile(), Collections.singletonList("ab-map.png")));
        assertFalse(Files.exists(done));
        assertFalse(Files.exists(archive));
    }

    @Test
    void completedArchiveIsVerifiedAndPreviousOutputsRemainAvailable() throws IOException {
        Path root = Files.createDirectory(folder.resolve("Test"));
        Path log = Files.write(root.resolve("allblocks.log"), new byte[] { 42 });
        Path keep = Files.createFile(root.resolve("keep.txt"));
        Path settings = Files.createFile(root.resolve(TestSettings.FILE));
        Path shot = Files.createDirectories(root.resolve("screenshots"))
            .resolve("ab-map.png");
        ShotSaver.write(new int[1], 1, 1, 1, shot.toFile());
        Files.createFile(shot.resolveSibling("holiday.png"));
        Files.createFile(
            Files.createDirectory(root.resolve("logs"))
                .resolve("personal.log"));
        TestReport.publish(root.toFile(), Collections.singletonList("ab-map.png"));
        assertTrue(Files.isRegularFile(root.resolve("DONE")));
        Path archive = root.resolve(TestReport.ZIP);
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            assertNotNull(zip.getEntry("Test/allblocks.log"));
            assertNotNull(zip.getEntry("Test/screenshots/ab-map.png"));
            assertNull(zip.getEntry("Test/DONE"));
            assertNull(zip.getEntry("Test/screenshots/holiday.png"));
            assertNull(zip.getEntry("Test/logs/personal.log"));
            assertNull(zip.getEntry("Test/keep.txt"));
            assertNull(zip.getEntry("Test/" + TestReport.ZIP));
        }
        Path damaged = Files.write(folder.resolve("bad.zip"), new byte[] { 1, 2, 3 });
        assertThrows(IOException.class, () -> TestReport.verify(root, damaged, Collections.singletonList(log)));
        TestReport.prepare(root.toFile());
        assertFalse(Files.exists(root.resolve("DONE")));
        assertFalse(Files.exists(log));
        assertTrue(Files.exists(keep));
        assertTrue(Files.exists(settings));
        try (java.nio.file.DirectoryStream<Path> old = Files.newDirectoryStream(root, "previous-*")) {
            assertTrue(
                Files.isRegularFile(
                    old.iterator()
                        .next()
                        .resolve(TestReport.ZIP)));
        }
    }

    @Test
    void damagedPixelsBehindAnIntactHeaderAndTrailerPreventCompletion() throws IOException {
        Files.createFile(folder.resolve("allblocks.log"));
        Path image = Files.createDirectory(folder.resolve("screenshots"))
            .resolve("ab-map.png");
        ShotSaver.write(new int[16], 4, 4, 4, image.toFile());
        byte[] bytes = Files.readAllBytes(image);
        java.nio.ByteBuffer png = java.nio.ByteBuffer.wrap(bytes);
        png.position(8);
        while (png.remaining() > 12) {
            int length = png.getInt();
            if (png.getInt() == 0x49444154 && length > 0) {
                bytes[png.position()] ^= 1;
                break;
            }
            png.position(png.position() + length + 4);
        }
        Files.write(image, bytes);
        assertFalse(TestReport.completeShot(image.toFile()));
        assertThrows(
            IOException.class,
            () -> TestReport.publish(folder.toFile(), Collections.singletonList("ab-map.png")));
        assertFalse(Files.exists(folder.resolve("DONE")));
    }

    @Test
    void benchmarkRequiresValidPicturesAndACompleteLogWithoutUnrelatedPhotos() throws IOException {
        boolean grid = AllBlocksTest.NO_GRID;
        try {
            AllBlocksTest.NO_GRID = false;
            TestSettings.bench = true;
            Files.createFile(folder.resolve("allblocks.log"));
            Path bench = Files.createDirectory(folder.resolve("wayfarmap-bench"));
            Path log = Files.write(bench.resolve("bench.log"), "snap base\n".getBytes(StandardCharsets.UTF_8));
            Files.write(bench.resolve("private.png"), new byte[] { 1, 2, 3 });
            assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
            ShotSaver.write(
                new int[1],
                1,
                1,
                1,
                bench.resolve("base.png")
                    .toFile());
            assertThrows(IOException.class, () -> TestReport.publish(folder.toFile(), Collections.emptyList()));
            assertFalse(Files.exists(folder.resolve("DONE")));
            Files.write(log, "snap base\nDONE\n".getBytes(StandardCharsets.UTF_8));
            TestReport.publish(folder.toFile(), Collections.emptyList());
            try (ZipFile zip = new ZipFile(
                folder.resolve(TestReport.ZIP)
                    .toFile())) {
                String root = folder.getFileName() + "/wayfarmap-bench/";
                assertNull(zip.getEntry(root + "private.png"));
                assertNotNull(zip.getEntry(root + "base.png"));
            }
        } finally {
            AllBlocksTest.NO_GRID = grid;
        }
    }
}
