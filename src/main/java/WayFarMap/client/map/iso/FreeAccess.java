package WayFarMap.client.map.iso;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * The recorded blocks of one dimension as a world the game's block code can read (icons, colors, which sides show).
 * One per thread: the free 3D view's builders each have their own, the render thread too. Chunks read are kept until
 * {@link #forget}: what is built from them stays consistent.
 */
final class FreeAccess implements IBlockAccess {

    /** Below the lowest height kept: solid ground. */
    static final int BELOW = -1;
    private static final ChunkBlocks NONE = new ChunkBlocks(0, -1, new int[0], null, null, null);

    /** Where the chunks come from. */
    interface Source {

        /** The chunk's blocks, null if it has none, {@link #NOT_LOADED} if they aren't in memory now. */
        ChunkBlocks chunk(int cx, int cz);

        /** When the chunk's blocks last changed, 0 if it has none, -1 if not known now. */
        long time(int cx, int cz);
    }

    /** What a source gives for a chunk whose blocks aren't in memory: not the same as a chunk without blocks. */
    static final ChunkBlocks NOT_LOADED = new ChunkBlocks(0, -1, new int[0], null, null, null);

    /** Thrown by a strict access reading a chunk that isn't in memory: the work is put off, not waited for. */
    static final class NotReady extends RuntimeException {

        final int cx, cz;

        NotReady(int cx, int cz) {
            super(null, null, false, false);
            this.cx = cx;
            this.cz = cz;
        }
    }

    /** Reads the store as it is, from disk if need be (for code not on the 3D map's own threads). */
    static Source of(BlockStore store) {
        return new Source() {

            @Override
            public ChunkBlocks chunk(int cx, int cz) {
                return store.time(cx, cz) == 0 ? null : store.chunk(cx, cz);
            }

            @Override
            public long time(int cx, int cz) {
                return store.time(cx, cz);
            }
        };
    }

    final BlockStore store;
    final Source source;
    /** Whether a chunk not in memory stops the work ({@link NotReady}) rather than reading as empty. */
    private final boolean strict;
    private final Map<Long, ChunkBlocks> chunks = new HashMap<>();
    private BiomeGenBase biome;
    private int lastX, lastZ;

    FreeAccess(BlockStore store) {
        this(store, of(store), false);
    }

    FreeAccess(BlockStore store, Source source, boolean strict) {
        this.store = store;
        this.source = source;
        this.strict = strict;
    }

    static long key(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    /** Chunks are read again from the store from now on (they may have changed). */
    void forget() {
        chunks.clear();
        last = null;
    }

    /** Keeps at most this many chunks read. */
    void limit(int most) {
        if (chunks.size() > most) {
            chunks.clear();
            last = null;
        }
    }

    /** Gives the chunk's blocks without asking the source (null: it has none). */
    void preset(int cx, int cz, ChunkBlocks blocks) {
        chunks.put(key(cx, cz), blocks == null ? NONE : blocks);
        last = null;
    }

    /** When the chunk's blocks last changed, as the source has it (-1 if not known: strict, {@link NotReady}). */
    long time(int cx, int cz) {
        long time = source.time(cx, cz);
        if (time < 0 && strict) {
            throw new NotReady(cx, cz);
        }
        return time;
    }

    ChunkBlocks chunk(int cx, int cz) {
        if (last != null && cx == lastCx && cz == lastCz) {
            return last == NONE ? null : last;
        }
        long key = key(cx, cz);
        ChunkBlocks blocks = chunks.get(key);
        if (blocks == null) {
            try {
                blocks = source.chunk(cx, cz);
            } catch (RuntimeException e) {
                blocks = null;
            }
            if (blocks == NOT_LOADED) {
                if (strict) {
                    throw new NotReady(cx, cz);
                }
                // Not in memory: shown as nothing for now, asked for again next time.
                return null;
            }
            if (blocks == null) {
                blocks = NONE;
            }
            chunks.put(key, blocks);
        }
        last = blocks;
        lastCx = cx;
        lastCz = cz;
        return blocks == NONE ? null : blocks;
    }

    /** The chunk read last: most reads are in the same chunk as the one before. */
    private ChunkBlocks last;
    private int lastCx, lastCz;

    /** Whether the chunk has recorded blocks. */
    boolean recordedChunk(int cx, int cz) {
        return chunk(cx, cz) != null;
    }

    /** The cell of a block as recorded ({@link ChunkBlocks}), open sky where nothing is known, BELOW under it. */
    int cell(int x, int y, int z) {
        if (y < 0) {
            return BELOW;
        }
        if (y > 255) {
            return ChunkBlocks.OPEN_SKY;
        }
        ChunkBlocks blocks = chunk(x >> 4, z >> 4);
        if (blocks == null || y > blocks.yMax) {
            return ChunkBlocks.OPEN_SKY;
        }
        if (y < blocks.yMin) {
            return BELOW;
        }
        return blocks.cell(x & 15, y, z & 15);
    }

    /** The block of the ground under the lowest height kept of a column (id | meta << 16): stone if not known. */
    static int filler(ChunkBlocks blocks, int x, int z) {
        int filler = blocks.filler[(z & 15) * 16 + (x & 15)] & 0xFFFFF;
        return filler == 0 ? Block.getIdFromBlock(Blocks.stone) : filler;
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        int cell = cell(x, y, z);
        if (cell == BELOW) {
            return Blocks.stone;
        }
        Block block = Block.getBlockById(ChunkBlocks.blockId(cell));
        return block == null ? Blocks.air : block;
    }

    /**
     * The game's world of the same dimension, set only where the game's renderers draw (render thread): their tile
     * entities are read from it. Without them some blocks complain on every drawing (IC2's crops log a warning each
     * time) or draw nothing.
     */
    World live;

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        World world = live;
        if (world == null || y < 0 || y > 255) {
            return null;
        }
        Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        if (chunk instanceof EmptyChunk || !chunk.isChunkLoaded) {
            return null;
        }
        // Only where the game has the block recorded: a tile entity of another block would mislead its renderer.
        if (chunk.getBlock(x & 15, y, z & 15) != getBlock(x, y, z)) {
            return null;
        }
        // Read from the chunk's own map: the world's lookup would make a missing tile entity, not on this path.
        Object tileEntity = chunk.chunkTileEntityMap.get(new ChunkPosition(x & 15, y, z & 15));
        return tileEntity instanceof TileEntity && !((TileEntity) tileEntity).isInvalid() ? (TileEntity) tileEntity
            : null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minBlockLight) {
        int light = light(x, y, z);
        if (light < 0) {
            return minBlockLight << 4;
        }
        return (light >> 4) << 20 | Math.max(light & 15, minBlockLight) << 4;
    }

    /** The places whose light a block that takes its neighbours' has: over it and the four beside it. */
    private static final int[][] LIGHT_FROM = { { 0, 1, 0 }, { 1, 0, 0 }, { -1, 0, 0 }, { 0, 0, 1 }, { 0, 0, -1 } };

    /**
     * The light at x y z as the game reads it, sky light << 4 | block light; -1 below the world. A block that takes
     * its neighbours' light (stairs, slabs, farmland: they keep none of their own, being solid to light) has the
     * brightest of the places over it and beside it, else the inner sides of stairs were drawn black.
     */
    int light(int x, int y, int z) {
        int cell = cell(x, y, z);
        if (cell == BELOW) {
            return -1;
        }
        Block block = Block.getBlockById(ChunkBlocks.blockId(cell));
        if (block == null || !neighbourLight(block)) {
            return ChunkBlocks.skyLight(cell) << 4 | ChunkBlocks.blockLight(cell);
        }
        int sky = 0, blockLight = 0;
        for (int[] d : LIGHT_FROM) {
            int next = cell(x + d[0], y + d[1], z + d[2]);
            if (next != BELOW) {
                sky = Math.max(sky, ChunkBlocks.skyLight(next));
                blockLight = Math.max(blockLight, ChunkBlocks.blockLight(next));
            }
        }
        return sky << 4 | blockLight;
    }

    /**
     * Whether a block has its neighbours' light. The game marks only its own stairs and slabs so (it marks the blocks
     * there are when it starts, not mods'): mods' stairs and slabs, solid to light but not whole blocks, have no light
     * of their own and were drawn black (Thaumic Tinkerer's, Thaumic Bases'). The game draws them lit, its smooth
     * lighting taking the light around them.
     */
    private static boolean neighbourLight(Block block) {
        if (block.getUseNeighborBrightness()) {
            return true;
        }
        try {
            return !block.isOpaqueCube() && block.getLightOpacity() >= 15;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        if (y >= 0 && y <= 255) {
            ChunkBlocks blocks = chunk(x >> 4, z >> 4);
            if (blocks != null && blocks.metas != null && y >= blocks.yMin && y <= blocks.yMax) {
                // Over 15 (EndlessIDs): kept whole apart from the cells.
                return blocks.wholeMeta(ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin));
            }
        }
        int cell = cell(x, y, z);
        return cell == BELOW ? 0 : ChunkBlocks.meta(cell);
    }

    @Override
    public int isBlockProvidingPowerTo(int x, int y, int z, int direction) {
        return 0;
    }

    @Override
    public boolean isAirBlock(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        try {
            return block.isAir(this, x, y, z);
        } catch (RuntimeException e) {
            return block == Blocks.air;
        }
    }

    @Override
    public BiomeGenBase getBiomeGenForCoords(int x, int z) {
        lastX = x;
        lastZ = z;
        if (biome == null) {
            try {
                biome = new ColumnBiome(this);
            } catch (Throwable t) {
                biome = BiomeGenBase.plains;
            }
        }
        return biome;
    }

    @Override
    public int getHeight() {
        return 256;
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean otherwise) {
        if (y < 0 || y > 255) {
            return otherwise;
        }
        try {
            return getBlock(x, y, z).isSideSolid(this, x, y, z, side);
        } catch (RuntimeException e) {
            return otherwise;
        }
    }

    /** A biome color of a column: 0 grass, 1 foliage, 2 water. */
    int color(int x, int z, int kind, int otherwise) {
        ChunkBlocks blocks = chunk(x >> 4, z >> 4);
        if (blocks == null) {
            return otherwise;
        }
        int[] colors = kind == 0 ? blocks.grass : kind == 1 ? blocks.foliage : blocks.water;
        return colors == null ? otherwise : colors[(z & 15) * 16 + (x & 15)];
    }

    /** One biome for the whole recorded world: its colors are those recorded for each column. */
    private static final class ColumnBiome extends BiomeGenBase {

        private final FreeAccess access;

        ColumnBiome(FreeAccess access) {
            super(0, false);
            this.access = access;
        }

        @Override
        public int getBiomeGrassColor(int x, int y, int z) {
            return access.color(x, z, 0, 0x7FB238);
        }

        @Override
        public int getBiomeFoliageColor(int x, int y, int z) {
            return access.color(x, z, 1, 0x48B518);
        }

        @Override
        public int getWaterColorMultiplier() {
            return access.color(access.lastX, access.lastZ, 2, 0xFFFFFF);
        }
    }
}
