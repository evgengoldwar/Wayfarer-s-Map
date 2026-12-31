package WayFarMap.client.map.iso;

import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.material.Material;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/** Copies the blocks of a loaded chunk that the 3D map can see (render thread; the rest is done in the background). */
final class BlockCapture {

    /** How much deeper than its own floor a chunk is stored for a neighbour's lower ground. */
    private static final int MAX_EXTRA_DEPTH = 32;
    /**
     * Blocks under a roof or an overhang looked through for the floor under it (rooms, caves under the surface).
     * Open space going on past it is under something hanging in the air: its ground is found however far down.
     */
    private static final int OVERHANG_DEPTH = 16;

    private BlockCapture() {}

    /** Lowest floor of the columns next to the chunk in the loaded neighbour chunks; 256 if none. */
    private static int neighbourFloor(World world, Chunk chunk, boolean noSky) {
        int lowest = 256;
        int[][] sides = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
        for (int[] side : sides) {
            int cx = chunk.xPosition + side[0], cz = chunk.zPosition + side[1];
            if (!world.getChunkProvider()
                .chunkExists(cx, cz)) {
                continue;
            }
            Chunk other = world.getChunkFromChunkCoords(cx, cz);
            if (other == null || other.isEmpty()) {
                continue;
            }
            int top = other.getTopFilledSegment() + 15;
            for (int i = 0; i < 16; i++) {
                // The row of the neighbour that touches this chunk.
                int x = side[0] == 0 ? i : side[0] < 0 ? 15 : 0;
                int z = side[1] == 0 ? i : side[1] < 0 ? 15 : 0;
                lowest = Math.min(lowest, floor(other, x, z, top, noSky));
            }
        }
        return lowest;
    }

    /** A block nothing below can be seen through: solid cubes, and lava. */
    private static boolean hidesBelow(Block block) {
        return block.isOpaqueCube() || block.getMaterial() == Material.lava;
    }

    /** First block from the top (under the ceiling without sky) that hides what is below it; 256 if none. */
    private static int floor(Chunk chunk, int x, int z, int top, boolean noSky) {
        int y = top;
        if (noSky) {
            y = Math.min(top, 127);
            while (y > 0 && chunk.getBlock(x, y, z)
                .getMaterial() != Material.air) {
                y--;
            }
        }
        for (; y >= 0; y--) {
            if (hidesBelow(chunk.getBlock(x, y, z))) {
                return underOverhang(chunk, x, z, y);
            }
        }
        return 256;
    }

    /**
     * The floor of a column whose first block from the top that hides what is below is at {@code y}: under a roof
     * (with open space below it) the floor under that space, down to {@link #OVERHANG_DEPTH} blocks, several
     * storeys if there are; {@code y} itself for solid ground. Seen from the side under an overhang, the space would
     * otherwise be drawn as solid ground. Open space going on past that depth is under something hanging in the air:
     * then the floor is the ground under it, however far down. So is open space lit by the sky under a solid part of
     * any thickness (a floating island).
     */
    private static int underOverhang(Chunk chunk, int x, int z, int y) {
        int floor = y;
        // A few times at most: islands or platforms over one another.
        for (int level = 0; level < 8; level++) {
            floor = roomFloor(chunk, x, z, floor);
            // Under the solid part, the first open cell. Lit by the sky, it is open space seen from outside: the solid
            // part hangs over it (a floating island, a thick platform), and the ground is further down. A cave in the
            // ground gets no sky light.
            int yy = floor - 1;
            while (yy >= 0 && hidesBelow(chunk.getBlock(x, yy, z))) {
                yy--;
            }
            if (yy < 0 || chunk.getSavedLightValue(EnumSkyBlock.Sky, x, yy, z) == 0) {
                return floor;
            }
            while (yy >= 0 && !hidesBelow(chunk.getBlock(x, yy, z))) {
                yy--;
            }
            if (yy < 0) {
                return 0;
            }
            floor = yy;
        }
        return floor;
    }

    /**
     * The floor under a roof at {@code y}: under open space within {@link #OVERHANG_DEPTH} blocks, the floor of it;
     * open space going on past that, the ground under it however far down; else {@code y} itself.
     */
    private static int roomFloor(Chunk chunk, int x, int z, int y) {
        int floor = y;
        boolean open = false;
        int depth = OVERHANG_DEPTH;
        int yy = y - 1;
        for (; yy >= 0 && yy >= y - depth; yy--) {
            if (!hidesBelow(chunk.getBlock(x, yy, z))) {
                open = true;
            } else if (open) {
                floor = yy;
                open = false;
            }
        }
        if (open) {
            // Still in open space at the limit: not a cave under the ground but something hanging over empty space
            // (a platform or a building high in the air). The ground is under that space, however far down: kept
            // down to it, or the space under it would be drawn as solid stone from the side.
            for (; yy >= 0; yy--) {
                if (hidesBelow(chunk.getBlock(x, yy, z))) {
                    return yy;
                }
            }
            return 0;
        }
        return floor;
    }

    /**
     * @param whole       down to the bottom of the world (a chunk left at the edge of the map, whose side shows)
     * @param modelsUntil {@link System#nanoTime()} after which no more models are made (some always are)
     * @return the chunk's blocks, or null if it has nothing to show
     */
    static ChunkBlocks capture(World world, Chunk chunk, boolean whole, long modelsUntil) {
        boolean noSky = world.provider.hasNoSky;
        int top = chunk.getTopFilledSegment() + 15;
        if (top < 0) {
            return null;
        }
        // Per column: the first open space from the top (under the ceiling where there is no sky), the highest block
        // below it and the floor: the first block that hides what is under it.
        int[] start = new int[256];
        int yMax = -1, yMin = whole ? 0 : 256;
        ExtendedBlockStorage[] storages = chunk.getBlockStorageArray();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = top;
                if (noSky) {
                    y = Math.min(top, 127);
                    while (y > 0 && chunk.getBlock(x, y, z)
                        .getMaterial() != Material.air) {
                        y--;
                    }
                }
                start[z * 16 + x] = y;
                // With the floor already at zero, only a new highest non-air cell can affect the range.
                for (int yy = y; yy >= 0 && (yMin > 0 || yy > yMax); yy--) {
                    if (storages[yy >> 4] == null) {
                        yy &= ~15;
                        continue;
                    }
                    Block block = chunk.getBlock(x, yy, z);
                    if (block.getMaterial() == Material.air) {
                        continue;
                    }
                    yMax = Math.max(yMax, yy);
                    if (yMin == 0) {
                        break;
                    }
                    // A nonempty column with no opaque floor hangs over the void.
                    if (hidesBelow(block)) {
                        yMin = Math.min(yMin, underOverhang(chunk, x, z, yy));
                        break;
                    }
                    if (yy == 0) {
                        yMin = 0;
                    }
                }
            }
        }
        if (yMax < 0) {
            return null;
        }
        // A void world or a floating platform has no ground below it. A whole copy already includes it.
        for (int z = 0; z < 16 && yMin > 0; z++) {
            for (int x = 0; x < 16; x++) {
                if (chunk.getBlock(x, 0, z)
                    .getMaterial() == Material.air) {
                    yMin = 0;
                    break;
                }
            }
        }
        // Cliffs at the chunk's edge are seen from lower ground next door.
        if (yMin > 0) {
            int neighbourFloor = neighbourFloor(world, chunk, noSky);
            if (neighbourFloor < yMin) {
                yMin = Math.max(neighbourFloor, yMin - MAX_EXTRA_DEPTH);
            }
        }
        int[] cells = new int[(yMax - yMin + 1) << 8];
        // Metadata over 15 (EndlessIDs), whole: made at the first such block.
        short[] metas = null;
        int[] heights = null;
        int i = 0;
        for (int y = yMin; y <= yMax; y++) {
            // Read from the chunk's sections directly: a copy reads tens of thousands of blocks.
            ExtendedBlockStorage storage = storages[y >> 4];
            if (storage == null) {
                // A missing section contains only air. An allocated but empty one can still carry block light.
                if (!noSky && heights == null) {
                    heights = new int[256];
                    for (int k = 0; k < heights.length; k++) {
                        heights[k] = chunk.getHeightValue(k & 15, k >> 4);
                    }
                }
                int end = Math.min(yMax, y | 15);
                fillAir(cells, i, y, end, heights);
                i += (end - y + 1) << 8;
                y = end;
                continue;
            }
            int ly = y & 15;
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++, i++) {
                    if (y > start[z * 16 + x]) {
                        // The ceiling of a dimension without sky is left out, so the map looks in from above.
                        cells[i] = ChunkBlocks.OPEN_SKY;
                        continue;
                    }
                    Block block = storage.getBlockByExtId(x, ly, z);
                    int id = Block.getIdFromBlock(block);
                    int sky = noSky ? 15 : storage.getExtSkylightValue(x, ly, z);
                    int light = storage.getExtBlocklightValue(x, ly, z);
                    int meta = id == 0 ? 0 : storage.getExtBlockMetadata(x, ly, z);
                    if ((meta & 8) != 0 && block instanceof BlockDoublePlant
                        && y > 0
                        && chunk.getBlock(x, y - 1, z) == block) {
                        // The top half of a double plant: which plant it is, is kept by the bottom half.
                        meta = 8 | chunk.getBlockMetadata(x, y - 1, z) & 7;
                    }
                    cells[i] = (id & 0xFFFF) | (meta & 15) << 16 | (light & 15) << 20 | (sky & 15) << 24;
                    if (meta > 15 || metas != null) {
                        if (metas == null) {
                            metas = new short[cells.length];
                            for (int k = 0; k < i; k++) {
                                metas[k] = (short) ChunkBlocks.meta(cells[k]);
                            }
                        }
                        metas[i] = (short) meta;
                    }
                }
            }
        }
        int[] grass = new int[256], foliage = new int[256], water = new int[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int column = z * 16 + x;
                BiomeGenBase biome = chunk.getBiomeGenForWorldCoords(x, z, world.getWorldChunkManager());
                int wx = chunk.xPosition * 16 + x, wz = chunk.zPosition * 16 + z;
                int y = Math.max(0, Math.min(255, start[column]));
                grass[column] = color(() -> biome.getBiomeGrassColor(wx, y, wz), 0x7FB238);
                foliage[column] = color(() -> biome.getBiomeFoliageColor(wx, y, wz), 0x48B518);
                water[column] = biome == null ? 0xFFFFFF : biome.waterColorMultiplier & 0xFFFFFF;
            }
        }
        ChunkBlocks blocks = new ChunkBlocks(yMin, yMax, cells, grass, foliage, water);
        blocks.metas = metas;
        // The blocks drawn from their tile entities, as the game draws them: the map can't once the chunk is gone.
        BlockModels.capture(world, chunk, blocks, modelsUntil);
        return blocks;
    }

    /** Missing sections use the height map for daylight. Without sky the stored light is always 15. */
    static void fillAir(int[] cells, int offset, int firstY, int lastY, int[] heights) {
        int end = offset + ((lastY - firstY + 1) << 8);
        if (heights == null) {
            Arrays.fill(cells, offset, end, ChunkBlocks.OPEN_SKY);
            return;
        }
        for (int y = firstY; y <= lastY; y++) {
            for (int column = 0; column < 256; column++) {
                cells[offset++] = y >= heights[column] ? ChunkBlocks.OPEN_SKY : 0;
            }
        }
    }

    private interface ColorSource {

        int get();
    }

    /** Biome colors can come from mods' events; one that fails gets the default. */
    private static int color(ColorSource source, int fallback) {
        try {
            return source.get() & 0xFFFFFF;
        } catch (Throwable t) {
            return fallback;
        }
    }
}
