package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class ModelShadingTest {

    @Test
    void lowRotatedCornerUsesADifferentShadingKeyThanTheWall() {
        double corner = Math.nextDown(2.0);
        assertEquals(1.0, Math.floor(corner));
        assertEquals(3.0, Math.floor(corner + 1));
        long low = ModelCache.shadingContext(37, -376, 1, 213);
        long high = ModelCache.shadingContext(37, -376, 44, 213);
        assertNotEquals(low, high);
        assertEquals(high, ModelCache.shadingContext(37, -376, 45, 213));
        assertEquals(low, ModelCache.shadingContext(37, -420, 1, 318));
    }

    @Test
    void unknownSurroundingsNeverBecomeShareableAndDistantKeysAreUnchanged() {
        assertEquals(0L, ModelCache.shadingContext(0L, 0, 1, 0));
        assertEquals(0L, ModelCache.shadingContext(0L, 102, 64, -201));
        assertEquals(37L, ModelCache.shadingContext(37L, -376, 44, 213));
    }

    @Test
    void nearOriginAxesAreIndependentIncludingNegativePositions() {
        Set<Long> keys = new HashSet<>();
        for (int x = -4; x <= 5; x++) {
            for (int y = 0; y <= 5; y++) {
                for (int z = -4; z <= 5; z++) {
                    assertTrue(keys.add(ModelCache.shadingContext(53, x, y, z)));
                }
            }
        }
        assertEquals(ModelCache.shadingContext(53, 5, 5, 5), ModelCache.shadingContext(53, -5, 64, -5));
        assertNotEquals(ModelCache.shadingContext(53, 5, 5, 5), ModelCache.shadingContext(54, 5, 5, 5));
    }
}
