package WayFarMap.client;

import java.util.HashSet;
import java.util.Set;

/** A single broken mob renderer does not imply a broken framebuffer. Render thread only. */
final class MobIconFailures {

    private static final int LIMIT = 5;
    private final Set<Class<?>> types = new HashSet<>();

    boolean failed(Class<?> type) {
        return types.add(type) && disabled();
    }

    boolean disabled() {
        return types.size() >= LIMIT;
    }

    void clear() {
        types.clear();
    }
}
