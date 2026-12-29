package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import WayFarMap.client.map.export.TilePyramid;

class FreeShotsTest {

    @Test
    void transparentBlockIsASuccessfulResultWithBlankTiles() {
        int side = 2 * FreeShots.BLOCK;
        int[][] tiles = FreeShots.split(ByteBuffer.allocate(side * side * 4), 2);
        assertEquals(16, tiles.length);
        for (int[] tile : tiles) {
            assertNull(tile);
        }
    }

    @Test
    void sparsePixelsAreFlippedFromFramebufferRowsAndRemainOpaque() {
        int side = 2 * FreeShots.BLOCK;
        ByteBuffer pixels = ByteBuffer.allocate(side * side * 4);
        pixels.putInt(0, 0x12345601);
        pixels.putInt(4 * (side * side - 1), 0xabcdefff);
        int[][] tiles = FreeShots.split(pixels, 2);
        assertArrayEquals(new int[] { 0, 0, 0xff123456, 0 }, tiles[12]);
        assertArrayEquals(new int[] { 0, 0xffabcdef, 0, 0 }, tiles[3]);
        assertNull(tiles[0]);
    }

    private static final class Progress implements TilePyramid.Progress {

        volatile boolean cancelled;
        int incomplete;

        public boolean cancelled() {
            return cancelled;
        }

        public void progress(long done, long total) {}

        public void incomplete() {
            incomplete++;
        }
    }

    private final Progress progress = new Progress();
    private final Object world = new Object();
    private final FreeShots.Look look = new FreeShots.Look(world, -1, null, 2, 2, false);

    @BeforeEach
    void start() {
        FreeShots.begin(look, progress);
    }

    @AfterEach
    void stop() {
        FreeShots.end(look);
        assertFalse(FreeShots.busy());
        assertFalse(FreeShots.drawingOtherDimension(0));
    }

    private FutureTask<int[]> request(int x, int y) {
        FutureTask<int[]> task = new FutureTask<>(() -> FreeShots.tile(look, x, y));
        Thread worker = new Thread(task, "Test tile request");
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    private FreeShots.Block nextBlock() throws InterruptedException {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) {
            FreeShots.Block block = FreeShots.next(world);
            if (block != null) {
                return block;
            }
            Thread.sleep(1);
        }
        throw new AssertionError("No block requested");
    }

    private static Throwable failure(FutureTask<int[]> task) {
        return assertThrows(ExecutionException.class, () -> task.get(3, TimeUnit.SECONDS)).getCause();
    }

    @Test
    void timeoutKeepsPartialImageAndOwnershipAcrossRequests() throws Exception {
        assertTrue(FreeShots.busy());
        assertTrue(FreeShots.drawingOtherDimension(0));
        assertFalse(FreeShots.drawingOtherDimension(-1));
        FutureTask<int[]> task = request(-1, -1);
        FreeShots.Block block = nextBlock();
        assertFalse(block.ready(false, block.started + TimeUnit.SECONDS.toNanos(59)));
        assertTrue(block.ready(false, block.started + TimeUnit.SECONDS.toNanos(60)));
        int[][] tiles = new int[16][];
        tiles[15] = new int[] { 0xff123456, 0, 0, 0 };
        FreeShots.finish(block, tiles, false);
        assertArrayEquals(tiles[15], task.get(3, TimeUnit.SECONDS));
        assertNull(FreeShots.next(world));
        assertTrue(FreeShots.drawingOtherDimension(0));
        assertArrayEquals(tiles[15], request(-1, -1).get(3, TimeUnit.SECONDS));
        assertNull(request(-2, -1).get(3, TimeUnit.SECONDS));
        assertEquals(1, progress.incomplete);

        // A settled block isn't late. Missing dependencies are still counted once.
        for (int i = 0; i < 2; i++) {
            task = request(4 * i, 0);
            block = nextBlock();
            assertFalse(block.ready(true, block.started + 1));
            assertFalse(block.ready(true, block.started + 2));
            assertTrue(block.ready(true, block.started + 3));
            FreeShots.finish(block, new int[16][], i == 1);
            assertNull(task.get(3, TimeUnit.SECONDS));
            assertEquals(1 + i, progress.incomplete);
        }
    }

    @Test
    void cancellationDoesNotRequireAnotherRenderTick() throws Exception {
        FutureTask<int[]> task = request(0, 0);
        nextBlock();
        progress.cancelled = true;
        assertTrue(failure(task) instanceof TilePyramid.CancelledException);
        assertThrows(TilePyramid.CancelledException.class, () -> FreeShots.tile(look, 1, 0));
        assertNull(FreeShots.next(world));
        assertFalse(FreeShots.busy());
    }

    @Test
    void worldChangeDuringEnumerationStopsOnlyTheActiveExport() {
        FreeShots.Look preview = new FreeShots.Look(world, 0, null, 2, 2, false);
        assertFalse(FreeShots.cancelled(look));
        assertNull(FreeShots.next(new Object()));
        assertTrue(FreeShots.cancelled(look));
        assertFalse(FreeShots.cancelled(preview));
        FreeShots.begin(look, progress);
        assertFalse(FreeShots.cancelled(look));
    }

    @Test
    void worldChangeClearsPendingBlocksAndIgnoresStaleFrames() throws Exception {
        FutureTask<int[]> first = request(0, 0);
        FreeShots.Block block = nextBlock();
        FutureTask<int[]> second = request(4, 0);
        assertNull(FreeShots.next(new Object()));
        assertTrue(failure(first) instanceof TilePyramid.CancelledException);
        assertTrue(failure(second) instanceof TilePyramid.CancelledException);
        assertFalse(FreeShots.busy());
        FreeShots.begin(look, progress);
        assertNull(FreeShots.next(world));
        FreeShots.finish(block, new int[16][], true);
        assertEquals(0, progress.incomplete);
    }

    @Test
    void fatalErrorUnblocksAllWorkersAndAllowsAnotherExport() throws Exception {
        FutureTask<int[]> first = request(0, 0);
        FreeShots.Block block = nextBlock();
        FutureTask<int[]> second = request(4, 0);
        FreeShots.fail(block, "draw failed");
        assertEquals("draw failed", failure(first).getMessage());
        assertEquals("draw failed", failure(second).getMessage());
        assertThrows(IOException.class, () -> FreeShots.tile(look, 0, 0));
        assertNull(FreeShots.next(world));
        FreeShots.end(look);
        FreeShots.begin(look, progress);
        FutureTask<int[]> fresh = request(0, 0);
        FreeShots.finish(nextBlock(), new int[16][], false);
        assertNull(fresh.get(3, TimeUnit.SECONDS));
    }
}
