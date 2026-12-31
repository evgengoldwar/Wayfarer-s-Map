package WayFarMap.client.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Low priority passes over the chunks that the surface scanner has already visited. Only coordinates survive
 * between client ticks. The Minecraft world, block colours and map pixels never leave the client thread.
 */
final class BackgroundCaveScan {

    private static final long BUDGET_NANOS = 1_000_000L;
    private static final int MAX_LAYERS_PER_TICK = 4;

    enum Result {
        MAPPED,
        DEFERRED,
        UNLOADED
    }

    interface Scanner {

        Result scan(int cx, int cz, int layer);
    }

    private static final class Job {

        final long key;
        int layer;
        int waits;
        boolean changed;

        Job(long key) {
            this.key = key;
        }
    }

    private final Map<Long, Job> jobs = new LinkedHashMap<>();
    private final LongSupplier clock;
    private int layers;
    private int completed;
    private long lastNanos;

    BackgroundCaveScan() {
        this(System::nanoTime);
    }

    BackgroundCaveScan(LongSupplier clock) {
        this.clock = clock;
    }

    boolean enabled() {
        return layers != 0;
    }

    int size() {
        return jobs.size();
    }

    void logProgress() {
        FlatLog.log("BACKGROUND_CAVES mapped=" + completed + " queuedChunks=" + size() + " lastTickNs=" + lastNanos);
    }

    private static int distance(long key, int x, int z) {
        return Math.max(Math.abs((int) (key >> 32) - x), Math.abs((int) key - z));
    }

    /** Also pick up stationary players who turned the option on after the surface had finished mapping. */
    void start(int layers, Iterable<Long> mapped, int x, int z, int radius) {
        this.layers = layers;
        List<Long> nearby = new ArrayList<>();
        for (Long key : mapped) {
            if (distance(key, x, z) <= radius) nearby.add(key);
        }
        nearby.sort(Comparator.comparingInt(key -> distance(key, x, z)));
        for (Long key : nearby) offer(key);
    }

    void reset() {
        jobs.clear();
        layers = completed = 0;
        lastNanos = 0;
    }

    /** Repeated changes coalesce. A busy chunk must still reach the top layer and yield to its neighbours. */
    void offer(long key) {
        if (!enabled()) return;
        Job job = jobs.computeIfAbsent(key, Job::new);
        if (job.layer != 0) job.changed = true;
    }

    void forget(int x, int z) {
        if (!jobs.isEmpty()) jobs.remove(((long) x << 32) | (z & 0xFFFFFFFFL));
    }

    void forgetRegion(int rx, int rz) {
        int shift = MapRegion.SHIFT - 4;
        jobs.keySet()
            .removeIf(k -> (int) (k >> 32) >> shift == rx && k.intValue() >> shift == rz);
    }

    /** Stop between chunk layers. A single scan is atomic and may overrun the time budget. */
    void tick(int limit, Scanner scanner) {
        lastNanos = 0;
        if (jobs.isEmpty()) return;
        long start = clock.getAsLong();
        int attempts = Math.min(MAX_LAYERS_PER_TICK, limit);
        Iterator<Job> it = jobs.values()
            .iterator();
        List<Job> later = null;
        while (attempts > 0 && it.hasNext() && clock.getAsLong() - start < BUDGET_NANOS) {
            Job job = it.next();
            Result result;
            do {
                attempts--;
                result = scanner.scan((int) (job.key >> 32), (int) job.key, job.layer);
                if (result != Result.MAPPED) break;
                completed++;
                job.waits = 0;
                job.layer++;
            } while (job.layer < layers && attempts > 0 && clock.getAsLong() - start < BUDGET_NANOS);

            // A cold region normally becomes ready next tick. Keep its place near the player while giving
            // other chunks a turn now. Only prolonged reads should yield to the entire queue.
            if (result == Result.DEFERRED && ++job.waits < 4) continue;
            if (result == Result.MAPPED && job.layer < layers) continue;
            it.remove();
            if (result == Result.DEFERRED || result == Result.MAPPED && job.changed) {
                if (later == null) later = new ArrayList<>();
                job.waits = 0;
                later.add(result == Result.DEFERRED ? job : new Job(job.key));
            }
        }
        if (later != null) {
            for (Job job : later) jobs.put(job.key, job);
        }
        lastNanos = clock.getAsLong() - start;
    }
}
