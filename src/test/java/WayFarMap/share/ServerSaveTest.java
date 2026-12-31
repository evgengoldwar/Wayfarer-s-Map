package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ServerSaveTest {

    @Test
    @Timeout(10)
    void slowDiskAllowsNewSnapshotsAndShutdownWaitsForTheLatest() throws InterruptedException {
        ServerSave saves = new ServerSave();
        List<Integer> written = new ArrayList<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        saves.submit(() -> {
            started.countDown();
            try {
                if (release.await(5, TimeUnit.SECONDS)) written.add(1);
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
            }
        });
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            saves.submit(() -> written.add(2));
            saves.submit(() -> written.add(3));
        } finally {
            release.countDown();
        }
        saves.await();
        assertEquals(Arrays.asList(1, 3), written);
    }
}
