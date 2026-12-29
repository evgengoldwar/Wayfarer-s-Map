package WayFarMap.client.map;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.Config;

/**
 * Sliding window of the minimap's own columns. The surface map supplies an immediate, thin preview. Loaded
 * columns are then resolved into actual spans of blocks, keeping the air between a bridge or island and the
 * ground. The HUD and settings preview share one tick budget. No chunk loads, world-map recording or disk cache.
 */
public final class DioramaTerrain {

    private static final int COLUMNS_PER_TICK = 384;
    private static final long SCAN_NANOS = 1_000_000L;
    private static final int REFRESH_TICKS = 20;
    private static final int MAX_SURFACES = 3;

    /** A cutout on an exposed floor. It occupies no solid interval and never raises the ground. */
    public static final class Plant {

        public final Block block;
        public final int meta, tint;

        private Plant(Block block, int meta, int tint) {
            this.block = block;
            this.meta = meta;
            this.tint = tint;
        }
    }

    /** Occupied interval [bottom, top). Adjacent intervals may use different textures, e.g. grass over dirt. */
    public static class Layer {

        public final int bottom, top, color, light, meta, tint;
        /** The ground under outdoor overhangs, used to place the bottom of the cutout. */
        public final int ground;
        public final Block block;
        public final Plant plant;
        public final Layer below;

        private Layer(int bottom, int top, int color, int light, Block block, int meta, int tint, int ground,
            Plant plant, Layer below) {
            this.bottom = bottom;
            this.top = top;
            this.color = color;
            this.light = light;
            this.block = block;
            this.meta = meta;
            this.tint = tint;
            this.ground = ground;
            this.plant = plant;
            this.below = below;
        }

        public boolean isCut() {
            return false;
        }
    }

    /** Alternative passages in the same 16-block band. Only one floor per column reaches the mesh. */
    private static final class CaveFloor extends Layer {

        final int ceiling;
        final CaveFloor lower;

        CaveFloor(int bottom, int top, int color, int light, Block block, int meta, int tint, int ceiling,
            CaveFloor lower) {
            super(bottom, top, color, light, block, meta, tint, top, null, null);
            this.ceiling = ceiling;
            this.lower = lower;
        }

        @Override
        public boolean isCut() {
            return ceiling == 0;
        }

        int distance(int y) {
            return Math.max(0, Math.max(top - y, y - ceiling + 1));
        }
    }

    private WeakReference<MapDimension> source = new WeakReference<>(null);
    private int layer = -1, side, left, top, cursor, focus, solidMode;
    private long tick = Long.MIN_VALUE;
    private Layer[] columns = new Layer[0], scratch = new Layer[0];
    private long[] next = new long[0], scratchNext = new long[0];

    public boolean cave() {
        return layer >= 0;
    }

    public Layer column(int index) {
        return cave() ? nearest((CaveFloor) columns[index], focus) : columns[index];
    }

    private static CaveFloor nearest(CaveFloor floor, int y) {
        if (floor == null || floor.lower == null) {
            return floor;
        }
        CaveFloor best = floor;
        for (CaveFloor other = floor.lower; other != null; other = other.lower) {
            if (other.distance(y) <= best.distance(y)) {
                best = other;
            }
        }
        return best;
    }

    /** A model can stand under an overhang, but its head must not be buried inside a solid span. */
    public boolean visible(int index, double feet, float height) {
        double head = feet + height;
        Layer surface = column(index);
        if (cave()) {
            CaveFloor floor = (CaveFloor) surface;
            return floor != null && !floor.isCut()
                && feet >= layer * 16
                && feet < floor.ceiling
                && head >= floor.top - 0.25;
        }
        for (Layer current = surface; current != null; current = current.below) {
            if (head >= current.top - 0.25) {
                return true;
            }
            if (head > current.bottom) {
                return false;
            }
        }
        return false;
    }

    private void slide(int dx, int dz) {
        Arrays.fill(scratch, null);
        Arrays.fill(scratchNext, 0);
        if (Math.abs(dx) < side && Math.abs(dz) < side) {
            for (int z = Math.max(0, -dz); z < Math.min(side, side - dz); z++) {
                int from = (z + dz) * side + Math.max(0, dx), to = z * side + Math.max(0, -dx);
                int length = side - Math.abs(dx);
                System.arraycopy(columns, from, scratch, to, length);
                System.arraycopy(next, from, scratchNext, to, length);
            }
        }
        Layer[] old = columns;
        columns = scratch;
        scratch = old;
        long[] times = next;
        next = scratchNext;
        scratchNext = times;
    }

    /** True only when the mesh needs to be rebuilt. All coordinates here are block coordinates. */
    public boolean update(World world, MapDimension surface, int caveLayer, int x0, int z0, int width, int feetY) {
        // The server can set world time backwards repeatedly while catching up with a slow tick rate.
        // The map's counter advances once per client tick, shared by the HUD and its settings preview.
        long now = MapManager.INSTANCE.scanTick();
        boolean moved = left != x0 || top != z0;
        boolean reset = surface != source.get() || width != side
            || caveLayer != layer
            || caveLayer >= 0 && solidMode != Config.caveSolid;
        if (reset) {
            source = new WeakReference<>(surface);
            side = width;
            layer = caveLayer;
            solidMode = Config.caveSolid;
            if (columns.length < side * side) {
                columns = new Layer[side * side];
                scratch = new Layer[side * side];
                next = new long[side * side];
                scratchNext = new long[side * side];
            } else {
                Arrays.fill(columns, null);
                Arrays.fill(next, 0);
            }
            cursor = side * side / 2;
        } else if (moved) {
            slide(x0 - left, z0 - top);
        }
        left = x0;
        top = z0;
        boolean dirty = moved || reset;
        int count = side * side;
        if (cave()) {
            int target = Math.max(layer * 16, Math.min(layer * 16 + 15, feetY));
            if (!dirty && target != focus) {
                // A step between floors never needs a new world scan.
                for (int i = 0; i < count; i++) {
                    CaveFloor floor = (CaveFloor) columns[i];
                    if (nearest(floor, target) != nearest(floor, focus)) {
                        dirty = true;
                        break;
                    }
                }
            }
            focus = target;
        }
        if (dirty && layer < 0) {
            // Never stretch missing data down to the floor while waiting for the real column.
            for (int i = 0; i < count; i++) {
                if (next[i] == 0 && columns[i] == null) {
                    columns[i] = preview(surface, left + i % side, top + i / side, null);
                }
            }
        }
        if (now == tick) {
            return dirty;
        }
        tick = now;
        long deadline = System.nanoTime() + SCAN_NANOS;
        int remaining = COLUMNS_PER_TICK;
        // New strips have priority over refreshing old ones. Advance even in empty or unloaded chunks.
        for (int pass = 0; pass < 2; pass++) {
            int start = cursor;
            for (int n = 0; n < count; n++) {
                int i = (start + n) % count;
                if (next[i] > now || (pass == 0) != (next[i] == 0)) {
                    continue;
                }
                if (remaining == 0 || System.nanoTime() >= deadline) {
                    cursor = i;
                    return dirty;
                }
                remaining--;
                int x = left + i % side, z = top + i / side;
                Layer value;
                if (ChunkScanner.isChunkReady(world, x >> 4, z >> 4)) {
                    Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
                    if (cave()) {
                        value = passages(world, chunk, x, z, (CaveFloor) columns[i]);
                    } else {
                        int y = ChunkScanner.findTop(chunk, x & 15, z & 15, world.provider.hasNoSky, layer);
                        value = sample(world, chunk, x, y, z, MAX_SURFACES, columns[i]);
                    }
                    next[i] = now + REFRESH_TICKS;
                } else {
                    value = layer < 0 ? preview(surface, x, z, columns[i]) : null;
                    next[i] = now + 5;
                }
                if (value != columns[i]) {
                    columns[i] = value;
                    dirty = true;
                }
            }
        }
        return dirty;
    }

    /** Walk open intervals from the top of the selected band. Skip one-block cracks and keep liquids. */
    private CaveFloor passages(World world, Chunk chunk, int x, int z, CaveFloor old) {
        int lx = x & 15, lz = z & 15;
        int low = layer * 16, high = low + 15;
        int y = high;
        while (y >= low && ChunkScanner.isSolid(chunk.getBlock(lx, y, lz))) {
            y--;
        }
        if (y < low) {
            return solidMode == Config.CAVE_SOLID_BLACK ? null : floor(world, chunk, x, high, z, 0, old, null);
        }
        return opening(world, chunk, x, y, z, old);
    }

    private CaveFloor opening(World world, Chunk chunk, int x, int y, int z, CaveFloor old) {
        int lx = x & 15, lz = z & 15, low = layer * 16;
        int ceiling = y + 1;
        // A shaft may extend below the selected band. Stop at its actual floor or at the void.
        while (y >= 0 && !ChunkScanner.isVisible(chunk.getBlock(lx, y, lz))) {
            y--;
        }
        if (y < 0) {
            return null;
        }
        boolean usable = ceiling - y >= 3 || chunk.getBlock(lx, y, lz)
            .getMaterial()
            .isLiquid()
            || ceiling == low + 16 && ceiling < 256 && !ChunkScanner.isSolid(chunk.getBlock(lx, ceiling, lz));
        int next = y - 1;
        while (next >= low && ChunkScanner.isVisible(chunk.getBlock(lx, next, lz))) {
            next--;
        }
        CaveFloor lower = next < low ? null
            : opening(world, chunk, x, next, z, usable && old != null ? old.lower : old);
        return usable ? floor(world, chunk, x, y, z, ceiling, old, lower) : lower;
    }

    private static CaveFloor floor(World world, Chunk chunk, int x, int y, int z, int ceiling, CaveFloor old,
        CaveFloor lower) {
        int lx = x & 15, lz = z & 15;
        Block block = chunk.getBlock(lx, y, lz);
        int meta = chunk.getBlockMetadata(lx, y, lz);
        int tint = BlockColors.textureTint(world, block, meta, x, y, z);
        int light = ceiling == 0 ? 0 : ChunkScanner.blockLight(chunk, lx, y, lz);
        if (y + 2 < ceiling) {
            light = Math.max(light, chunk.getSavedLightValue(EnumSkyBlock.Block, lx, y + 2, lz));
        }
        // Each passage has its own shallow base. No hanging walls down to the deepest shaft in the tile.
        int bottom = y > 0 && ChunkScanner.isVisible(chunk.getBlock(lx, y - 1, lz)) ? y - 1 : y;
        if (old != null && old.bottom == bottom
            && old.top == y + 1
            && old.ceiling == ceiling
            && old.block == block
            && old.meta == meta
            && old.tint == tint
            && old.light == light
            && old.lower == lower) {
            return old;
        }
        int color = BlockColors.multiply(BlockColors.getMapColor(block, meta), tint);
        return new CaveFloor(bottom, y + 1, color, light, block, meta, tint, ceiling, lower);
    }

    private static Layer preview(MapDimension surface, int x, int z, Layer old) {
        MapRegion region = surface.getLoadedRegion(x >> MapRegion.SHIFT, z >> MapRegion.SHIFT);
        if (region == null) {
            return null;
        }
        int lx = x & (MapRegion.SIZE - 1), lz = z & (MapRegion.SIZE - 1);
        int height = region.getExtra(lx, lz), color = region.getPixel(lx, lz);
        if (height == 0 || color == 0) {
            return null;
        }
        int light = region.getLight(lx, lz) & 15;
        if (old != null && old.block == null && old.top == height && old.color == color && old.light == light) {
            return old;
        }
        return new Layer(height - 1, height, color, light, null, 0, 0, height, null, null);
    }

    private static Plant plant(World world, Chunk chunk, int x, int y, int z, Plant old) {
        if (y >= 256) {
            return null;
        }
        int lx = x & 15, lz = z & 15;
        Block block = chunk.getBlock(lx, y, lz);
        if (!ChunkScanner.isPlant(block.getMaterial())) {
            return null;
        }
        int meta = chunk.getBlockMetadata(lx, y, lz);
        if (block == Blocks.double_plant) {
            // Only the lower half carries the species. Skip incomplete plants during block updates.
            if ((meta & 8) != 0 || y == 255
                || chunk.getBlock(lx, y + 1, lz) != block
                || (chunk.getBlockMetadata(lx, y + 1, lz) & 8) == 0) {
                return null;
            }
        } else if (block.getRenderType() != 1) {
            return null;
        }
        int tint = BlockColors.textureTint(world, block, meta, x, y, z);
        if (old != null && old.block == block && old.meta == meta && old.tint == tint) {
            return old;
        }
        return new Plant(block, meta, tint);
    }

    private static Layer sample(World world, Chunk chunk, int x, int y, int z, int surfaces, Layer old) {
        if (y < 0) {
            return null;
        }
        int lx = x & 15, lz = z & 15;
        int top = y + 1;
        Block block = chunk.getBlock(lx, y, lz);
        int meta = chunk.getBlockMetadata(lx, y, lz);
        int light = ChunkScanner.blockLight(chunk, lx, y, lz);
        int tint = BlockColors.textureTint(world, block, meta, x, y, z);
        // Keep the first skin separate from the bulk underneath. Never join across air, even on tall cliffs.
        int split = -1;
        while (--y >= 0) {
            Block next = chunk.getBlock(lx, y, lz);
            if (!ChunkScanner.isVisible(next)) {
                break;
            }
            if (split < 0 && (block != next || meta != chunk.getBlockMetadata(lx, y, lz))) {
                split = y;
            }
        }
        int bottom = y + 1;
        Layer lower = old == null ? null : old.below;
        Layer below = null;
        int ground = top;
        if (y > 0 && surfaces > 1) {
            while (--y >= 0 && !ChunkScanner.isVisible(chunk.getBlock(lx, y, lz))) {
                // Skip the air gap without turning any of it into a wall.
            }
            below = sample(world, chunk, x, y, z, surfaces - 1, split >= 0 && lower != null ? lower.below : lower);
            // A canopy or island can cover the entire minimap. Keep its floor even then, without letting
            // a buried cave move the cut. A wide island may completely shadow the center of the gap.
            // The top may be leaves even when the trunk reaches solid ground above an underground cave.
            if (below != null && (chunk.getBlock(lx, bottom, lz)
                .getMaterial() == Material.leaves
                || (!world.provider.hasNoSky && chunk.getSavedLightValue(EnumSkyBlock.Sky, lx, bottom - 1, lz) > 0)
                || (top - bottom <= 8 && bottom - below.top >= 16))) {
                ground = below.ground;
            }
        }
        if (split >= 0) {
            Block fill = chunk.getBlock(lx, split, lz);
            int data = chunk.getBlockMetadata(lx, split, lz);
            int shade = BlockColors.textureTint(world, fill, data, x, split, z);
            below = span(lower, bottom, split + 1, fill, data, shade, light, ground, null, below);
            bottom = split + 1;
        }
        Plant plant = plant(world, chunk, x, top, z, old == null ? null : old.plant);
        return span(old, bottom, top, block, meta, tint, light, ground, plant, below);
    }

    private static Layer span(Layer old, int bottom, int top, Block block, int meta, int tint, int light, int ground,
        Plant plant, Layer below) {
        if (old != null && old.bottom == bottom
            && old.top == top
            && old.block == block
            && old.meta == meta
            && old.tint == tint
            && old.light == light
            && old.ground == ground
            && old.plant == plant
            && old.below == below) {
            return old;
        }
        int color = BlockColors.multiply(BlockColors.getMapColor(block, meta), tint);
        return new Layer(bottom, top, color, light, block, meta, tint, ground, plant, below);
    }
}
