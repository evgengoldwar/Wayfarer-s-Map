package WayFarMap.client.map.iso;

import java.util.Arrays;
import java.util.Set;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.nbt.NBTTagShort;
import net.minecraft.nbt.NBTTagString;

import io.netty.buffer.ByteBuf;

/** Typed, ordered input to the in-memory model context. Compound insertion order is immaterial. */
final class ModelTagHash {

    private ModelTagHash() {}

    static long mix(long hash, long value) {
        return (hash ^ value) * 0x100000001B3L;
    }

    static long bytes(long hash, byte[] values) {
        hash = mix(hash, values.length);
        for (byte value : values) {
            hash = mix(hash, value & 255);
        }
        return hash;
    }

    static long payload(long hash, ByteBuf buffer) {
        hash = mix(hash, buffer.readableBytes());
        int end = buffer.writerIndex();
        for (int i = buffer.readerIndex(); i < end; i++) {
            hash = mix(hash, buffer.getUnsignedByte(i));
        }
        return hash;
    }

    static long text(long hash, String value) {
        hash = mix(hash, value.length());
        for (int i = 0; i < value.length(); i++) {
            hash = mix(hash, value.charAt(i));
        }
        return hash;
    }

    static long hash(NBTBase tag) {
        return visit(0xCBF29CE484222325L, tag);
    }

    /** Skip only this tile's position, without modifying or deep-copying the packet owned by the mod. */
    static long withoutCoordinates(NBTTagCompound tag) {
        return compound(mix(0xCBF29CE484222325L, tag.getId()), tag, true);
    }

    private static long compound(long h, NBTTagCompound tag, boolean skipCoordinates) {
        Set<?> entries = tag.func_150296_c();
        String[] keys = new String[entries.size()];
        int count = 0;
        for (Object entry : entries) {
            String key = (String) entry;
            if (skipCoordinates && ("x".equals(key) || "y".equals(key) || "z".equals(key))) {
                continue;
            }
            keys[count++] = key;
        }
        Arrays.sort(keys, 0, count);
        h = mix(h, count);
        for (int i = 0; i < count; i++) {
            h = visit(text(h, keys[i]), tag.getTag(keys[i]));
        }
        return h;
    }

    private static long visit(long h, NBTBase tag) {
        h = mix(h, tag.getId());
        switch (tag.getId()) {
            case 0:
                return h;
            case 1:
                return mix(h, ((NBTTagByte) tag).func_150291_c());
            case 2:
                return mix(h, ((NBTTagShort) tag).func_150291_c());
            case 3:
                return mix(h, ((NBTTagInt) tag).func_150291_c());
            case 4:
                return mix(h, ((NBTTagLong) tag).func_150291_c());
            case 5:
                return mix(h, Float.floatToRawIntBits(((NBTTagFloat) tag).func_150288_h()));
            case 6:
                return mix(h, Double.doubleToRawLongBits(((NBTTagDouble) tag).func_150286_g()));
            case 7:
                return bytes(h, ((NBTTagByteArray) tag).func_150292_c());
            case 8:
                return text(h, ((NBTTagString) tag).func_150285_a_());
            case 9:
                NBTTagList list = (NBTTagList) tag;
                int type = list.func_150303_d(), count = list.tagCount();
                h = mix(mix(h, type), count);
                // Lists of compounds have an indexed getter in 1.7.10. Preserve the original reverse order.
                if (type == 10) {
                    for (int i = count - 1; i >= 0; i--) {
                        h = visit(h, list.getCompoundTagAt(i));
                    }
                } else if (count != 0) {
                    // There is no generic getter. Pop a private copy, never the source list.
                    NBTTagList copy = (NBTTagList) list.copy();
                    for (int i = count - 1; i >= 0; i--) {
                        h = visit(h, copy.removeTag(i));
                    }
                }
                return h;
            case 10:
                return compound(h, (NBTTagCompound) tag, false);
            case 11:
                int[] values = ((NBTTagIntArray) tag).func_150302_c();
                h = mix(h, values.length);
                for (int value : values) {
                    h = mix(h, value);
                }
                return h;
            default:
                throw new IllegalArgumentException("Unknown tag " + tag.getId());
        }
    }
}
