package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapIoLifecycleTest {

    @TempDir
    Path folder;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final CountDownLatch gate = new CountDownLatch(1);

    @AfterEach
    void close() throws InterruptedException {
        gate.countDown();
        worker.shutdownNow();
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    private MapDimension map() {
        return new MapDimension(0, folder.toFile(), worker);
    }

    private void stopQueue() {
        worker.submit(() -> {
            gate.await();
            return null;
        });
    }

    private void drain() throws Exception {
        gate.countDown();
        worker.submit(() -> {})
            .get(10, TimeUnit.SECONDS);
    }

    private static int queued(String name) throws ReflectiveOperationException {
        Field field = MapDimension.class.getDeclaredField(name);
        field.setAccessible(true);
        return ((AtomicInteger) field.get(null)).get();
    }

    @Test
    void delayedSnapshotsCannotResurrectDeletedRegion() throws Exception {
        MapDimension dimension = map();
        MapRegion old = dimension.getRegion(-1, 2, true);
        old.setPixel(4, 6, 0xFF556677, 65);
        old.setLight(4, 6, 14);
        dimension.save(worker)
            .get(0)
            .get(10, TimeUnit.SECONDS);
        stopQueue();
        old.setPixel(4, 6, 0xFFAABBCC);
        dimension.save(worker);
        old.setPixel(4, 6, 0xFF112233);
        dimension.save(worker);
        assertTrue(old.isSaving());
        dimension.deleteRegion(-1, 2);
        assertFalse(Files.exists(folder.resolve("r.-1.2.png")));
        drain();
        assertFalse(old.isSaving());
        assertNull(map().getRegion(-1, 2, false));
        for (String extension : new String[] { "png", "dat", "time", "light" }) {
            assertFalse(Files.exists(folder.resolve("r.-1.2." + extension)));
        }
        MapRegion fresh = dimension.getRegion(-1, 2, true);
        assertEquals(0, fresh.getPixel(4, 6));
        fresh.setPixel(4, 6, 0xFF445566);
        dimension.save(worker)
            .get(0)
            .get(10, TimeUnit.SECONDS);
        assertEquals(
            0xFF445566,
            map().getRegion(-1, 2, false)
                .getPixel(4, 6));
    }

    @Test
    void cancelledSnapshotReleasesPendingStateAndRetries() throws Exception {
        int initial = queued("SAVES_QUEUED");
        MapDimension dimension = map();
        MapRegion region = dimension.getRegion(0, 0, true);
        region.setPixel(0, 0, 0xFF445566);
        stopQueue();
        Future<?> save = dimension.save(worker)
            .get(0);
        assertTrue(save.cancel(false));
        assertFalse(save.cancel(false));
        drain();
        assertFalse(region.isSaving());
        assertTrue(region.isSaveDirty());
        assertEquals(initial, queued("SAVES_QUEUED"));
        dimension.save(worker)
            .get(0)
            .get(10, TimeUnit.SECONDS);
        assertEquals(
            0xFF445566,
            map().getRegion(0, 0, false)
                .getPixel(0, 0));
    }

    @Test
    void droppingQueuedReadsBalancesBothLayersExactlyOnce() throws Exception {
        int initial = queued("READS_QUEUED");
        MapDimension dimension = map();
        stopQueue();
        for (int i = 0; i < 5; i++) {
            dimension.requestRegion(i, 0);
            dimension.requestLod(i, 1);
        }
        assertEquals(10, dimension.pendingCount());
        assertEquals(initial + 10, queued("READS_QUEUED"));
        dimension.retain((x, z) -> false);
        dimension.retain((x, z) -> false);
        assertEquals(0, dimension.pendingCount());
        drain();
        assertEquals(initial, queued("READS_QUEUED"));
        dimension.requestRegion(0, 0);
        dimension.requestLod(0, 1);
        drain();
        dimension.retain((x, z) -> false);
        assertEquals(initial, queued("READS_QUEUED"));
    }

    @Test
    void cancellingARunningReadOnlyReleasesItsCountWhenItReturns() throws Exception {
        int initial = queued("READS_QUEUED");
        CountDownLatch running = new CountDownLatch(1);
        MapDimension dimension = map();
        Future<?> read = dimension.submitRead(() -> {
            running.countDown();
            gate.await();
            return null;
        });
        assertTrue(running.await(10, TimeUnit.SECONDS));
        assertTrue(read.cancel(false));
        assertEquals(initial + 1, queued("READS_QUEUED"));
        drain();
        assertEquals(initial, queued("READS_QUEUED"));
        Future<?> failed = dimension.submitRead(() -> { throw new IllegalStateException("injected"); });
        assertThrows(ExecutionException.class, failed::get);
        assertFalse(failed.cancel(false));
        assertEquals(initial, queued("READS_QUEUED"));
    }

    @Test
    void closingAfterInterruptionDrainsTheLastWriteAndRestoresTheFlag() throws Exception {
        AtomicInteger waits = new AtomicInteger();
        FutureTask<Void> lastWrite = new FutureTask<Void>(() -> null) {

            @Override
            public Void get() throws InterruptedException, ExecutionException {
                if (waits.incrementAndGet() == 1) {
                    throw new InterruptedException("leaving world");
                }
                run();
                return super.get();
            }
        };
        try {
            MapManager.awaitClose(Collections.singletonList(lastWrite));
            assertTrue(
                Thread.currentThread()
                    .isInterrupted());
            assertEquals(2, waits.get());
            assertTrue(lastWrite.isDone());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void rejectedIoNeverClaimsAnOutstandingTask() throws Exception {
        int reads = queued("READS_QUEUED"), writes = queued("SAVES_QUEUED");
        MapDimension dimension = map();
        worker.shutdown();
        assertThrows(RejectedExecutionException.class, () -> dimension.requestRegion(1, 2));
        assertThrows(RejectedExecutionException.class, () -> dimension.requestLod(1, 2));
        assertEquals(0, dimension.pendingCount());
        assertEquals(reads, queued("READS_QUEUED"));
        MapRegion region = dimension.getRegion(1, 2, true);
        region.setPixel(4, 6, 0xFF556677);
        assertThrows(RejectedExecutionException.class, () -> dimension.save(worker));
        assertFalse(region.isSaving());
        assertTrue(region.isSaveDirty());
        assertEquals(writes, queued("SAVES_QUEUED"));
    }
}
