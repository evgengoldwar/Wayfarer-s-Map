package WayFarMap.client;

import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import com.gtnewhorizon.structurelib.StructureLibAPI;
import com.gtnewhorizon.structurelib.alignment.IAlignment;
import com.gtnewhorizon.structurelib.alignment.constructable.IConstructable;
import com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider;
import com.gtnewhorizon.structurelib.alignment.constructable.IMultiblockInfoContainer;
import com.gtnewhorizon.structurelib.alignment.enumerable.ExtendedFacing;

import cpw.mods.fml.common.Loader;

/**
 * The 3D map test's way into StructureLib: whether a tile entity is the controller of a multiblock (GregTech's
 * machines, and the other mods' that StructureLib knows of), and building that multiblock whole, as StructureLib's
 * hologram projector does for a creative player (sneak and use). Every StructureLib class is touched only here, and
 * only once {@link #AVAILABLE} says it is there.
 */
final class Multiblocks {

    static final boolean AVAILABLE = Loader.isModLoaded("structurelib");

    private Multiblocks() {}

    /**
     * What builds the multiblock the tile entity controls, found as the projector finds it; null if it controls none.
     */
    static Object constructable(TileEntity te) {
        if (!AVAILABLE || te == null) {
            return null;
        }
        return Bridge.constructable(te);
    }

    /** Builds the multiblock in the world, every block placed (nothing asked of a player). */
    static void build(Object constructable) {
        Bridge.build(constructable);
    }

    /** Kept apart so that no StructureLib class is loaded unless it is there. */
    private static final class Bridge {

        static Object constructable(TileEntity te) {
            if (te instanceof IConstructableProvider) {
                return ((IConstructableProvider) te).getConstructable();
            }
            if (te instanceof IConstructable) {
                return te;
            }
            if (IMultiblockInfoContainer.contains(te.getClass())) {
                ExtendedFacing facing = te instanceof IAlignment ? ((IAlignment) te).getExtendedFacing()
                    : ExtendedFacing.of(ForgeDirection.NORTH);
                return IMultiblockInfoContainer.<TileEntity>get(te.getClass())
                    .toConstructable(te, facing);
            }
            return null;
        }

        static void build(Object constructable) {
            // The projector's stack: one of it, the smallest of the multiblocks that have sizes.
            ((IConstructable) constructable)
                .construct(new ItemStack(StructureLibAPI.getDefaultHologramItem(), 1), false);
        }
    }
}
