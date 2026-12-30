package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class HelloIntegrityTest {

    private static void rejected(ByteBuf wire) {
        ShareNetwork.Hello decoded = new ShareNetwork.Hello();
        decoded.fromBytes(wire);
        assertEquals(0, decoded.protocol);
        assertEquals("", decoded.team);
        assertNull(decoded.mapGroup);
        assertFalse(wire.isReadable());
        assertNull(new ShareNetwork.HelloToServer().onMessage(decoded, null));
        assertNull(new ShareNetwork.HelloToClient().onMessage(decoded, null));
    }

    @Test
    void overlongTeamCannotShiftGroupOrMapIdentity() {
        for (int version : new int[] { 5, 6 }) {
            ByteBuf wire = Unpooled.buffer();
            wire.writeInt(version)
                .writeShort(65)
                .writeZero(65)
                .writeShort(3)
                .writeBytes(new byte[] { 1, 2, 3 });
            if (version >= 6) wire.writeLong(1)
                .writeLong(2);
            rejected(wire);
        }
    }

    @Test
    void invalidLengthsAndPartialIdsAreIgnoredWithoutChangingTeams() {
        rejected(
            Unpooled.buffer()
                .writeInt(6)
                .writeShort(-1));
        rejected(
            Unpooled.buffer()
                .writeInt(6)
                .writeShort(0)
                .writeShort(65)
                .writeZero(65));
        rejected(
            Unpooled.buffer()
                .writeInt(6)
                .writeShort(0)
                .writeShort(0)
                .writeLong(3));
        rejected(
            Unpooled.buffer()
                .writeInt(5)
                .writeShort(4)
                .writeByte(0));
    }

    @Test
    void exactByteLimitKeepsGroupAndUuidAligned() {
        String team = String.join("", java.util.Collections.nCopies(32, "я"));
        UUID id = new UUID(3, 5);
        ShareNetwork.Hello sent = new ShareNetwork.Hello(team, "red");
        sent.mapId = id;
        ByteBuf wire = Unpooled.buffer();
        sent.toBytes(wire);
        ShareNetwork.Hello decoded = new ShareNetwork.Hello();
        decoded.fromBytes(wire);
        assertEquals(team, decoded.team);
        assertEquals("red", decoded.mapGroup);
        assertEquals(id, decoded.mapId);
        assertFalse(wire.isReadable());
    }
}
