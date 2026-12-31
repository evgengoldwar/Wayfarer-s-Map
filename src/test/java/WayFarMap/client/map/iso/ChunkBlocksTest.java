package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkBlocksTest {

    private static ChunkBlocks sample() {
        return new ChunkBlocks(50, 50, new int[256], new int[256], new int[256], new int[256]);
    }

    @Test
    void finishingTheSameGeometryMustReplaceThePendingCopy() {
        ChunkBlocks partial = sample(), complete = sample();
        partial.modelsPending = true;
        assertFalse(complete.sameAs(partial));
        assertFalse(complete.onlyNoiseChanged(partial));
        assertNotEquals(complete.signature(), partial.signature());
        assertNotEquals(complete.quietSignature(), partial.quietSignature());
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

    @Test
    void chargesModelArraysAndKeepsTheChargeStableWhenDrawing() {
        ChunkBlocks copy = sample();
        int base = copy.weight();
        copy.setModels(new int[] { 4 }, new int[] { 0 }, new int[] { 0, 1000 }, new int[1000], new String[1]);
        copy.metas = new short[256];
        int charged = copy.weight();
        assertTrue(charged >= base + 1000 + 128);
        copy.modelCovers = new long[24];
        copy.modelLod = new int[1];
        assertEquals(charged, copy.weight());
    }
}
