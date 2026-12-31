package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class WaypointSnapshotTest {

    private static ShareNetwork.Waypoints snapshot(int count) {
        ShareNetwork.Waypoints message = new ShareNetwork.Waypoints();
        message.full = true;
        for (int i = 0; i < count; i++) {
            message.ids.add(new UUID(0, i));
        }
        return message;
    }

    @Test
    void fullListBoundariesPreserveEveryIdWithoutTrailingBytes() {
        for (int count : new int[] { 0, 1, 512, 8191, 8192 }) {
            ShareNetwork.Waypoints source = snapshot(count);
            ByteBuf wire = Unpooled.buffer();
            source.toBytes(wire);
            assertEquals(9 + count * 16, wire.readableBytes());
            ShareNetwork.Waypoints decoded = new ShareNetwork.Waypoints();
            decoded.fromBytes(wire);
            assertTrue(decoded.full);
            assertEquals(source.ids, decoded.ids);
            assertFalse(wire.isReadable());
        }
    }

    private static void rejected(ByteBuf wire) {
        ShareNetwork.Waypoints decoded = new ShareNetwork.Waypoints();
        decoded.fromBytes(wire);
        assertFalse(decoded.full);
        assertTrue(decoded.ids.isEmpty());
        assertTrue(decoded.puts.isEmpty());
        assertFalse(wire.isReadable());
    }

    @Test
    void legacyOversizedFullListNeverDeletesAnything() {
        for (long last : new long[] { 0, 1L << 32, -1 }) {
            ByteBuf wire = Unpooled.buffer();
            snapshot(8192).toBytes(wire);
            wire.setInt(1, 8193);
            // The first four bytes of the extra UUID used to be treated as the put count.
            wire.writerIndex(wire.writerIndex() - 4);
            wire.writeLong(last)
                .writeLong(8192)
                .writeInt(0);
            rejected(wire);
        }
    }

    @Test
    void senderRejectsOverLimitBeforeAppendingPartialData() {
        ByteBuf wire = Unpooled.buffer();
        assertThrows(IllegalArgumentException.class, () -> snapshot(8193).toBytes(wire));
        ShareNetwork.Waypoints changed = new ShareNetwork.Waypoints();
        for (int i = 0; i < 9; i++) {
            SharedWaypoint waypoint = new SharedWaypoint();
            waypoint.id = new UUID(0, i);
            changed.puts.add(waypoint);
        }
        assertThrows(IllegalArgumentException.class, () -> changed.toBytes(wire));
        assertEquals(0, wire.writerIndex());
    }

    @Test
    void negativeCountsTrailingBytesAndMissingFieldsCannotBecomeAFullReset() {
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(-1)
                .writeInt(0));
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(0)
                .writeInt(-1));
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(0)
                .writeInt(9));
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(0)
                .writeInt(0)
                .writeByte(0));
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(1)
                .writeLong(0));
        rejected(
            Unpooled.buffer()
                .writeBoolean(true)
                .writeInt(0)
                .writeInt(1)
                .writeLong(0));
    }
}
