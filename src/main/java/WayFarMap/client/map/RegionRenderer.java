package WayFarMap.client.map;

import java.util.function.ToIntFunction;

import net.minecraft.client.renderer.Tessellator;

import org.lwjgl.opengl.GL11;

/** One view of the region grid. Reuses a clipped quad for the map, glow, shadow and derived layers. */
public final class RegionRenderer {

    @FunctionalInterface
    public interface Layer {

        void draw(int rx, int rz);
    }

    public final double left, top;
    private final double right, bottom, scale;
    private final int x, y, rx0, rz0, rx1, rz1;
    private boolean visible;
    private double u0, v0, u1, v1, sx0, sy0, sx1, sy1;
    private int waiting;

    public RegionRenderer(double centerX, double centerZ, double scale, int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.scale = scale;
        left = centerX - width / 2.0 / scale;
        top = centerZ - height / 2.0 / scale;
        right = left + width / scale;
        bottom = top + height / scale;
        rx0 = (int) Math.floor(left) >> MapRegion.SHIFT;
        rz0 = (int) Math.floor(top) >> MapRegion.SHIFT;
        // Half-open bounds: an adjacent row or column must not consume this frame's texture budget.
        rx1 = (int) Math.ceil(right / MapRegion.SIZE) - 1;
        rz1 = (int) Math.ceil(bottom / MapRegion.SIZE) - 1;
    }

    public int count() {
        return (rx1 - rx0 + 1) * (rz1 - rz0 + 1);
    }

    /** Only submit non-empty intersections to the layer, including its I/O and texture counters. */
    public void draw(Layer layer) {
        for (int rx = rx0; rx <= rx1; rx++) {
            for (int rz = rz0; rz <= rz1; rz++) {
                double regionX = (double) rx * MapRegion.SIZE;
                double regionZ = (double) rz * MapRegion.SIZE;
                double bx0 = Math.max(left, regionX);
                double bz0 = Math.max(top, regionZ);
                double bx1 = Math.min(right, regionX + MapRegion.SIZE);
                double bz1 = Math.min(bottom, regionZ + MapRegion.SIZE);
                visible = bx1 > bx0 && bz1 > bz0;
                if (visible) {
                    u0 = (bx0 - regionX) / MapRegion.SIZE;
                    v0 = (bz0 - regionZ) / MapRegion.SIZE;
                    u1 = (bx1 - regionX) / MapRegion.SIZE;
                    v1 = (bz1 - regionZ) / MapRegion.SIZE;
                    sx0 = x + (bx0 - left) * scale;
                    sy0 = y + (bz0 - top) * scale;
                    sx1 = x + (bx1 - left) * scale;
                    sy1 = y + (bz1 - top) * scale;
                    layer.draw(rx, rz);
                }
            }
        }
    }

    public boolean visible() {
        return visible;
    }

    /** Draws the currently bound texture using this region's screen and texture coordinates. */
    public void quad() {
        Tessellator tessellator = Tessellator.instance;
        tessellator.startDrawingQuads();
        tessellator.addVertexWithUV(sx0, sy1, 0, u0, v1);
        tessellator.addVertexWithUV(sx1, sy1, 0, u1, v1);
        tessellator.addVertexWithUV(sx1, sy0, 0, u1, v0);
        tessellator.addVertexWithUV(sx0, sy0, 0, u0, v0);
        tessellator.draw();
    }

    /** Overlays only touch regions already loaded by the map. A texture of -1 is still waiting. */
    int overlay(MapDimension map, boolean lod, ToIntFunction<PixelSource> texture) {
        waiting = 0;
        draw((rx, rz) -> {
            PixelSource region = lod ? map.requestLod(rx, rz) : map.getLoadedRegion(rx, rz);
            if (region == null || !visible) {
                return;
            }
            int id = texture.applyAsInt(region);
            if (id == -1) {
                waiting++;
                return;
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            quad();
        });
        return waiting;
    }
}
