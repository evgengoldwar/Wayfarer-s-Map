package WayFarMap.share;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** The world border in chunks, and a sliding window for allocating new files (shared across dimensions and teams). */
final class UploadLimits {

    static final int BORDER = 1_875_000;
    static final int NEW_REGIONS_PER_MINUTE = 120;
    private final Map<UUID, ArrayDeque<Long>> created = new HashMap<>();

    static boolean inside(int x, int z) {
        return x >= -BORDER && x <= BORDER && z >= -BORDER && z <= BORDER;
    }

    boolean reserve(UUID player, long now) {
        ArrayDeque<Long> times = created.computeIfAbsent(player, id -> new ArrayDeque<>());
        while (!times.isEmpty() && times.peek() <= now - 60_000L) {
            times.remove();
        }
        if (times.size() >= NEW_REGIONS_PER_MINUTE) {
            return false;
        }
        times.add(now);
        return true;
    }

    /** Earliest time a rejected allocation can be retried on the storage thread. */
    long retryAt(UUID player) {
        return created.get(player)
            .getFirst() + 60_000L;
    }

    /** Do not reset the limit on logout: a reconnect within the minute must keep the same budget. */
    void expire(long now) {
        created.values()
            .removeIf(times -> times.getLast() <= now - 60_000L);
    }
}
