package WayFarMap.client.map.iso;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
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

    final BlockStore store;
    private final Map<Long, ChunkBlocks> chunks = new HashMap<>();
    private BiomeGenBase biome;
    private int lastX, lastZ;

    FreeAccess(BlockStore store) {
        this.store = store;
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

    ChunkBlocks chunk(int cx, int cz) {
        if (last != null && cx == lastCx && cz == lastCz) {
            return last == NONE ? null : last;
        }
        long key = key(cx, cz);
        ChunkBlocks blocks = chunks.get(key);
        if (blocks == null) {
            try {
                blocks = store.time(cx, cz) == 0 ? null : store.chunk(cx, cz);
            } catch (RuntimeException e) {
                blocks = null;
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

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minBlockLight) {
        int cell = cell(x, y, z);
        if (cell == BELOW) {
            return minBlockLight << 4;
        }
        return ChunkBlocks.skyLight(cell) << 20 | Math.max(ChunkBlocks.blockLight(cell), minBlockLight) << 4;
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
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
