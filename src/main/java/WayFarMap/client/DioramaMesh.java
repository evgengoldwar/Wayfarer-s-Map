package WayFarMap.client;

import java.nio.ByteBuffer;
import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import WayFarMap.Config;
import WayFarMap.client.map.DioramaTerrain;
import WayFarMap.client.map.DioramaTerrain.Layer;
import WayFarMap.client.map.DioramaTerrain.Plant;

/** Exposed faces of the loaded spans, in local block coordinates. Reused across frames and camera rotations. */
final class DioramaMesh {

    // Same 10% cutout threshold as the game, expressed in 8-bit atlas alpha.
    private static final int CUTOUT_ALPHA = 26;
    private static final String[] DOUBLE_PLANTS = { "sunflower", "syringa", "grass", "fern", "rose", "paeonia" };
    private final DioramaTerrain terrain = new DioramaTerrain();
    final DioramaBounds bounds = new DioramaBounds();
    private final Batch flat = new Batch(false), textured = new Batch(true);
    private final float[] levels = new float[257];
    private final int[] coverage = new int[257], groundCounts = new int[257];
    private int side, lighting, cut, peak;
    private boolean showPlants;
    private float[] tint;

    DioramaTerrain terrain() {
        return terrain;
    }

    boolean visible(int index, double feet, float height) {
        // Exclude mobs in caves under the displayed ground.
        Layer surface = terrain.column(index);
        return surface != null && feet + height >= surface.ground - 0.25 && terrain.visible(index, feet, height);
    }

    /** Trace toward the minimap camera through the cached spans, in the same projected heights as the mesh. */
    boolean occluded(double x, double y, double z, double dx, double dz, double rise) {
        int col = (int) x, row = (int) z;
        // Rise per column and height at the next boundary. A stationary axis has its boundary at infinity.
        double stepX = rise / Math.abs(dx), stepZ = rise / Math.abs(dz);
        double nextX = y + stepX * (dx >= 0 ? col + 1 - x : x - col);
        double nextZ = y + stepZ * (dz >= 0 ? row + 1 - z : z - row);
        while (y < relief() && col >= 0 && col < side && row >= 0 && row < side) {
            double end = Math.min(nextX, nextZ);
            for (Layer part = terrain.column(row * side + col); part != null && part.top > cut; part = part.below) {
                if (levels[part.top] <= y) {
                    break;
                }
                if (end > y && levels[Math.max(cut, part.bottom)] < end
                    && part.block != null
                    && part.block.isOpaqueCube()) {
                    return true;
                }
            }
            if (nextX == end) {
                col += dx > 0 ? 1 : -1;
                nextX += stepX;
            }
            if (nextZ == end) {
                row += dz > 0 ? 1 : -1;
                nextZ += stepZ;
            }
            y = end;
        }
        return false;
    }

    /** The block atlas may have been repacked. The next frame must look up the new UVs. */
    void invalidate() {
        side = 0;
    }

    float relief() {
        return levels[peak];
    }

    float height(double y) {
        if (y <= cut) {
            return (float) (y - cut);
        }
        if (y >= peak) {
            return (float) (relief() + y - peak);
        }
        int i = (int) y;
        return (float) (levels[i] + (levels[i + 1] - levels[i]) * (y - i));
    }

    /**
     * Preserve unit blocks across the surface. Compress deep outliers and large bands of empty sky separately
     * so a ravine or floating island cannot change the proportions of the trees. Independent of player altitude.
     */
    private void projectHeights() {
        int lowest = 256, columns = 0;
        peak = 0;
        Arrays.fill(coverage, 0);
        Arrays.fill(groundCounts, 0);
        for (int i = 0; i < side * side; i++) {
            Layer surface = terrain.column(i);
            if (surface != null && !surface.isCut()) {
                lowest = Math.min(lowest, surface.ground);
                groundCounts[surface.ground]++;
                columns++;
                peak = Math.max(peak, surface.top);
                for (Layer part = surface; part != null; part = part.below) {
                    coverage[part.bottom]++;
                    coverage[part.top]--;
                }
            }
        }
        // Count solid columns per height without walking every block down to bedrock again.
        for (int y = 1; y < peak; y++) {
            coverage[y] += coverage[y - 1];
        }
        // Leave two blocks under the low ground. Keep the deepest 10% of columns in the mesh, but
        // confine their extra depth to one block instead of extending the whole rim down a single hole.
        int ground = lowest, skip = columns / 10;
        while (ground < peak && skip >= groundCounts[ground]) {
            skip -= groundCounts[ground++];
        }
        cut = columns == 0 ? 0 : Math.max(0, lowest - 2);
        int base = columns == 0 ? 0 : Math.max(0, ground - 2);
        for (int y = cut; y <= base; y++) {
            levels[y] = (y - cut) / (float) Math.max(1, base - cut);
        }
        for (int y = base; y < peak;) {
            int end = y + 1;
            if (coverage[y] == 0) {
                while (end < peak && coverage[end] == 0) {
                    end++;
                }
            }
            float step = Math.min(1f, Math.max(4f, side * 0.18f) / (end - y));
            for (; y < end; y++) {
                levels[y + 1] = levels[y] + step;
            }
        }
        // For an exceptionally tall cliff shorten only the middle, keeping normal trees and the summit
        // at block scale. Scaling every height here would flatten a forest next to a single tower.
        float limit = Math.max(16f, side * 0.75f);
        if (relief() > limit) {
            float lower = levels[base] + Math.max(9f, side * 0.3f);
            float upper = relief() - 3;
            float excess = relief() - limit;
            for (int y = base; y <= peak; y++) {
                float fraction = (levels[y] - lower) / (upper - lower);
                levels[y] -= excess * Math.max(0f, Math.min(1f, fraction));
            }
        }
    }

    void update(boolean dirty, int width, float[] tint) {
        int light = Math.round(tint[0] * 32) << 12 | Math.round(tint[1] * 32) << 6 | Math.round(tint[2] * 32);
        boolean plants = !terrain.cave() && Config.showPlants(true);
        if (!dirty && side == width && lighting == light && showPlants == plants) {
            return;
        }
        side = width;
        lighting = light;
        showPlants = plants;
        this.tint = tint;
        projectHeights();
        bounds.clear(side);
        flat.clear();
        textured.clear();
        for (int i = 0; i < side * side; i++) {
            int x = i % side, z = i / side;
            Layer west = x > 0 ? terrain.column(i - 1) : null;
            Layer east = x + 1 < side ? terrain.column(i + 1) : null;
            Layer north = z > 0 ? terrain.column(i - side) : null;
            Layer south = z + 1 < side ? terrain.column(i + side) : null;
            Layer surface = terrain.column(i);
            if (surface == null) {
                continue;
            }
            if (surface.isCut()) {
                rock(surface, x, z);
                continue;
            }
            if (terrain.cave() && Config.caveSolid != Config.CAVE_SOLID_BLACK && surface.bottom > cut) {
                // Continue the dark backing below raised walkways so a step cannot expose the HUD behind it.
                rock(surface, x, z);
            }
            int last = -1;
            for (Layer part = surface; part != null && part.top > cut; part = part.below) {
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
        return icon(part.block, face, part.meta);
    }

    private static IIcon icon(Block block, int face, int meta) {
        if (block == null) {
            return null;
        }
        try {
            IIcon icon = block.getIcon(face, meta);
            return icon != null && !"missingno".equals(icon.getIconName()) ? icon : null;
        } catch (RuntimeException | LinkageError ignored) {
            // Some modded blocks only have an in-world renderer. Use their map color.
            return null;
        }
    }

    /** Crossed, two-sided cutouts share the block pass and its alpha test. Resolve UVs again on atlas reload. */
    private void vegetation(Layer part, int x, int z, int shade) {
        Plant plant = part.plant;
        float bottom = levels[part.top];
        int color = lit(plant.tint, part.light);
        if (plant.block == Blocks.double_plant) {
            if (plant.meta >= DOUBLE_PLANTS.length) {
                return;
            }
            // The inventory icon cannot distinguish both halves. Use the paired sprites in the block atlas.
            TextureMap atlas = Minecraft.getMinecraft()
                .getTextureMapBlocks();
            String name = "double_plant_" + DOUBLE_PLANTS[plant.meta];
            crossed(atlas.getAtlasSprite(name + "_bottom"), color, x, bottom, z, shade);
            crossed(atlas.getAtlasSprite(name + "_top"), color, x, bottom + 1, z, shade);
            if (plant.meta == 0) {
                // The sunflower's upper sprite is just the stalk. Its flower faces east and slightly up.
                IIcon head = atlas.getAtlasSprite("double_plant_sunflower_front");
                if (head != null && !"missingno".equals(head.getIconName())) {
                    textured.begin(head, color);
                    textured.vertex(x + 0.9f, bottom + 1, z, shade, false, true);
                    textured.vertex(x + 0.5f, bottom + 1.92f, z, shade, false, false);
                    textured.vertex(x + 0.5f, bottom + 1.92f, z + 1, shade, true, false);
                    textured.vertex(x + 0.9f, bottom + 1, z + 1, shade, true, true);
                }
            }
        } else {
            crossed(icon(plant.block, 1, plant.meta), color, x, bottom, z, shade);
        }
    }

    private void crossed(IIcon icon, int color, int x, float y, int z, int shade) {
        if (icon == null || "missingno".equals(icon.getIconName())) {
            return;
        }
        for (int i = 0; i < 2; i++) {
            float z0 = z + (i == 0 ? 0.05f : 0.95f), z1 = z + (i == 0 ? 0.95f : 0.05f);
            textured.begin(icon, color);
            textured.vertex(x + 0.05f, y, z0, shade, false, true);
            textured.vertex(x + 0.05f, y + 1, z0, shade, false, false);
            textured.vertex(x + 0.95f, y + 1, z1, shade, true, false);
            textured.vertex(x + 0.95f, y, z1, shade, true, true);
        }
    }

    private int lit(Layer part, IIcon icon, int face) {
        int color = icon == null ? part.color : face != 1 && part.block == Blocks.grass ? 0xFFFFFF : part.tint;
        return lit(color, part.light);
    }

    private int lit(int color, int light) {
        float lamp = light / 15f;
        if (terrain.cave()) {
            // Cool ambient light mixes with the warm falloff already computed by Minecraft for lamps and lava.
            int r = (int) ((color >> 16 & 255) * (tint[0] + lamp * (1f - tint[0])));
            int g = (int) ((color >> 8 & 255) * (tint[1] + lamp * (1f - tint[1]) * 0.82f));
            int b = (int) ((color & 255) * (tint[2] + lamp * (1f - tint[2]) * 0.48f));
            return r << 16 | g << 8 | b;
        }
        int r = (int) ((color >> 16 & 255) * Math.max(tint[0], lamp));
        int g = (int) ((color >> 8 & 255) * Math.max(tint[1], lamp * 0.88f));
        int b = (int) ((color & 255) * Math.max(tint[2], lamp * 0.62f));
        return r << 16 | g << 8 | b;
    }

    /** Solid columns are a subdued background below the passages, never towers above them. */
    private void rock(Layer part, int x, int z) {
        boolean gray = !part.isCut() || Config.caveSolid == Config.CAVE_SOLID_GRAY;
        IIcon icon = gray ? null : icon(part, 1);
        Batch batch = icon == null ? flat : textured;
        batch.begin(icon, gray ? 0x222730 : lit(part, icon, 1));
        int shade = gray ? 256 : 130;
        batch.vertex(x, 0, z, shade, false, false);
        batch.vertex(x, 0, z + 1, shade, false, true);
        batch.vertex(x + 1, 0, z + 1, shade, true, true);
        batch.vertex(x + 1, 0, z, shade, true, false);
    }

    /** A wall darkens adjacent corners more than a distant overhang does. */
    private int shade(Layer neighbor, int height) {
        if (terrain.cave() && (neighbor == null || neighbor.isCut())) {
            return 60;
        }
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
        if (showPlants && part.plant != null) {
            vegetation(part, x, z, light);
        }
    }

    /** Subtract the occupied intervals next door. Neither a missing neighbor nor the cut edge can add material. */
    private void wall(Layer part, Layer neighbor, int face, int x, int z, int x1, int z1) {
        if (neighbor != null && neighbor.isCut()) {
            neighbor = null;
        }
        if (terrain.cave() && neighbor == null
            && !(x == x1 && (x == 0 || x == side))
            && !(z == z1 && (z == 0 || z == side))) {
            // A short bevel catches the light where a passage meets rock. Leave the map's cut edges open.
            float h = levels[part.top];
            float dx = (z1 - z) * 0.24f, dz = (x - x1) * 0.24f;
            flat.begin(null, lit(0x989CA3, part.light));
            flat.vertex(x + dx, h + 0.01f, z + dz, 82, false, false);
            flat.vertex(x, h + 0.38f, z, 252, false, false);
            flat.vertex(x1, h + 0.38f, z1, 252, false, false);
            flat.vertex(x1 + dx, h + 0.01f, z1 + dz, 82, false, false);
        }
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
            // Taper the light continuously down to the underside of a tunnel.
            int upper = light, lower = light - 18;
            if (terrain.cave()) {
                int depth = part.top - part.bottom;
                upper = light - (part.top - high) * 112 / depth;
                lower = light - (part.top - end) * 112 / depth;
            }
            batch.begin(icon, color);
            batch.vertex(x, levels[end], z, lower, false, true);
            batch.vertex(x, levels[high], z, upper, false, false);
            batch.vertex(x1, levels[high], z1, upper, true, false);
            batch.vertex(x1, levels[end], z1, lower, true, true);
            high = end;
        }
    }

    void draw() {
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL11.glPushAttrib(GL11.GL_TEXTURE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LIGHTING_BIT);
        try {
            if (terrain.cave()) {
                GL11.glShadeModel(GL11.GL_SMOOTH);
            }
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            flat.draw();
            if (textured.vertices.hasRemaining()) {
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                // Alpha testing alone would copy fractional atlas alpha into the HUD framebuffer. Add a
                // bias to alpha only, so every accepted texel saturates to 1 and holes still fail the test.
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL13.GL_COMBINE);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_RGB, GL11.GL_MODULATE);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_ALPHA, GL11.GL_ADD);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE0_ALPHA, GL11.GL_TEXTURE);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE1_ALPHA, GL13.GL_PRIMARY_COLOR);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND0_ALPHA, GL11.GL_SRC_ALPHA);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND1_ALPHA, GL11.GL_SRC_ALPHA);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_ALPHA_SCALE, 1);
                GL11.glAlphaFunc(GL11.GL_GEQUAL, 1f);
                Minecraft.getMinecraft()
                    .getTextureManager()
                    .bindTexture(TextureMap.locationBlocksTexture);
                textured.draw();
            }
        } finally {
            GL11.glPopAttrib();
            GL11.glPopClientAttrib();
        }
    }

    /** Two draw calls regardless of how many block types share the atlas. */
    private final class Batch {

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
                vertices.putFloat(right ? u1 : u0)
                    .putFloat(bottom ? v1 : v0);
            }
            vertices.put((byte) ((rgb >> 16 & 255) * shade >> 8));
            vertices.put((byte) ((rgb >> 8 & 255) * shade >> 8));
            vertices.put((byte) ((rgb & 255) * shade >> 8))
                .put((byte) (withTexture ? 255 - CUTOUT_ALPHA : 255));
            bounds.vertex(x, y, z);
            vertices.putFloat(x)
                .putFloat(y)
                .putFloat(z);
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
