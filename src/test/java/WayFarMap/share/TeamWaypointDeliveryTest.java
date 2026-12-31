package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import WayFarMap.client.waypoint.TeamWaypoints;
import WayFarMap.client.waypoint.Waypoint;
import WayFarMap.client.waypoint.WaypointManager;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class TeamWaypointDeliveryTest {

    private static final UUID PLAYER = new UUID(0, 0);

    private static List<ShareNetwork.Waypoints> messages(int size) {
        List<SharedWaypoint> shared = new ArrayList<>();
        for (int i = 0; i <= size; i++) {
            SharedWaypoint point = new SharedWaypoint();
            point.id = new UUID(1, i);
            point.owner = i == size ? PLAYER : new UUID(0, 1 + i / ShareNetwork.Waypoints.MAX_PER_PLAYER);
            shared.add(point);
        }
        return TeamWaypointServer.snapshot(PLAYER, shared);
    }

    private static ShareNetwork.Waypoints throughWire(ShareNetwork.Waypoints part) {
        ByteBuf wire = Unpooled.buffer();
        try {
            part.toBytes(wire);
            if (!part.full) assertTrue(wire.readableBytes() <= 32700);
            ShareNetwork.Waypoints decoded = new ShareNetwork.Waypoints();
            decoded.fromBytes(wire);
            assertFalse(wire.isReadable());
            return decoded;
        } finally {
            wire.release();
        }
    }

    @Test
    void fullOrUpdatesOnlyNeverASequenceOfDestructiveSubsets() {
        for (int count : new int[] { 0, 1, 8191, 8192, 8193, 16384 }) {
            Set<UUID> delivered = new HashSet<>();
            int snapshots = 0;
            for (ShareNetwork.Waypoints part : messages(count)) {
                ShareNetwork.Waypoints decoded = throughWire(part);
                if (decoded.full) {
                    snapshots++;
                    assertEquals(count, decoded.ids.size());
                } else {
                    assertTrue(decoded.ids.isEmpty());
                }
                for (SharedWaypoint point : decoded.puts) {
                    assertFalse(PLAYER.equals(point.owner));
                    assertTrue(delivered.add(point.id));
                }
            }
            assertEquals(count > 8192 ? 0 : 1, snapshots);
            assertEquals(count, delivered.size());
        }
    }

    @Test
    @ResourceLock("waypoints")
    void delayedRepeatedAndMissingUpdatesPreserveLocalAndPreviousTeamData(@TempDir File root) {
        WaypointManager manager = WaypointManager.INSTANCE;
        TeamWaypoints team = TeamWaypoints.INSTANCE;
        team.reset();
        try {
            manager.load(root);
            Waypoint own = new Waypoint("Local", 0, 1, 0, 0);
            manager.addWaypoint(own);
            Waypoint existing = new Waypoint("Earlier", 1, 1, 1, 0);
            existing.shareId = new UUID(9, 9).toString();
            existing.owner = new UUID(0, 3).toString();
            manager.addWaypoint(existing);
            List<ShareNetwork.Waypoints> parts = messages(8193);
            // A whole set cannot be reconciled here. Deliver two parts in reverse order and repeat one.
            team.receive(throughWire(parts.get(2)));
            team.receive(throughWire(parts.get(0)));
            team.receive(throughWire(parts.get(2)));
            team.tick();
            List<Waypoint> result = manager.getWaypoints();
            assertTrue(result.contains(own));
            assertTrue(result.contains(existing));
            assertEquals(2 + 2 * ShareNetwork.Waypoints.MAX_PUTS, result.size());
            // A later authoritative list can reconcile obsolete entries without touching local waypoints.
            team.receive(throughWire(messages(0).get(0)));
            team.tick();
            assertEquals(1, result.size());
            assertTrue(result.contains(own));
        } finally {
            team.reset();
            manager.unload();
        }
    }
}
