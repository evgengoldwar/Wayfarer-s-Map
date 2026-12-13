package WayFarMap.client.map;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * Sliding window of the minimap's own columns. The normal surface map already has height, color and light in
 * memory. Cave maps don't store heights. For those and cold starts only, sample individual columns of loaded
 * chunks, sharing one budget between the HUD and its settings preview. No region loads, recording or disk cache.
 */
public final class DioramaTerrain {

    private static final int COLUMNS_PER_TICK = 384;
    private static final long SCAN_NANOS = 1_000_000L;

    private WeakReference<MapDimension> source = new WeakReference<>(null);
    private int layer, side, left, top, cursor;
    private long tick = Long.MIN_VALUE, refresh;
    private long[] columns = new long[0], scratch = new long[0];

    /** A zero height marks an empty column. Height can be 256 at the build limit. */
    private static long pack(int height, int color, int light) {
        return (long) (light & 15) << 33 | (long) height << 24 | color & 0xFFFFFFL;
    }

    public int height(int index) {
        return (int) (columns[index] >>> 24) & 511;
    }

    public int color(int index) {
        return (int) columns[index] & 0xFFFFFF;
    }

    public int light(int index) {
        return (int) (columns[index] >>> 33);
    }

    /** Returns true only when the mesh needs to be rebuilt. All coordinates here are block coordinates. */
    public boolean update(World world, MapDimension surface, int caveLayer, int x0, int z0, int width) {
        long now = world.getTotalWorldTime();
        boolean moved = left != x0 || top != z0;
        boolean reset = surface != source.get() || width != side || caveLayer != layer;
        if (reset) {
            source = new WeakReference<>(surface);
            side = width;
            layer = caveLayer;
            if (columns.length < side * side) {
                columns = new long[side * side];
                scratch = new long[side * side];
            } else {
                Arrays.fill(columns, 0);
            }
            cursor = side * side / 2;
            tick = Long.MIN_VALUE;
        } else if (moved) {
            // Keep the overlap. In particular a step must not start a whole new cave scan.
            Arrays.fill(scratch, 0);
            int dx = x0 - left, dz = z0 - top;
            if (Math.abs(dx) < side && Math.abs(dz) < side) {
                for (int z = Math.max(0, -dz); z < Math.min(side, side - dz); z++) {
                    System.arraycopy(
                        columns,
                        (z + dz) * side + Math.max(0, dx),
                        scratch,
                        z * side + Math.max(0, -dx),
                        side - Math.abs(dx));
                }
            }
            long[] old = columns;
            columns = scratch;
            scratch = old;
        }
        left = x0;
        top = z0;
        boolean dirty = moved || reset;
        // Interpolation can cross a block boundary between two frames of the same game tick. Populate the
        // new strip from memory immediately, without giving the fallback scanner another tick's budget.
        boolean sameTick = now == tick;
        if (sameTick && (!dirty || layer >= 0)) {
            return dirty;
        }
        tick = now;
        if (layer < 0 && !dirty && now >= refresh && now - refresh < 4) {
            return false;
        }
        refresh = now;
        int remaining = sameTick ? 0 : COLUMNS_PER_TICK;
        long deadline = System.nanoTime() + SCAN_NANOS;
        int count = side * side;
        // Walk from the previous stopping point so dense terrain can't starve the rest of the window.
        int start = cursor;
        MapRegion region = null;
        int rx = Integer.MIN_VALUE, rz = Integer.MIN_VALUE;
        for (int n = 0; n < count; n++) {
            int i = (start + n) % count;
            int x = left + i % side, z = top + i / side;
            long value = 0;
            if (layer < 0) {
                if ((x >> MapRegion.SHIFT) != rx || (z >> MapRegion.SHIFT) != rz) {
                    rx = x >> MapRegion.SHIFT;
                    rz = z >> MapRegion.SHIFT;
                    region = surface.getLoadedRegion(rx, rz);
                }
                if (region != null) {
                    int lx = x & (MapRegion.SIZE - 1), lz = z & (MapRegion.SIZE - 1);
                    int height = region.getExtra(lx, lz), color = region.getPixel(lx, lz);
                    if (height != 0 && color != 0) {
                        value = pack(height, color, region.getLight(lx, lz));
                    }
                }
            }
            if (value == 0) {
                if (remaining <= 0 || System.nanoTime() >= deadline) {
                    if (remaining > 0) {
                        cursor = i;
                        remaining = 0;
                    }
                    if (layer >= 0) {
                        break;
                    }
                    continue;
                }
                remaining--;
                cursor = (i + 1) % count;
                if (ChunkScanner.isChunkReady(world, x >> 4, z >> 4)) {
                    Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
                    int lx = x & 15, lz = z & 15;
                    int y = ChunkScanner.findTop(chunk, lx, lz, world.provider.hasNoSky, layer);
                    if (y >= 0) {
                        value = pack(
                            y + 1,
                            ChunkScanner.columnColor(world, chunk, lx, y, lz),
                            ChunkScanner.blockLight(chunk, lx, y, lz));
                    }
                }
            }
            if (value != columns[i]) {
                columns[i] = value;
                dirty = true;
            }
        }
        return dirty;
    }
}
