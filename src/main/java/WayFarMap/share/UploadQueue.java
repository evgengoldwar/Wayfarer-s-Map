package WayFarMap.share;

import java.util.ArrayDeque;
import java.util.List;

/** One player's pending packets. Count records until the writer has finished, including the ones it owns. */
final class UploadQueue {

    static final int CAPACITY = 2048;
    static final int PER_SECOND = 400;
    final String group;

    static final class Part {

        final int dimension;
        final List<ChunkRecord> records;
        final long receipt;

        Part(int dimension, List<ChunkRecord> records, long receipt) {
            this.dimension = dimension;
            this.records = records;
            this.receipt = receipt;
        }
    }

    private final ArrayDeque<Part> pending = new ArrayDeque<>();
    private final ArrayDeque<Part> delayed = new ArrayDeque<>();
    private long delayedUntil;
    private int size;
    private long resetAt;
    private int remaining;

    UploadQueue(String group) {
        this.group = group;
    }

    boolean offer(Part part) {
        int n = part.records.size();
        if (n == 0 || n > PER_SECOND || n > CAPACITY - size) return false;
        size += n;
        pending.add(part);
        return true;
    }

    Part next(long now) {
        if (now >= resetAt) {
            resetAt = now + 1000;
            remaining = PER_SECOND;
        }
        ArrayDeque<Part> available = !delayed.isEmpty() && now >= delayedUntil ? delayed : pending;
        Part part = available.peek();
        if (part == null || part.records.size() > remaining) return null;
        remaining -= part.records.size();
        return available.remove();
    }

    /** The part remains charged against CAPACITY, including while its writer result is in transit. */
    void defer(Part part, long until) {
        delayed.add(part);
        delayedUntil = Math.max(delayedUntil, until);
    }

    boolean empty() {
        return size == 0;
    }

    void finish(Part part) {
        size -= part.records.size();
    }
}
