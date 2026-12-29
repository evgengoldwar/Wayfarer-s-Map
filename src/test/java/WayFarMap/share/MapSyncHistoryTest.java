package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import net.minecraft.nbt.NBTTagCompound;

import org.junit.jupiter.api.Test;

class MapSyncHistoryTest {

    @Test
    void installationsAreIndependentAndOnlyTheOldestIsEvicted() {
        NBTTagCompound players = new NBTTagCompound();
        UUID player = UUID.randomUUID();
        UUID first = new UUID(0, 0);
        MapSyncHistory.record(players, player, null, 0, 200);
        assertEquals(0, MapSyncHistory.lastSync(players, player, first, 0));
        for (int i = 0; i < MapSyncHistory.CAPACITY; ++i) {
            MapSyncHistory.record(players, player, new UUID(0, i), 0, 1 + i);
        }
        MapSyncHistory.record(players, player, first, -1, 50);
        UUID last = new UUID(7, 0);
        MapSyncHistory.record(players, player, last, -1, 60);
        assertEquals(1, MapSyncHistory.lastSync(players, player, first, 0));
        assertEquals(50, MapSyncHistory.lastSync(players, player, first, -1));
        assertEquals(0, MapSyncHistory.lastSync(players, player, new UUID(0, 1), 0));
        assertEquals(0, MapSyncHistory.lastSync(players, player, last, 0));
        assertEquals(60, MapSyncHistory.lastSync(players, player, last, -1));
        assertEquals(200, MapSyncHistory.lastSync(players, player, null, 0));
        assertEquals(0, MapSyncHistory.lastSync(players, UUID.randomUUID(), last, -1));
    }
}
