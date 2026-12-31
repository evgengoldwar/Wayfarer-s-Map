package WayFarMap.share;

import java.util.UUID;

import net.minecraft.nbt.NBTTagCompound;

/** Bounded, per-installation cursors in players.dat. Peers without a map ID keep the original layout. */
final class MapSyncHistory {

    static final int CAPACITY = 8;

    private MapSyncHistory() {}

    static long lastSync(NBTTagCompound players, UUID player, UUID mapId, int dimension) {
        NBTTagCompound tag = players.getCompoundTag(player.toString());
        if (mapId != null) {
            tag = tag.getCompoundTag(slot(tag, mapId));
            if (!matches(tag, mapId)) return 0;
        }
        return tag.getLong("dim" + dimension);
    }

    static void record(NBTTagCompound players, UUID player, UUID mapId, int dimension, long time) {
        NBTTagCompound tag = players.getCompoundTag(player.toString());
        NBTTagCompound target = tag;
        if (mapId != null) {
            String key = slot(tag, mapId);
            target = tag.getCompoundTag(key);
            if (!matches(target, mapId)) {
                target = new NBTTagCompound();
                target.setLong("msb", mapId.getMostSignificantBits());
                target.setLong("lsb", mapId.getLeastSignificantBits());
            }
            target.setLong("used", Math.max(time, target.getLong("used")));
            tag.setTag(key, target);
        }
        target.setLong("dim" + dimension, time);
        players.setTag(player.toString(), tag);
    }

    private static String slot(NBTTagCompound player, UUID mapId) {
        long oldest = Long.MAX_VALUE;
        String victim = "map0";
        for (int i = 0; i < CAPACITY; ++i) {
            String key = "map" + i;
            NBTTagCompound map = player.getCompoundTag(key);
            if (matches(map, mapId)) return key;
            long time = map.getLong("used");
            if (time < oldest) {
                oldest = time;
                victim = key;
            }
        }
        return victim;
    }

    private static boolean matches(NBTTagCompound map, UUID id) {
        return map.getLong("used") > 0 && map.getLong("msb") == id.getMostSignificantBits()
            && map.getLong("lsb") == id.getLeastSignificantBits();
    }
}
