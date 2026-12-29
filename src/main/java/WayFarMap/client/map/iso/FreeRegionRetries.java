package WayFarMap.client.map.iso;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The loader records failed region reads. Render requests must respect the same retry deadline. */
final class FreeRegionRetries {

    private static final long SECOND = 1_000_000_000L;
    private static final long MAX_DELAY = 30 * SECOND;

    private static final class Retry {

        final long delay, deadline;

        Retry(long delay, long now) {
            this.delay = delay;
            deadline = now + delay;
        }
    }

    private final Map<Long, Retry> failures = new ConcurrentHashMap<>();

    void failed(long key, long now) {
        Retry last = failures.get(key);
        failures.put(key, new Retry(last == null ? SECOND : Math.min(MAX_DELAY, last.delay * 2), now));
    }

    void succeeded(long key) {
        failures.remove(key);
    }

    boolean ready(long key, long now) {
        Retry retry = failures.get(key);
        return retry == null || now - retry.deadline >= 0;
    }

    /** After three consecutive I/O failures let the current picture finish with a warning. Retries continue. */
    boolean unavailable(long key) {
        Retry retry = failures.get(key);
        return retry != null && retry.delay >= 4 * SECOND;
    }

    boolean hasFailures() {
        return !failures.isEmpty();
    }
}
