package li.cil.oc.common.tileentity;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;

/** Test double. OpenComputers catches its own machine access failure and can return a partial description. */
public final class Case extends TileEntity {

    public int saves, descriptions;

    @Override
    public void writeToNBT(NBTTagCompound tag) {
        saves++;
    }

    @Override
    public Packet getDescriptionPacket() {
        descriptions++;
        NBTTagCompound partial = new NBTTagCompound();
        partial.setBoolean("isRunning", false);
        return new S35PacketUpdateTileEntity(0, 0, 0, -1, partial);
    }
}
