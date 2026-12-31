package WayFarMap.client.integration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/** Bounded server query. Prefer the player's dimension, then the machines nearest the player there. */
final class NearbyMachines {

    private static final Comparator<int[]> COORDINATES = Comparator.<int[]>comparingInt(p -> p[0])
        .thenComparingInt(p -> p[1])
        .thenComparingInt(p -> p[2])
        .thenComparingInt(p -> p[3]);

    private final int limit;
    private final Comparator<int[]> nearest;
    private final PriorityQueue<int[]> selected;

    NearbyMachines(int dimension, double x, double y, double z, int limit) {
        this.limit = limit;
        nearest = Comparator.<int[]>comparingDouble(p -> {
            if (p[0] != dimension) {
                return Double.POSITIVE_INFINITY;
            }
            double dx = p[1] + 0.5 - x, dy = p[2] + 0.5 - y, dz = p[3] + 0.5 - z;
            return dx * dx + dy * dy + dz * dz;
        })
            .thenComparing(COORDINATES);
        selected = new PriorityQueue<>(nearest.reversed());
    }

    void add(int dimension, int x, int y, int z) {
        int[] point = { dimension, x, y, z };
        if (selected.size() == limit) {
            if (nearest.compare(point, selected.peek()) >= 0) {
                return;
            }
            selected.remove();
        }
        selected.add(point);
    }

    List<int[]> positions() {
        List<int[]> points = new ArrayList<>(selected);
        points.sort(nearest);
        return points;
    }

    /** Crossing between two selected machines changes their order, but needs no new request. */
    String key() {
        List<int[]> points = new ArrayList<>(selected);
        points.sort(COORDINATES);
        StringBuilder key = new StringBuilder();
        for (int[] p : points) {
            key.append(p[0])
                .append(',')
                .append(p[1])
                .append(',')
                .append(p[2])
                .append(',')
                .append(p[3])
                .append(';');
        }
        return key.toString();
    }
}
