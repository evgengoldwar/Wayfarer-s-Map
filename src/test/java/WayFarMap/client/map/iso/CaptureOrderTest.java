package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CaptureOrderTest {

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private final CaptureOrder order = new CaptureOrder();
    private final long center = key(-23, 17), close = key(-24, 16), far = key(-34, 20);
    private final Set<Long> queue = new LinkedHashSet<>(Arrays.asList(far, close, center));
    private final Set<Long> none = Collections.emptySet();

    @Test
    void finishTheCenterFirstAndSkipUnavailableChunksWithoutMovingThem() {
        order.focus(0, -23, 17, 100);
        Set<Long> pending = Collections.singleton(center);
        assertEquals(center, order.next(queue, none, pending, false, false));
        assertEquals(close, order.next(queue, none, pending, true, false));
        assertEquals(close, order.next(queue, pending, none, false, false));
        assertNull(order.next(queue, queue, none, false, false));
        assertTrue(order.central(close));
        assertFalse(order.central(far));
        assertEquals(Arrays.asList(far, close, center), Arrays.asList(queue.toArray()));
    }

    @Test
    void oldestHasABoundedWaitEvenWhenTheCameraKeepsRequestingTheCenter() {
        order.focus(0, -23, 17, 100);
        for (int i = 0; i < 7; i++) {
            assertEquals(center, order.next(queue, none, none, false, false));
        }
        assertEquals(far, order.next(queue, none, none, false, false));
        assertEquals(center, order.next(queue, none, none, false, false));
    }

    @Test
    void catchUpTicksCannotSpendSeveralFrameBudgetsBeforeOneDraw() {
        order.focus(0, -23, 17, 100);
        assertTrue(order.startCapture());
        for (int i = 0; i < 9; i++) {
            assertFalse(order.startCapture());
        }
        order.focus(0, -23, 17, 101);
        assertTrue(order.startCapture());
        assertEquals(12_000_000L, FreeView.tickBudget(0, 20, 0));
        assertEquals(2_000_000L, FreeView.tickBudget(100, 20, 0));
        assertEquals(4_000_000L, FreeView.tickBudget(100, 20, 32));
        assertEquals(6_000_000L, FreeView.tickBudget(100, 20, 1000));
        assertEquals(9_500_000L, FreeView.tickBudget(100, 5, 0));
    }

    @Test
    void diagonalMotionNeverSkipsACornerOfTheInnerSquare() {
        order.focus(0, -24, 16, 10);
        order.focus(0, -23, 17, 20);
        assertEquals(
            close,
            order.next(new LinkedHashSet<>(Arrays.asList(key(-21, 19), close)), none, none, false, false));
    }

    @Test
    void preferMotionWithinARingAndForgetTheViewWhenLeaving() {
        order.focus(-1, -24, 17, 10);
        order.focus(-1, -23, 17, 20);
        long behind = key(-24, 17), ahead = key(-22, 17);
        assertEquals(ahead, order.next(new LinkedHashSet<>(Arrays.asList(behind, ahead)), none, none, false, false));
        assertTrue(order.active(-1, 21));
        assertFalse(order.active(0, 21));
        assertFalse(order.active(-1, 2_100_000_020L));
        order.reset();
        assertFalse(order.active(-1, 22));
    }

    @Test
    void continuousTravelAlsoServicesTheRevisitQueue() {
        for (int i = 1; i <= 24; i++) {
            order.focus(0, i, 0, i);
            assertEquals(i % 8 == 0, order.updatesFirst());
        }
        for (int i = 0; i < 7; i++) assertFalse(order.updatesFirst());
        order.reset();
        assertFalse(order.updatesFirst());
    }

    @Test
    void oldestInEachQueueAdvancesEvenIfOnlyOneChunkFitsPerFrame() {
        order.focus(0, -23, 17, 100);
        int fresh = 0, updates = 0;
        for (int i = 0; i < 64; i++) {
            boolean revisit = order.updatesFirst();
            // The close request is renewed every frame, while the far request has been waiting.
            Long next = order.next(queue, none, none, false, revisit);
            if (next != null && next == far) {
                if (revisit) {
                    updates++;
                } else {
                    fresh++;
                }
            }
        }
        assertEquals(7, fresh);
        assertEquals(1, updates);
    }
}
