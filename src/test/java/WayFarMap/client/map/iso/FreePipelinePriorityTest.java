package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreePipelinePriorityTest {

    @Test
    void adjacentChunksUseIndependentDecodeLocks() {
        for (int z = 0; z <= 28; z++) {
            for (int x = 0; x <= 28; x++) {
                int mask = 0;
                for (int i = 0; i < 16; i++) {
                    int stripe = FreePipeline.decodeStripe((z + i / 4) * 32 + x + i % 4);
                    assertTrue(stripe >= 0 && stripe < 16);
                    mask |= 1 << stripe;
                }
                assertEquals(65535, mask);
            }
        }
    }

    @TempDir
    Path folder;
    private FreePipeline pipeline;

    @BeforeEach
    void prepare() {
        BlockStore store = new BlockStore(0, folder.toFile(), (s, x, z, top, box, added) -> {});
        pipeline = new FreePipeline(store, (job, worker) -> {}, 1024);
    }

    private static long[] near(int x, long priority) {
        return new long[] { FreePipeline.NEAR, 0, x, 0, priority };
    }

    private void finish(long[] w, Object result, long bytes) {
        FreePipeline.Job job = new FreePipeline.Job(
            (int) w[0],
            (int) w[1],
            (int) w[2],
            (int) w[3],
            w[4],
            w.length > 5 ? w[5] : 0);
        pipeline.finish(job, result, bytes);
    }

    private long queuedBytes() throws Exception {
        Field bytes = FreePipeline.class.getDeclaredField("queuedBytes");
        bytes.setAccessible(true);
        return ((AtomicLong) bytes.get(pipeline)).get();
    }

    @Test
    void readyMeshesFollowTheCameraWithoutReleasingTheirMemoryEarly() throws Exception {
        long[] center = near(0, 0), west = near(-1, 1), east = near(1, 1);
        pipeline.setPlan(Arrays.asList(center, west, east, near(0, 6_000_000)));
        finish(west, west, 8L << 20);
        finish(east, east, 64L << 20);
        finish(center, center, 32L << 20);
        assertSame(center, pipeline.poll());
        assertTrue(pipeline.hasResults());
        assertEquals(2, pipeline.waiting());
        assertEquals(72L << 20, queuedBytes());
        pipeline.setPlan(Arrays.asList(near(1, 0), near(-1, 4)));
        assertSame(east, pipeline.poll());
        assertEquals(8L << 20, queuedBytes());
        pipeline.setPlan(Collections.emptyList());
        assertNull(pipeline.poll());
        assertFalse(pipeline.hasResults());
        assertEquals(0, queuedBytes());
    }

    @Test
    void distantMeshGetsATurnEvenWithContinuousCloseResults() {
        long[] far = near(100, 10_000);
        pipeline.setPlan(Collections.singletonList(far));
        finish(far, far, 10);
        for (int i = 0; i < 8; i++) {
            long[] next = near(i, 0);
            pipeline.setPlan(Arrays.asList(next, far));
            finish(next, next, 10);
            assertSame(i == 7 ? far : next, pipeline.poll());
        }
        assertEquals(1, pipeline.waiting());
    }

    @Test
    void interveningFramesPreservePrefetchButCannotOverrideANewTileRevision() throws Exception {
        long[] far = { FreePipeline.TILE, 1, 4, 4, 8_000_000, 12 };
        pipeline.rememberPrefetch(Collections.singletonList(far));
        pipeline.setPlan(Collections.emptyList());
        finish(far, far, 7);
        assertSame(far, pipeline.poll());
        pipeline.setPlan(Collections.singletonList(far));
        finish(far, far, 7);
        long[] changed = { FreePipeline.TILE, 1, 4, 4, 0, 13 };
        pipeline.setPlan(Collections.singletonList(changed));
        assertNull(pipeline.poll());
        assertEquals(0, queuedBytes());
        finish(changed, changed, 11);
        assertSame(changed, pipeline.poll());
        assertEquals(0, queuedBytes());
    }
}
