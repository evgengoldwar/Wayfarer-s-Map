package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FreeRegionRetriesTest {

    @Test
    void failedReadsBackOffIndependentlyAndRecover() {
        FreeRegionRetries retries = new FreeRegionRetries();
        long now = Long.MAX_VALUE - 500_000_000L; // nanoTime can wrap between attempts.
        assertTrue(retries.ready(1, now));
        for (int seconds : new int[] { 1, 2, 4, 8, 16, 30, 30 }) {
            retries.failed(1, now);
            assertFalse(retries.ready(1, now));
            assertTrue(retries.ready(2, now));
            now += seconds * 1_000_000_000L;
            assertFalse(retries.ready(1, now - 1));
            assertTrue(retries.ready(1, now));
        }
        assertTrue(retries.unavailable(1));
        retries.succeeded(1);
        assertFalse(retries.hasFailures());
        assertFalse(retries.unavailable(1));
        retries.failed(1, now);
        assertTrue(retries.ready(1, now + 1_000_000_000L));
        assertFalse(retries.unavailable(1));
    }
}
