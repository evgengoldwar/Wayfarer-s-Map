package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class RegionViewportTest {

    @Test
    void exactEdgeNeverSubmitsAnInvisibleNeighborToTheTextureQueue() {
        for (int height : new int[] { 511, 512 }) {
            RegionRenderer view = new RegionRenderer(1279.5, height / 2.0, 1, 0, 0, 2559, height);
            for (int frame = 0; frame < 8; frame++) {
                Set<Integer> drawn = new HashSet<>();
                view.draw((x, z) -> {
                    assertTrue(view.visible());
                    assertEquals(0, z);
                    assertTrue(drawn.add(x));
                });
                assertEquals(5, view.count());
                assertEquals(5, drawn.size());
                assertTrue(drawn.contains(4));
            }
        }
    }

    @Test
    void boundariesOnBothAxesAndFractionalScales() {
        for (int edge : new int[] { 0, 1, 15, 16, 17, 511, 512, 513, 1023, 1024, 1025 }) {
            for (int start : new int[] { edge, -edge }) {
                for (double zoom : new double[] { 0.125, 0.25, 0.5, 1, 2, 4 }) {
                    int span = (int) (512 / zoom);
                    double center = start + span / 2.0;
                    RegionRenderer view = new RegionRenderer(center, center, zoom, -9, 17, 512, 512);
                    Set<Long> cells = new HashSet<>();
                    view.draw((x, z) -> {
                        assertTrue(view.visible());
                        assertTrue(cells.add(((long) x << 32) | (z & 0xFFFFFFFFL)));
                    });
                    int first = Math.floorDiv(start, 512);
                    int last = Math.floorDiv(start + span - 1, 512);
                    assertEquals((last - first + 1) * (last - first + 1), view.count());
                    assertEquals(view.count(), cells.size());
                    for (int x = first; x <= last; x++) {
                        for (int z = first; z <= last; z++) {
                            assertTrue(cells.contains(((long) x << 32) | (z & 0xFFFFFFFFL)));
                        }
                    }
                }
            }
        }
    }
}
