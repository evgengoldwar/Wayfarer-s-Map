package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.lang.reflect.Method;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;

import org.junit.jupiter.api.Test;

class ClientDescriptionTest {

    private static long hash(TileEntity tile) throws Exception {
        Method method = ModelCache.class.getDeclaredMethod("dataHash", TileEntity.class);
        method.setAccessible(true);
        return (Long) method.invoke(new ModelCache(), tile);
    }

    @Test
    void openComputersCaseDoesNotSerializeServerStateOrOfferAPartialHash() throws Exception {
        li.cil.oc.common.tileentity.Case tile = new li.cil.oc.common.tileentity.Case();
        long result = hash(tile);
        assertEquals(0, tile.descriptions);
        assertEquals(0, tile.saves);
        assertEquals(0L, result);
    }

    @Test
    void unrelatedCaseKeepsBothHashesAndIgnoresCoordinates() throws Exception {
        Case tile = new Case();
        long original = hash(tile);
        assertNotEquals(0L, original);
        tile.xCoord++;
        assertEquals(original, hash(tile));
        tile.saved++;
        assertNotEquals(original, hash(tile));
        tile.saved--;
        tile.visible++;
        assertNotEquals(original, hash(tile));
        assertEquals(4, tile.descriptions);
    }

    private static final class Case extends TileEntity {

        int saved, visible, descriptions;

        @Override
        public void writeToNBT(NBTTagCompound tag) {
            tag.setInteger("x", xCoord);
            tag.setInteger("saved", saved);
        }

        @Override
        public Packet getDescriptionPacket() {
            descriptions++;
            NBTTagCompound tag = new NBTTagCompound();
            tag.setInteger("x", xCoord);
            tag.setInteger("visible", visible);
            return new S35PacketUpdateTileEntity(xCoord, 0, 0, 1, tag);
        }
    }
}
