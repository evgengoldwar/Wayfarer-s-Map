package WayFarMap.client.map.iso;

import java.util.Set;

/** Render-thread ordering for the chunks that still need the live world and its mod renderers. */
final class CaptureOrder {

    private static final long VIEW_TIMEOUT = 2_000_000_000L;
    private int dimension, cx, cz, dx, dz, freshServed, updatesServed, contended;
    private long lastFrame;
    private boolean focused, captured;

    void focus(int id, int x, int z, long now) {
        if (!focused || id != dimension || now - lastFrame > VIEW_TIMEOUT) {
            dx = dz = 0;
        } else if (x != cx || z != cz) {
            dx = Integer.compare(x, cx);
            dz = Integer.compare(z, cz);
        }
        dimension = id;
        cx = x;
        cz = z;
        lastFrame = now;
        focused = true;
        captured = false;
    }

    boolean active(int id, long now) {
        return focused && id == dimension && now - lastFrame <= VIEW_TIMEOUT;
    }

    /** Minecraft may run ten catch-up ticks before drawing again. Spend at most one full capture slice. */
    boolean startCapture() {
        if (captured) return false;
        captured = true;
        return true;
    }

    void reset() {
        focused = false;
        freshServed = updatesServed = contended = 0;
        dx = dz = 0;
    }

    /** Revisited chunks must also get turns when travel continuously supplies new chunks. */
    boolean updatesFirst() {
        return (++contended & 7) == 0;
    }

    boolean central(long key) {
        return ring(key) <= 2;
    }

    private int ring(long key) {
        return Math.max(Math.abs((int) (key >> 32) - cx), Math.abs((int) key - cz));
    }

    /** Complete each square around the camera. Within it, prefer the side the camera is moving toward. */
    Long next(Set<Long> queue, Set<Long> checking, Set<Long> unfinished, boolean busy, boolean revisit) {
        Long best = null;
        long priority = Long.MAX_VALUE;
        // Count each queue separately. When only one chunk fits in each frame, a shared counter
        // could give every FIFO turn to the same queue that also goes first every eighth frame.
        boolean oldest = ((revisit ? updatesServed : freshServed) & 7) == 7;
        for (Long key : queue) {
            if (checking.contains(key) || busy && unfinished.contains(key)) {
                continue;
            }
            if (oldest) {
                best = key;
                break;
            }
            int x = (int) (key >> 32) - cx, z = (int) (long) key - cz;
            long score = 5L * ring(key) + 2 - Integer.signum(x) * dx - Integer.signum(z) * dz;
            if (score < priority) {
                priority = score;
                best = key;
            }
        }
        if (best != null) {
            if (revisit) {
                updatesServed++;
            } else {
                freshServed++;
            }
        }
        return best;
    }
}
