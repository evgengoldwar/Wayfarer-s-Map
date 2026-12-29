package WayFarMap.client.map;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded unacknowledged packets. A retry reuses its receipt, so even a late reply can complete it. */
final class UploadWindow<T> {

    private static final AtomicLong NEXT = new AtomicLong();
    private static final int CAPACITY = 64;
    // Give the server at least two five-second flush intervals before repeating the same upload.
    static final long RETRY_MS = 12_000;
    private static final int MAX_RETRIES = 15;

    private static final class Pending<T> {

        final T packet;
        long retryAt;
        int retries;

        Pending(T packet, long now) {
            this.packet = packet;
            retryAt = now + RETRY_MS;
        }
    }

    private final Map<Long, Pending<T>> pending = new LinkedHashMap<>();
    private boolean failed;
    private boolean answered;
    private long firstDeadline;

    boolean full() {
        return pending.size() >= CAPACITY;
    }

    long track(T packet, long now) {
        if (full()) throw new IllegalStateException("Upload window full");
        if (pending.isEmpty()) firstDeadline = now + 2 * RETRY_MS;
        long receipt = NEXT.incrementAndGet();
        pending.put(receipt, new Pending<>(packet, now));
        return receipt;
    }

    void confirm(long receipt) {
        if (pending.remove(receipt) != null) answered = true;
    }

    /** Backfill only. One retry allows for a lost reply. Don't keep filling an unresponsive dimension. */
    boolean abandonUnanswered(long now) {
        if (answered || pending.isEmpty() || now < firstDeadline) return false;
        pending.clear();
        failed = true;
        return true;
    }

    T retry(long now) {
        Iterator<Pending<T>> it = pending.values()
            .iterator();
        while (it.hasNext()) {
            Pending<T> entry = it.next();
            if (now < entry.retryAt) continue;
            if (++entry.retries > MAX_RETRIES) {
                // A dimension may be unavailable indefinitely. Move on, leaving this layer for next login.
                failed = true;
                it.remove();
                continue;
            }
            entry.retryAt = now + RETRY_MS;
            return entry.packet;
        }
        return null;
    }

    boolean empty() {
        return pending.isEmpty();
    }

    boolean takeFailure() {
        boolean result = failed;
        failed = false;
        answered = false;
        return result;
    }
}
