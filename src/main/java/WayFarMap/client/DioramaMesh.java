package WayFarMap.client;

import java.nio.ByteBuffer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import WayFarMap.client.map.DioramaTerrain;
import WayFarMap.client.map.DioramaTerrain.Layer;

/** Exposed faces of the loaded spans, in local block coordinates. Reused across frames and camera rotations. */
final class DioramaMesh {

    private final DioramaTerrain terrain = new DioramaTerrain();
    private final Batch flat = new Batch(false), textured = new Batch(true);
    private final float[] levels = new float[257];
    private int side, reference, lighting, cut;
    private float[] tint;

    DioramaTerrain terrain() {
        return terrain;
    }

    boolean visible(int index, double feet, float height) {
        return feet + height > cut && terrain.visible(index, feet, height);
    }

    /** The block atlas may have been repacked. The next frame must look up the new UVs. */
    void invalidate() {
        side = 0;
    }

    float height(double y) {
        double bounded = Math.max(0, Math.min(256, y));
        int i = Math.min(255, (int) bounded);
        return (float) (levels[i] + (levels[i + 1] - levels[i]) * (bounded - i));
    }

    /**
     * Give the blocks around each exposed top some thickness, even high above the player. Compress the empty
     * space between them more than the solid skins. All columns and models use the same monotone projection.
     */
    private void projectHeights() {
        float limit = side * 0.26f;
        for (int i = 0; i < 256; i++) {
            float weight = limit / (limit + Math.abs(i + 0.5f - reference));
            levels[i] = weight * weight;
        }
        for (int i = 0; i < side * side; i++) {
            int last = -1;
            for (Layer part = terrain.column(i); part != null && part.top > cut; part = part.below) {
                if (last != part.top) {
                    for (int y = Math.max(0, part.top - 3); y < part.top; y++) {
                        levels[y] = Math.max(levels[y], 0.68f);
                    }
                }
                last = part.bottom;
            }
        }
        float below = 0, above = 0;
        for (int y = reference - 1; y >= 0; y--) {
            below += levels[y];
            levels[y] = -below;
        }
        for (int y = reference; y < 256; y++) {
            float step = levels[y];
            levels[y] = above;
            above += step;
        }
        levels[256] = above;
        for (int y = 0; y <= 256; y++) {
            levels[y] *= limit / Math.max(limit, y < reference ? below : above);
        }
    }

    void update(boolean dirty, int width, int y, float[] tint) {
        int light = Math.round(tint[0] * 32) << 12 | Math.round(tint[1] * 32) << 6 | Math.round(tint[2] * 32);
        int origin = Math.max(0, Math.min(256, y));
        if (!dirty && side == width && reference == origin && lighting == light) {
            return;
        }
        side = width;
        reference = origin;
        lighting = light;
        this.tint = tint;
        // Cut the outside on one plane. Do not expose buried caves on the rim or stretch an island to it.
        int lowest = reference;
        for (int i = 0; i < side * side; i++) {
            Layer surface = terrain.column(i);
            if (surface != null) {
                lowest = Math.min(lowest, surface.top);
            }
        }
        cut = Math.max(0, lowest - 3);
        projectHeights();
        flat.clear();
        textured.clear();
        for (int i = 0; i < side * side; i++) {
            int x = i % side, z = i / side;
            Layer west = x > 0 ? terrain.column(i - 1) : null;
            Layer east = x + 1 < side ? terrain.column(i + 1) : null;
            Layer north = z > 0 ? terrain.column(i - side) : null;
            Layer south = z + 1 < side ? terrain.column(i + side) : null;
            int last = -1;
            for (Layer part = terrain.column(i); part != null && part.top > cut; part = part.below) {
                if (last != part.top) {
                    top(part, x, z, west, east, north, south, last >= 0);
                }
                wall(part, west, 4, x, z, x, z + 1);
                wall(part, east, 5, x + 1, z + 1, x + 1, z);
                wall(part, north, 2, x + 1, z, x, z);
                wall(part, south, 3, x, z + 1, x + 1, z + 1);
                last = part.bottom;
            }
        }
        flat.finish();
        textured.finish();
    }

    private static IIcon icon(Layer part, int face) {
        if (part.block == null) {
            return null;
        }
        try {
            IIcon icon = part.block.getIcon(face, part.meta);
            return icon != null && !"missingno".equals(icon.getIconName()) ? icon : null;
        } catch (RuntimeException | LinkageError ignored) {
            // Some modded blocks only have an in-world renderer. Use their map color.
            return null;
        }
    }

    private int lit(Layer part, IIcon icon, int face) {
        int color = icon == null ? part.color : face != 1 && part.block == Blocks.grass ? 0xFFFFFF : part.tint;
        float lamp = part.light / 15f;
        int r = (int) ((color >> 16 & 255) * Math.max(tint[0], lamp));
        int g = (int) ((color >> 8 & 255) * Math.max(tint[1], lamp * 0.88f));
        int b = (int) ((color & 255) * Math.max(tint[2], lamp * 0.62f));
        return r << 16 | g << 8 | b;
    }

    /** A wall darkens adjacent corners more than a distant overhang does. */
    private static int shade(Layer neighbor, int height) {
        int shadow = 0;
        for (Layer part = neighbor; part != null && part.top > height; part = part.below) {
            if (part.bottom <= height) {
                return 32;
            }
            shadow = 14;
        }
        return shadow;
    }

    private void top(Layer part, int x, int z, Layer west, Layer east, Layer north, Layer south, boolean covered) {
        IIcon icon = icon(part, 1);
        Batch batch = icon == null ? flat : textured;
        batch.begin(icon, lit(part, icon, 1));
        int w = shade(west, part.top), e = shade(east, part.top);
        int n = shade(north, part.top), s = shade(south, part.top);
        float h = levels[part.top];
        // A soft footprint on the actual receiver makes a floating island's separation legible at HUD scale.
        int light = covered ? 256 - 3 * (15 - part.light) : 256;
        batch.vertex(x, h, z, light - w - n, false, false);
        batch.vertex(x, h, z + 1, light - w - s, false, true);
        batch.vertex(x + 1, h, z + 1, light - e - s, true, true);
        batch.vertex(x + 1, h, z, light - e - n, true, false);
    }

    /** Subtract the occupied intervals next door. Neither a missing neighbor nor the cut edge can add material. */
    private void wall(Layer part, Layer neighbor, int face, int x, int z, int x1, int z1) {
        int high = part.top;
        int low = Math.max(cut, part.bottom);
        while (high > low) {
            if (neighbor == null || neighbor.top <= low) {
                strip(part, face, x, z, x1, z1, high, low);
                break;
            }
            if (neighbor.top < high) {
                strip(part, face, x, z, x1, z1, high, neighbor.top);
            }
            // Until the neighbor has been sampled, only its top is known.
            if (neighbor.block == null) {
                break;
            }
            high = Math.min(high, neighbor.bottom);
            neighbor = neighbor.below;
        }
    }

    private void strip(Layer part, int face, int x, int z, int x1, int z1, int high, int low) {
        IIcon icon = icon(part, face);
        Batch batch = icon == null ? flat : textured;
        int color = lit(part, icon, face);
        int light = face >= 4 ? 170 : 211;
        while (high > low) {
            int end = high - 1;
            // Group subpixel repeats on very tall sides instead of generating hundreds of tiny quads.
            while (end > low && levels[high] - levels[end] < 0.45f) {
                end--;
            }
            batch.begin(icon, color);
            batch.vertex(x, levels[end], z, light - 18, false, true);
            batch.vertex(x, levels[high], z, light, false, false);
            batch.vertex(x1, levels[high], z1, light, true, false);
            batch.vertex(x1, levels[end], z1, light - 18, true, true);
            high = end;
        }
    }

    void draw() {
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            flat.draw();
            if (textured.vertices.hasRemaining()) {
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
                Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
                textured.draw();
            }
        } finally {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glPopClientAttrib();
        }
    }

    /** Two draw calls regardless of how many block types share the atlas. */
    private static final class Batch {

        private final boolean withTexture;
        private final int stride;
        private ByteBuffer vertices = BufferUtils.createByteBuffer(65536);
        private float u0, u1, v0, v1;
        private int rgb;

        Batch(boolean withTexture) {
            this.withTexture = withTexture;
            stride = withTexture ? 24 : 16;
        }

        void clear() {
            vertices.clear();
        }

        void begin(IIcon icon, int color) {
            if (vertices.remaining() < stride * 4) {
                ByteBuffer larger = BufferUtils.createByteBuffer(vertices.capacity() * 2);
                vertices.flip();
                larger.put(vertices);
                vertices = larger;
            }
            rgb = color;
            if (withTexture) {
                u0 = icon.getMinU();
                u1 = icon.getMaxU();
                v0 = icon.getMinV();
                v1 = icon.getMaxV();
            }
        }

        void vertex(float x, float y, float z, int shade, boolean right, boolean bottom) {
            if (withTexture) {
                vertices.putFloat(right ? u1 : u0).putFloat(bottom ? v1 : v0);
            }
            vertices.put((byte) ((rgb >> 16 & 255) * shade >> 8));
            vertices.put((byte) ((rgb >> 8 & 255) * shade >> 8));
            vertices.put((byte) ((rgb & 255) * shade >> 8)).put((byte) 255);
            vertices.putFloat(x).putFloat(y).putFloat(z);
        }

        void finish() {
            vertices.flip();
        }

        void draw() {
            if (vertices.hasRemaining()) {
                GL11.glInterleavedArrays(withTexture ? GL11.GL_T2F_C4UB_V3F : GL11.GL_C4UB_V3F, 0, vertices);
                GL11.glDrawArrays(GL11.GL_QUADS, 0, vertices.remaining() / stride);
            }
        }
    }
}
