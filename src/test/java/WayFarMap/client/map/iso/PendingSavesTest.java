package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingSavesTest {

    @Test
    void waitsForTimedOutSaverOnlyWhenReusingItsFolder(@TempDir Path folder) {
        PendingSaves pending = new PendingSaves();
        SlowSaver old = new SlowSaver();
        try {
            pending.finish(folder.toFile(), old);
            pending.await(
                folder.resolve("another")
                    .toFile());
            assertEquals(1, old.waits);
            pending.await(folder.toFile());
            assertTrue(old.isTerminated());
            assertEquals(3, old.waits);
            assertTrue(Thread.interrupted());
        } finally {
            old.finish.countDown();
            old.shutdownNow();
        }
    }

    /** Simulate a timeout on close and an interrupted first wait on reopen without a 30-second delay. */
    private static final class SlowSaver extends ThreadPoolExecutor {

        final CountDownLatch finish = new CountDownLatch(1);
        int waits;

        SlowSaver() {
            super(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
            submit(() -> finish.await(10, TimeUnit.SECONDS));
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            if (++waits == 1) {
                return false;
            }
            if (waits == 2) {
                throw new InterruptedException("test");
            }
            finish.countDown();
            return super.awaitTermination(timeout, unit);
        }
    }
}
