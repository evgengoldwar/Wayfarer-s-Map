package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;

import net.minecraft.block.Block;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.material.Material;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;

import org.junit.jupiter.api.Test;

class LeverAccessTest {

    /** Same light contract as a floating special flower. No Botania or Forge registry at test startup. */
    private static final class Flower extends Block {

        Flower() {
            super(Material.plants);
        }

        @Override
        public int getLightValue(IBlockAccess access, int x, int y, int z) {
            if (access.getTileEntity(x, y, z) == null) throw new NullPointerException("missing flower tile");
            return 14;
        }
    }

    private final Block lever = new Block(Material.circuits) {};
    private final Block air = new Block(Material.air) {};
    private final Block flower = new Flower();
    private TileEntity tile;
    private Block neighbour = flower;
    private Block middle;
    private final FreeAccess recorded = new FreeAccess(null, null, false);
    private final IBlockAccess source = (IBlockAccess) Proxy
        .newProxyInstance(getClass().getClassLoader(), new Class<?>[] { IBlockAccess.class }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getBlock":
                    return middle != null && (int) args[1] == 63 ? middle : neighbour;
                case "getTileEntity":
                    return tile;
                case "getLightBrightnessForSkyBlocks":
                    return recorded
                        .getLightBrightnessForSkyBlocks((int) args[0], (int) args[1], (int) args[2], (int) args[3]);
                default:
                    throw new AssertionError(method);
            }
        });

    private IBlockAccess forLever() {
        return new LeverAccess(source, 8, 64, 8, Flower.class.getName(), air);
    }

    @Test
    void mixedBrightnessUsesRecordedLightWhenTheNeighbourHasNoTile() {
        ChunkBlocks blocks = new ChunkBlocks(64, 64, new int[256], null, null, null);
        blocks.cells[8 * 16 + 9] = 11 << 24 | 7 << 20;
        recorded.preset(0, 0, blocks);
        // Vanilla's mixed brightness queries the neighbour, even though it is drawing a lever.
        assertThrows(NullPointerException.class, () -> lever.getMixedBrightnessForBlock(source, 9, 64, 8));
        assertEquals(11 << 20 | 7 << 4, lever.getMixedBrightnessForBlock(forLever(), 9, 64, 8));
        assertSame(flower, source.getBlock(9, 64, 8));
        assertEquals(11 << 24 | 7 << 20, blocks.cells[8 * 16 + 9]);
    }

    @Test
    void keepsTheCentreDistantBlocksAndOtherNeighbours() {
        IBlockAccess access = forLever();
        assertSame(flower, access.getBlock(8, 64, 8));
        assertSame(flower, access.getBlock(10, 64, 8));
        assertSame(air, access.getBlock(7, 65, 9));
        neighbour = lever;
        assertSame(lever, access.getBlock(9, 64, 8));
        assertSame(source, FreeViewSpecials.accessFor(source, neighbour, 8, 64, 8));
    }

    @Test
    void darkSlabRetriesOneBlockLowerButDoesNotExtendOtherSamples() {
        ChunkBlocks blocks = new ChunkBlocks(62, 63, new int[512], null, null, null);
        int column = 8 * 16 + 9;
        blocks.cells[column] = 11 << 24 | 7 << 20;
        blocks.cells[256 + column] = 0;
        recorded.preset(0, 0, blocks);
        IBlockAccess access = forLever();
        assertSame(flower, access.getBlock(9, 62, 8));
        middle = new BlockSlab(false, Material.rock) {

            @Override
            public String func_150002_b(int meta) {
                return "slab";
            }
        };
        assertThrows(NullPointerException.class, () -> lever.getMixedBrightnessForBlock(source, 9, 63, 8));
        assertEquals(11 << 20 | 7 << 4, lever.getMixedBrightnessForBlock(access, 9, 63, 8));
        assertSame(flower, access.getBlock(9, 61, 8));
        assertSame(flower, access.getBlock(10, 62, 8));
        assertSame(flower, access.getBlock(9, 66, 8));
        blocks.cells[256 + column] = 3 << 20;
        assertSame(flower, access.getBlock(9, 62, 8));
        assertEquals(3 << 4, lever.getMixedBrightnessForBlock(access, 9, 63, 8));
    }

    @Test
    void leavesALiveFlowerAndItsEmittedLightIntact() {
        recorded.preset(0, 0, new ChunkBlocks(64, 64, new int[256], null, null, null));
        int sky = recorded.getLightBrightnessForSkyBlocks(9, 64, 8, 0) & 0xF00000;
        IBlockAccess access = forLever();
        tile = new TileEntity() {};
        assertSame(flower, access.getBlock(9, 64, 8));
        assertSame(tile, access.getTileEntity(9, 64, 8));
        assertEquals(sky | 14 << 4, lever.getMixedBrightnessForBlock(access, 9, 64, 8));
    }
}
