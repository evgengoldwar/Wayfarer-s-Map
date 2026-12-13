package WayFarMap.client;

import java.nio.ByteBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.client.map.DioramaTerrain;

/** A solid cutout of the terrain, in local block coordinates. Reused across frames and camera rotations. */
final class DioramaMesh {

    private static final int VERTEX_BYTES = 16;
    private static final int EDGE = 0x77777B;
    private final DioramaTerrain terrain = new DioramaTerrain();
    private ByteBuffer vertices;
    private float[] heights = new float[0];
    private int side, reference, lighting;
    private float relief;

    DioramaTerrain terrain() {
        return terrain;
    }

    /** Compress tall cliffs and deep drops so the whole island fits. The first few steps keep their shape. */
    float height(double y) {
        double dy = y - reference;
        return (float) (dy * relief / (relief + Math.abs(dy)));
    }

    void update(boolean dirty, int width, int y, float[] tint) {
        int light = Math.round(tint[0] * 32) << 12 | Math.round(tint[1] * 32) << 6 | Math.round(tint[2] * 32);
        if (!dirty && side == width && reference == y && lighting == light) {
            return;
        }
        side = width;
        reference = y;
        relief = side * 0.26f;
        lighting = light;
        int count = side * side;
        if (heights.length < count) {
            heights = new float[count];
            // One top per cell, one wall per shared edge at most and the four outside edges.
            vertices = BufferUtils.createByteBuffer((3 * count + 2 * side) * 4 * VERTEX_BYTES);
        }
        vertices.clear();
        float bottom = -2;
        for (int i = 0; i < count; i++) {
            heights[i] = terrain.height(i) == 0 ? Float.NaN : height(terrain.height(i));
            if (!Float.isNaN(heights[i])) {
                bottom = Math.min(bottom, heights[i] - 2);
            }
        }
        for (int i = 0; i < count; i++) {
            float h = heights[i];
            if (Float.isNaN(h)) {
                continue;
            }
            int x = i % side, z = i / side;
            int color = lit(terrain.color(i), tint, terrain.light(i));
            vertex(x, h, z, color);
            vertex(x, h, z + 1, color);
            vertex(x + 1, h, z + 1, color);
            vertex(x + 1, h, z, color);
            wall(x, z, x, z + 1, h, x > 0 ? i - 1 : -1, color, bottom);
            wall(x + 1, z, x + 1, z + 1, h, x + 1 < side ? i + 1 : -1, color, bottom);
            wall(x, z, x + 1, z, h, z > 0 ? i - side : -1, color, bottom);
            wall(x, z + 1, x + 1, z + 1, h, z + 1 < side ? i + side : -1, color, bottom);
        }
        vertices.flip();
    }

    private static int lit(int color, float[] tint, int level) {
        float lamp = level / 15f;
        int r = (int) ((color >> 16 & 255) * Math.max(tint[0], lamp));
        int g = (int) ((color >> 8 & 255) * Math.max(tint[1], lamp * 0.88f));
        int b = (int) ((color & 255) * Math.max(tint[2], lamp * 0.62f));
        return r << 16 | g << 8 | b;
    }

    private void wall(int x, int z, int x1, int z1, float top, int neighbor, int color, float bottom) {
        boolean edge = neighbor < 0 || Float.isNaN(heights[neighbor]);
        float base = edge ? bottom : heights[neighbor];
        if (base >= top) {
            return;
        }
        if (edge) {
            color = (color & 0xFCFCFC) >> 2;
            color += (EDGE & 0xFEFEFE) >> 1;
        }
        int shade = x == x1 ? 156 : 203;
        color = ((color & 0xFF00FF) * shade >> 8 & 0xFF00FF) | ((color & 0xFF00) * shade >> 8 & 0xFF00);
        vertex(x, base, z, color);
        vertex(x, top, z, color);
        vertex(x1, top, z1, color);
        vertex(x1, base, z1, color);
    }

    private void vertex(float x, float y, float z, int rgb) {
        vertices.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255);
        vertices.putFloat(x).putFloat(y).putFloat(z);
    }

    void draw() {
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL11.glInterleavedArrays(GL11.GL_C4UB_V3F, 0, vertices);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, vertices.remaining() / VERTEX_BYTES);
        } finally {
            GL11.glPopClientAttrib();
        }
    }
}
