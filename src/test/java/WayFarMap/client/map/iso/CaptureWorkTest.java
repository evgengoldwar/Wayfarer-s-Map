package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

import org.junit.jupiter.api.Test;

class CaptureWorkTest {

    @Test
    void missingSectionKeepsIndividualSkyHeightsAndDoesNotTouchAdjacentCells() {
        int[] heights = new int[256], cells = new int[6 * 256];
        Arrays.fill(cells, -1);
        for (int i = 0; i < heights.length; i++) {
            heights[i] = 60 + (i & 7);
        }
        BlockCapture.fillAir(cells, 256, 60, 63, heights);
        for (int i = 0; i < cells.length; i++) {
            int y = 59 + (i >> 8);
            int expected = y < 60 || y > 63 ? -1 : y >= heights[i & 255] ? ChunkBlocks.OPEN_SKY : 0;
            assertEquals(expected, cells[i]);
        }
        BlockCapture.fillAir(cells, 256, 60, 63, null);
        for (int i = 0; i < cells.length; i++) {
            assertEquals(i < 256 || i >= 5 * 256 ? -1 : ChunkBlocks.OPEN_SKY, cells[i]);
        }
    }

    @Test
    void onlySkipWhenTheBlockItselfRulesOutATileForTheWholeMetadata() {
        Block block = new Block(Material.iron) {

            @Override
            public boolean hasTileEntity(int meta) {
                if (meta == 7) throw new IllegalStateException();
                return meta == 0x8002;
            }
        };
        assertFalse(ModelCache.mayRecord(block, 2));
        assertTrue(ModelCache.mayRecord(block, 0x8002));
        assertTrue(ModelCache.mayRecord(block, 7));
        assertTrue(ModelCache.mayRecord(null, 0));
    }

    @Test
    void sparsePackingKeepsCellOrderAndRemapsSpritesWithoutMergingDifferentLight() {
        ChunkBlocks blocks = new ChunkBlocks(100, 103, new int[1024], new int[256], new int[256], new int[256]);
        Map<Integer, ModelCache.Model> made = new HashMap<>();
        BitSet chosen = new BitSet();
        ModelCache.Model bright = shape(0, 0xFF, "pipe");
        ModelCache.Model empty = new ModelCache.Model(3, new int[0], new String[0]);
        empty.nothing = true;
        put(made, chosen, 1023, bright);
        put(made, chosen, 800, empty);
        put(made, chosen, 256, shape(1, 0xFF, "other", "pipe"));
        put(made, chosen, 255, shape(0, 0x22, "pipe"));
        put(made, chosen, 0, bright);
        // Cached but absent from this copy.
        made.put((100 << 8) + 99, bright);
        ModelCache.packModels(blocks, made, chosen, 3 * BlockModels.QUAD);
        assertArrayEquals(new int[] { 0, 255, 256, 800, 1023 }, blocks.modelCells);
        assertArrayEquals(new int[] { 0, 1, 0, 2, 0 }, blocks.modelShapes);
        assertArrayEquals(new String[] { "pipe", "other" }, blocks.modelSprites);
        assertEquals(2 * BlockModels.QUAD, blocks.modelData.length);
        assertEquals(0xFF, blocks.modelData[3]);
        assertEquals(0x22, blocks.modelData[3 + BlockModels.QUAD]);
        assertEquals(blocks.quadsFrom(3), blocks.quadsTo(3));
    }

    private static void put(Map<Integer, ModelCache.Model> made, BitSet chosen, int index, ModelCache.Model model) {
        chosen.set(index);
        made.put((100 << 8) + index, model);
    }

    private static ModelCache.Model shape(int sprite, int light, String... names) {
        int[] data = new int[BlockModels.QUAD];
        data[0] = sprite;
        data[3] = light;
        return new ModelCache.Model(3, data, names);
    }
}
