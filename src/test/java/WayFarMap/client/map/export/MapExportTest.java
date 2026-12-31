package WayFarMap.client.map.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import WayFarMap.client.map.FlatExport;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapRegion;

class MapExportTest {

    @TempDir
    Path folder;

    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final ExecutorService exporter = Executors.newSingleThreadExecutor();
    private final CountDownLatch gate = new CountDownLatch(1);

    @AfterEach
    void close() throws InterruptedException {
        gate.countDown();
        exporter.shutdownNow();
        writer.shutdownNow();
        assertTrue(exporter.awaitTermination(10, TimeUnit.SECONDS));
        assertTrue(writer.awaitTermination(10, TimeUnit.SECONDS));
    }

    private MapExport.Batch batch() {
        return new MapExport.Batch(
            1,
            folder.resolve("screenshots/wayfarmap")
                .toFile());
    }

    private static List<MapExport.Request> requests(MapDimension map) {
        return Collections
            .singletonList(new MapExport.Request(new FlatExport(map, 1), new TilePyramid.Info(), "map", null));
    }

    /** Signals the exact point where the export worker has reached this save. */
    private static final class Barrier extends CompletableFuture<Void> {

        final CountDownLatch reached = new CountDownLatch(1);

        @Override
        public Void get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            reached.countDown();
            return super.get(timeout, unit);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void failedFirstSaveDrainsSecondThenRetryExportsCurrentPixels(boolean site) throws Exception {
        Path first = Files.createDirectory(folder.resolve("first"));
        MapDimension a = new MapDimension(0, first.toFile(), null);
        MapDimension b = new MapDimension(
            1,
            folder.resolve("second")
                .toFile(),
            null);
        MapRegion ar = a.getRegion(0, 0, true), br = b.getRegion(0, 0, true);
        ar.setPixel(0, 0, 0xFF112233);
        br.setPixel(0, 0, 0xFF445566);
        a.save(writer)
            .get(0)
            .get();
        b.save(writer)
            .get(0)
            .get();
        ar.setPixel(0, 0, 0xFF112244);
        br.setPixel(0, 0, 0xFFAABBCC);

        Path blocked = Files.createDirectory(first.resolve("r.0.0.png.tmp"));
        Path child = Files.createFile(blocked.resolve("in-use"));
        Future<?> failed = a.save(writer)
            .get(0);
        writer.submit(() -> {
            gate.await();
            return null;
        });
        Future<?> delayed = b.save(writer)
            .get(0);
        Barrier barrier = new Barrier();
        MapExport.Batch batch = batch();
        Future<?> run = exporter
            .submit(() -> MapExport.run(batch, requests(b), "test", site, Arrays.asList(failed, barrier, delayed)));
        assertTrue(barrier.reached.await(10, TimeUnit.SECONDS));
        assertFalse(delayed.isDone());
        assertFalse(batch.over);
        assertFalse(batch.root.exists());
        barrier.complete(null);
        gate.countDown();
        run.get(10, TimeUnit.SECONDS);
        assertTrue(batch.over);
        assertTrue(batch.job.failed);
        assertEquals("save_failed", batch.job.result);
        assertTrue(delayed.isDone());
        assertTrue(ar.isSaveDirty());
        assertFalse(batch.root.exists());

        Files.delete(child);
        Files.delete(blocked);
        MapExport.Batch retry = batch();
        MapExport.run(retry, requests(b), "test", site, a.save(writer));
        assertFalse(retry.job.failed);
        assertFalse(ar.isSaveDirty());
        File result = site ? new File(retry.job.folder, "overview.png") : retry.job.folder;
        assertEquals(
            0xFFAABBCC,
            ImageIO.read(result)
                .getRGB(0, 0));
        assertEquals(
            ImageIO.read(MapRegion.getFile(b.getDirectory(), 0, 0))
                .getRGB(0, 0),
            ImageIO.read(result)
                .getRGB(0, 0));
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3, 4 })
    void failedLastSeveralOrCancelledSavesAlwaysStopTheBatch(int mask) {
        Barrier first = new Barrier(), last = new Barrier();
        if ((mask & 1) != 0) {
            first.completeExceptionally(new IOException("first"));
        } else if (mask == 4) {
            first.cancel(false);
        } else {
            first.complete(null);
        }
        if ((mask & 2) != 0) {
            last.completeExceptionally(new IOException("last"));
        } else {
            last.complete(null);
        }
        MapExport.Batch batch = batch();
        MapExport.run(batch, Collections.emptyList(), "test", false, Arrays.asList(first, last));
        assertEquals(0, last.reached.getCount());
        assertTrue(batch.over);
        assertTrue(batch.job.failed);
        assertEquals("save_failed", batch.job.result);
        assertFalse(batch.root.exists());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void refusesBothGalleryAndScreenshotsSymlinks(boolean parent) throws Exception {
        Path external = Files.createDirectory(folder.resolve("external"));
        Path screenshots = folder.resolve("screenshots");
        Path link = parent ? screenshots
            : Files.createDirectory(screenshots)
                .resolve("wayfarmap");
        Files.createSymbolicLink(link, external);
        MapDimension dimension = new MapDimension(
            0,
            folder.resolve("map")
                .toFile(),
            null);
        dimension.getRegion(0, 0, true)
            .setPixel(0, 0, 0xFFAABBCC);
        for (boolean site : new boolean[] { true, false }) {
            MapExport.Batch batch = batch();
            MapExport.run(batch, requests(dimension), "test", site, dimension.save(writer));
            assertTrue(batch.job.failed);
            assertTrue(Files.isSymbolicLink(link));
            assertEquals(
                0,
                external.toFile()
                    .list().length);
        }
    }

    @Test
    void successfulDelayedSaveIsReadAfterCompletion() throws Exception {
        MapDimension dimension = new MapDimension(
            0,
            folder.resolve("map")
                .toFile(),
            null);
        MapRegion region = dimension.getRegion(0, 0, true);
        region.setPixel(0, 0, 0xFF112233);
        dimension.save(writer)
            .get(0)
            .get();
        region.setPixel(0, 0, 0xFFAABBCC);
        writer.submit(() -> {
            gate.await();
            return null;
        });
        Future<?> snapshot = dimension.save(writer)
            .get(0);
        Barrier barrier = new Barrier();
        MapExport.Batch batch = batch();
        Future<?> run = exporter
            .submit(() -> MapExport.run(batch, requests(dimension), "test", false, Arrays.asList(barrier, snapshot)));
        assertTrue(barrier.reached.await(10, TimeUnit.SECONDS));
        assertFalse(batch.root.exists());
        barrier.complete(null);
        gate.countDown();
        run.get(10, TimeUnit.SECONDS);
        assertFalse(batch.job.failed);
        assertEquals(
            0xFFAABBCC,
            ImageIO.read(batch.job.folder)
                .getRGB(0, 0));
    }

    @Test
    void exportCancellationLeavesTheGamesOwnSaveAlone() throws Exception {
        MapExport.Batch batch = batch();
        Barrier pending = new Barrier();
        Future<?> run = exporter.submit(
            () -> MapExport.run(batch, Collections.emptyList(), "test", true, Collections.singletonList(pending)));
        assertTrue(pending.reached.await(10, TimeUnit.SECONDS));
        batch.cancelled = true;
        run.get(5, TimeUnit.SECONDS);
        assertTrue(batch.over);
        assertEquals(0, batch.stopped.getCount());
        assertEquals("cancelled", batch.job.result);
        assertFalse(pending.isDone());
        assertFalse(batch.root.exists());
    }

    @Test
    void interruptStopsPreparationWithoutPublishingAndRestoresTheFlag() {
        MapExport.Batch batch = batch();
        Barrier pending = new Barrier();
        Thread.currentThread()
            .interrupt();
        try {
            MapExport.run(batch, Collections.emptyList(), "test", false, Collections.singletonList(pending));
            assertTrue(
                Thread.currentThread()
                    .isInterrupted());
            assertTrue(batch.over);
            assertTrue(batch.job.failed);
            assertFalse(pending.isDone());
            assertFalse(batch.root.exists());
        } finally {
            Thread.interrupted();
        }
    }
}
