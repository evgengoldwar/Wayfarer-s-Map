package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;

import org.junit.jupiter.api.Test;

class UploadQueueTest {

    @Test
    void carriesExcessIntoTheNextSecondAndCountsTheWriter() {
        UploadQueue queue = new UploadQueue("team");
        UploadQueue.Part part = new UploadQueue.Part(0, Collections.nCopies(16, new ChunkRecord()), 1);
        for (int n = 0; n < UploadQueue.CAPACITY; n += 16) {
            assertTrue(queue.offer(part));
        }
        for (int n = 0; n < UploadQueue.PER_SECOND; n += 16) {
            assertSame(part, queue.next(1));
        }
        assertNull(queue.next(1000));
        assertFalse(queue.offer(part));
        queue.finish(part);
        assertTrue(queue.offer(part));
        assertSame(part, queue.next(1001));
    }

    @Test
    void oldClientsKeepThrottledPacketsWhileOtherUpdatesProceed() {
        UploadQueue queue = new UploadQueue("team");
        UploadQueue.Part legacy = new UploadQueue.Part(0, Collections.singletonList(new ChunkRecord()), 0);
        UploadQueue.Part live = new UploadQueue.Part(0, Collections.singletonList(new ChunkRecord()), 0);
        assertTrue(queue.offer(legacy));
        assertSame(legacy, queue.next(1));
        queue.defer(legacy, 60_001);
        assertFalse(queue.empty());
        assertTrue(queue.offer(live));
        assertSame(live, queue.next(2));
        queue.finish(live);
        assertNull(queue.next(60_000));
        assertSame(legacy, queue.next(60_001));
        queue.finish(legacy);
        assertTrue(queue.empty());
    }
}
