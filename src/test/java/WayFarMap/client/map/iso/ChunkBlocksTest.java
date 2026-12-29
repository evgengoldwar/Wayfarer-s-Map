package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class ChunkBlocksTest {

    private static ChunkBlocks sample() {
        return new ChunkBlocks(50, 50, new int[256], new int[256], new int[256], new int[256]);
    }

    @Test
    void extendedMetadataChangesAreVisibleAtTheRightPosition() {
        ChunkBlocks old = sample(), next = sample();
        int i = 3 + 16 * 7;
        old.cells[i] = next.cells[i] = 1;
        old.metas = new short[256];
        next.metas = new short[256];
        old.metas[i] = 16;
        next.metas[i] = (short) 0x8000;
        assertNotEquals(old.signature(), next.signature());
        assertFalse(next.onlyNoiseChanged(old));
        assertArrayEquals(new int[] { 3, 50, 7, 3, 50, 7 }, next.changedBox(old));
    }
}
