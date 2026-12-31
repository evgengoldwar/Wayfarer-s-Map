package WayFarMap.client.map.iso;

import static WayFarMap.client.map.iso.ModelTagHash.mix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;

import org.junit.jupiter.api.Test;

class ModelTagHashTest {

    private static final long INITIAL = 0xCBF29CE484222325L;

    @Test
    void packetHashSkipsOnlyRootCoordinatesAndPreservesPacketAndListOrder() {
        NBTTagCompound tag = position(5);
        tag.setString("id", "machine");
        NBTTagList parts = new NBTTagList();
        parts.appendTag(position(1));
        parts.appendTag(position(2));
        tag.setTag("parts", parts);
        NBTTagCompound before = (NBTTagCompound) tag.copy();
        NBTTagCompound stripped = (NBTTagCompound) tag.copy();
        stripped.removeTag("x");
        stripped.removeTag("y");
        stripped.removeTag("z");
        S35PacketUpdateTileEntity packet = new S35PacketUpdateTileEntity(5, 6, 7, 1, tag);
        long value = ModelCache.descriptionHash(packet);
        assertEquals(ModelTagHash.hash(stripped), value);
        assertEquals(before, tag);
        tag.setInteger("x", -300);
        assertEquals(value, ModelCache.descriptionHash(packet));
        for (String key : new String[] { "x", "y", "z" }) {
            NBTTagCompound nested = parts.getCompoundTagAt(0);
            int old = nested.getInteger(key);
            nested.setInteger(key, old + 1);
            assertNotEquals(value, ModelCache.descriptionHash(packet));
            nested.setInteger(key, old);
        }
        parts.appendTag(parts.removeTag(0));
        assertNotEquals(value, ModelCache.descriptionHash(packet));
    }

    @Test
    void indexedCompoundsAndCopiedPrimitiveListsBothKeepTheOriginalReverseOrder() {
        NBTTagList compounds = new NBTTagList(), numbers = new NBTTagList();
        for (int i = 0; i < 4; i++) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setInteger("v", i);
            compounds.appendTag(tag);
            numbers.appendTag(new NBTTagInt(i));
        }
        long a = mix(mix(mix(INITIAL, 9), 10), 4);
        long b = mix(mix(mix(INITIAL, 9), 3), 4);
        for (int i = 3; i >= 0; i--) {
            a = mix(mix(ModelTagHash.text(mix(mix(a, 10), 1), "v"), 3), i);
            b = mix(mix(b, 3), i);
        }
        assertEquals(a, ModelTagHash.hash(compounds));
        assertEquals(b, ModelTagHash.hash(numbers));
        assertEquals(4, compounds.tagCount());
        assertEquals(4, numbers.tagCount());
    }

    private static NBTTagCompound position(int x) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("z", x + 2);
        tag.setInteger("x", x);
        tag.setInteger("y", x + 1);
        return tag;
    }
}
