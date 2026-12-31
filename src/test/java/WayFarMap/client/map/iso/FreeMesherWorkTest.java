package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

class FreeMesherWorkTest {

    private static final int ID = 3901, SLOT = ID << 4;

    private static byte[] kinds(String name) throws ReflectiveOperationException {
        Field field = FreeBlocks.class.getDeclaredField(name);
        field.setAccessible(true);
        return (byte[]) field.get(null);
    }

    @Test
    void allCoordinatesGoToExactlyTwoPassesWithoutMixingTextureAndModelFlags() {
        for (int cell = 0; cell <= 0xFFFF; cell++) {
            int model = cell | FreeMesher.SPECIAL_MODEL;
            int textures = model | FreeMesher.SPECIAL_TEXTURES_ONLY;
            assertEquals(cell, textures & 0xFFFF);
            assertEquals(0, model & FreeMesher.SPECIAL_TEXTURES_ONLY);
            for (int list = 0; list < 4; list++) {
                assertEquals(list >= 2, FreeViewSpecials.inList(cell, list));
                assertEquals(list < 2, FreeViewSpecials.inList(model, list));
                assertEquals(list < 2, FreeViewSpecials.inList(textures, list));
            }
        }
    }

    @Test
    void missingAtlasRoutesRecordedModelsToTheModelPassEvenWhenEmpty() throws Exception {
        byte[] draw = kinds("FAST_DRAW");
        byte old = draw[SLOT];
        try {
            draw[SLOT] = 1 + FreeBlocks.DRAW_SPECIAL;
            ChunkBlocks blocks = new ChunkBlocks(0, 255, new int[65536], null, null, null);
            blocks.cells[0] = blocks.cells[0xFFFF] = ID;
            blocks.setModels(new int[] { 0xFFFF }, new int[] { 0 }, new int[] { 0, 0 }, new int[0], new String[0]);
            FreeAccess access = new FreeAccess(null, new FreeAccess.Source() {

                @Override
                public ChunkBlocks chunk(int cx, int cz) {
                    return cx == -23 && cz == 17 ? blocks : null;
                }

                @Override
                public long time(int cx, int cz) {
                    return chunk(cx, cz) == null ? 0 : 1;
                }
            }, true);
            FreeMesher mesher = new FreeMesher(access);
            mesher.makeColumns = false;
            FreeBlocks.withColors(new FreeBlocks.Colors(), () -> {
                FreeMesher.Result result = mesher.build(-23, 17);
                assertArrayEquals(new int[] { 0, 0xFFFF | FreeMesher.SPECIAL_MODEL }, result.specials);
                assertEquals(-1, result.around3[4].model(0));
                assertEquals(0, result.around3[4].model(0xFFFF));
            });
        } finally {
            draw[SLOT] = old;
        }
    }

    @Test
    void cubeNeedsSixOpaqueNeighboursWithinTheSectionAndNoExtendedMetadata() throws Exception {
        byte[] draw = kinds("FAST_DRAW"), opaque = kinds("FAST_OPAQUE");
        byte old = draw[SLOT], oldOpaque = opaque[SLOT];
        try {
            draw[SLOT] = 1 + FreeBlocks.DRAW_CUBE;
            opaque[SLOT] = 1;
            ChunkBlocks blocks = new ChunkBlocks(5, 23, new int[19 * 256], null, null, null);
            Arrays.fill(blocks.cells, ID | ChunkBlocks.OPEN_SKY);
            assertTrue(FreeMesher.enclosedCube(blocks, 8, 8, 8));
            for (int[] n : FreeMesher.NEXT) {
                int i = ChunkBlocks.index(8 + n[0], 8 + n[1], 8 + n[2], blocks.yMin);
                blocks.cells[i] = ChunkBlocks.OPEN_SKY;
                assertFalse(FreeMesher.enclosedCube(blocks, 8, 8, 8));
                blocks.cells[i] = ID;
            }
            opaque[SLOT] = 0;
            assertFalse(FreeMesher.enclosedCube(blocks, 8, 8, 8));
            opaque[SLOT] = 1;
            for (int y : new int[] { 5, 15, 16, 23 }) {
                assertFalse(FreeMesher.enclosedCube(blocks, 8, y, 8));
            }
            for (int edge : new int[] { 0, 15 }) {
                assertFalse(FreeMesher.enclosedCube(blocks, edge, 8, 8));
                assertFalse(FreeMesher.enclosedCube(blocks, 8, 8, edge));
            }
            blocks.metas = new short[blocks.cells.length];
            blocks.metas[ChunkBlocks.index(7, 8, 8, blocks.yMin)] = 16;
            assertFalse(FreeMesher.enclosedCube(blocks, 8, 8, 8));
        } finally {
            draw[SLOT] = old;
            opaque[SLOT] = oldOpaque;
        }
    }
}
