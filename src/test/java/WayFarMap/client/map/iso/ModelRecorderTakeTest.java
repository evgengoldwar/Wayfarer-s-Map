package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.renderer.Tessellator;

import org.junit.jupiter.api.Test;

class ModelRecorderTakeTest {

    @Test
    void matchesSubmissionOrderAndLayersAcrossPassesAndIncompleteQuads() throws Exception {
        Tessellator tessellator = new Tessellator();
        assertTrue(TessAccess.reflect());
        FreeMesher.Ints target = new FreeMesher.Ints(), expected = new FreeMesher.Ints();
        target.data = new int[4];
        target.add(1234);
        expected.add(1234);
        assertTrue(ModelRecorder.take(tessellator, target));
        for (int flags = 0; flags < 8; flags++) {
            for (int vertices : new int[] { 0, 3, 4, 7, 8, 11, 64 }) {
                if ((flags & 1) != 0) tessellator.setColorRGBA(1, 23, 45, 67);
                if ((flags & 2) != 0) tessellator.setBrightness(0x00A00040);
                for (int i = 0; i < vertices; i++) {
                    int x = i % 4 == 1 || i % 4 == 2 ? 1 : 0;
                    int y = i % 4 >= 2 ? 1 : 0;
                    if ((flags & 4) != 0) {
                        tessellator.addVertexWithUV(x, y, 0, x * 0.125 + (i / 4) * 0.025, y);
                    } else {
                        tessellator.addVertex(x, y, 0);
                    }
                }
                takeSnapshot(tessellator, expected);
                assertTrue(ModelRecorder.take(tessellator, target));
                assertTrue(TessAccess.drawing(tessellator));
                assertEquals(0, TessAccess.vertexCount(tessellator));
                assertEquals(0, TessAccess.index(tessellator));
                assertArrayEquals(expected.copy(), target.copy());
            }
        }
        TessAccess.discard(tessellator);
    }

    /** Previous snapshot-based conversion as a reference, including missing per-vertex attributes. */
    private static void takeSnapshot(Tessellator tessellator, FreeMesher.Ints target) throws Exception {
        if (TessAccess.vertexCount(tessellator) < 4) return;
        TessAccess.RawQuads state = TessAccess.snapshot(tessellator);
        if (state == null) return;
        int from = target.size;
        int count = state.data.length / 8 & ~3;
        for (int v = 0; v < count; v++) {
            int b = v * 8;
            for (int k = 0; k < 5; k++) {
                target.add(state.data[b + k]);
            }
            target.add(state.colored ? state.data[b + 5] : -1);
            target.add(state.lit ? state.data[b + 7] : FreeMesher.light(15, 15));
        }
        ModelQuads.layerOverlays(target.data, from, target.size, 7, true);
    }
}
