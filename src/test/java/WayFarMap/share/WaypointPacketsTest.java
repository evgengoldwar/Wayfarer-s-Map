package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class WaypointPacketsTest {

    @Test
    void splitByEncodedBytesEvenForThreeByteCharacters() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 8192; ++i) ids.add(UUID.randomUUID());
        List<SharedWaypoint> puts = new ArrayList<>();
        char[] text = new char[SharedWaypoint.MAX_NBT];
        Arrays.fill(text, '\u4e00');
        for (int i = 0; i < 8; ++i) {
            SharedWaypoint waypoint = new SharedWaypoint();
            waypoint.id = UUID.randomUUID();
            waypoint.iconNbt = new String(text);
            puts.add(waypoint);
        }

        List<UUID> received = new ArrayList<>();
        int count = 0;
        for (ShareNetwork.Waypoints part : ShareNetwork.Waypoints.parts(ids, puts)) {
            ByteBuf buf = Unpooled.buffer();
            part.toBytes(buf);
            assertTrue(buf.readableBytes() < 32767);
            ShareNetwork.Waypoints decoded = new ShareNetwork.Waypoints();
            decoded.fromBytes(buf);
            received.addAll(decoded.ids);
            for (SharedWaypoint waypoint : decoded.puts) {
                assertEquals(puts.get(count).id, waypoint.id);
                assertEquals(puts.get(count++).iconNbt, waypoint.iconNbt);
            }
        }
        assertEquals(ids, received);
        assertEquals(puts.size(), count);
    }
}
