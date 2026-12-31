package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class UploadLimitsTest {

    @Test
    void includesBothEdgesAndRejectsOverflow() {
        int edge = UploadLimits.BORDER;
        assertTrue(UploadLimits.inside(-edge, edge));
        assertTrue(UploadLimits.inside(edge, -edge));
        assertFalse(UploadLimits.inside(Integer.MIN_VALUE, 0));
        assertFalse(UploadLimits.inside(0, edge + 1));
        assertFalse(UploadLimits.inside(-edge - 1, 0));
    }

    @Test
    void rateIsPerPlayerAndRollsOverWithoutBursts() {
        UUID player = UUID.randomUUID();
        UploadLimits limit = new UploadLimits();
        for (int i = 0; i < UploadLimits.NEW_REGIONS_PER_MINUTE; i++) {
            assertTrue(limit.reserve(player, i));
        }
        assertFalse(limit.reserve(player, 59999));
        assertTrue(limit.reserve(UUID.randomUUID(), 59999));
        assertTrue(limit.reserve(player, 60000));
        assertFalse(limit.reserve(player, 60000));
        limit.expire(120000);
        assertTrue(limit.reserve(player, 120000));
    }

    @Test
    void throttledAllocationWaitsUntilTheOldestReservationExpires() {
        UploadLimits limits = new UploadLimits();
        UUID player = UUID.randomUUID();
        for (int i = 0; i < UploadLimits.NEW_REGIONS_PER_MINUTE; i++) {
            assertTrue(limits.reserve(player, 1234 + i));
        }
        assertFalse(limits.reserve(player, 60_000));
        assertEquals(61_234, limits.retryAt(player));
        assertTrue(limits.reserve(player, limits.retryAt(player)));
    }
}
