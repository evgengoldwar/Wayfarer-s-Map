package WayFarMap.client.map.iso;

import net.minecraft.block.Block;
import net.minecraft.block.BlockSlab;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * Vanilla asks the block at a neighbouring sample for its emitted light while rendering a lever. A Botania floating
 * special flower needs its live tile entity to answer, which a recorded chunk need not have. For that sample only,
 * use a non-emitting, non-opaque block and keep the original access's recorded sky and block light.
 */
final class LeverAccess implements IBlockAccess {

    private final IBlockAccess source;
    private final int x, y, z;
    private final String flowerClass;
    private final Block unlit;

    LeverAccess(IBlockAccess source, int x, int y, int z, String flowerClass, Block unlit) {
        this.source = source;
        this.x = x;
        this.y = y;
        this.z = z;
        this.flowerClass = flowerClass;
        this.unlit = unlit;
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        Block block = source.getBlock(x, y, z);
        if (block != null && flowerClass.equals(
            block.getClass()
                .getName())
            && lightSample(x, y, z)
            && source.getTileEntity(x, y, z) == null) {
            return unlit;
        }
        return block;
    }

    private boolean lightSample(int x, int y, int z) {
        if (y < 0 || y > 255 || Math.abs((long) x - this.x) > 1 || Math.abs((long) z - this.z) > 1) {
            return false;
        }
        int dy = y - this.y;
        if (dy == -2) {
            // Block.getMixedBrightnessForBlock takes one extra sample below an unlit slab.
            return source.getBlock(x, y + 1, z) instanceof BlockSlab
                && source.getLightBrightnessForSkyBlocks(x, y + 1, z, 0) == 0;
        }
        return dy >= -1 && dy <= 1 && (x != this.x || y != this.y || z != this.z);
    }

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return source.getTileEntity(x, y, z);
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minBlockLight) {
        return source.getLightBrightnessForSkyBlocks(x, y, z, minBlockLight);
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        return source.getBlockMetadata(x, y, z);
    }

    @Override
    public int isBlockProvidingPowerTo(int x, int y, int z, int direction) {
        return source.isBlockProvidingPowerTo(x, y, z, direction);
    }

    @Override
    public boolean isAirBlock(int x, int y, int z) {
        return source.isAirBlock(x, y, z);
    }

    @Override
    public BiomeGenBase getBiomeGenForCoords(int x, int z) {
        return source.getBiomeGenForCoords(x, z);
    }

    @Override
    public int getHeight() {
        return source.getHeight();
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return source.extendedLevelsInChunkCache();
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean otherwise) {
        return source.isSideSolid(x, y, z, side, otherwise);
    }
}
