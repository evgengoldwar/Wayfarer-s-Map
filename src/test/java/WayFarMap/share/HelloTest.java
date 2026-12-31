package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class HelloTest {

    private static String readLegacy(ByteBuf buf) {
        byte[] bytes = new byte[buf.readShort()];
        buf.readBytes(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Test
    void oldHelloWithAndWithoutGroupIsStillReadable() {
        for (int version : new int[] { 2, 3, 5 }) {
            ByteBuf buf = Unpooled.buffer();
            buf.writeInt(version)
                .writeShort(3)
                .writeBytes(new byte[] { 'r', 'e', 'd' });
            if (version == 5) buf.writeShort(3)
                .writeBytes(new byte[] { 'a', 'l', 'l' });
            ShareNetwork.Hello hello = new ShareNetwork.Hello();
            hello.fromBytes(buf);
            assertEquals(version, hello.protocol);
            assertEquals("red", hello.team);
            assertEquals(version == 5 ? "all" : null, hello.mapGroup);
            assertNull(hello.mapId);
        }

        ShareNetwork.Hello client = new ShareNetwork.Hello();
        client.fromBytes(
            Unpooled.buffer()
                .writeInt(5)
                .writeShort(0));
        assertNull(client.mapGroup);
        assertNull(client.mapId);
    }

    @Test
    void v5ReadersSeeAnEmptyGroupBeforeTheOptionalId() {
        ByteBuf buf = Unpooled.buffer();
        ShareNetwork.Hello fromClient = new ShareNetwork.Hello();
        fromClient.mapId = UUID.randomUUID();
        fromClient.toBytes(buf);
        ByteBuf legacy = buf.duplicate();
        assertEquals(6, legacy.readInt());
        assertEquals("", readLegacy(legacy));
        assertEquals("", readLegacy(legacy));
        assertEquals(16, legacy.readableBytes());

        ShareNetwork.Hello received = new ShareNetwork.Hello();
        received.fromBytes(buf);
        assertEquals(fromClient.mapId, received.mapId);
        buf.clear();
        new ShareNetwork.Hello("red", "all").toBytes(buf);
        assertEquals(6, buf.readInt());
        assertEquals("red", readLegacy(buf));
        assertEquals("all", readLegacy(buf));
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void chunksOnlyAppendNonzeroReceipts() {
        ShareNetwork.Chunks upload = new ShareNetwork.Chunks(-1, Collections.singletonList(new ChunkRecord()), true);
        ByteBuf legacy = Unpooled.buffer();
        upload.toBytes(legacy);
        ShareNetwork.Chunks result = new ShareNetwork.Chunks();
        result.fromBytes(legacy.duplicate());
        assertEquals(0, result.receipt);
        ByteBuf modern = Unpooled.buffer();
        upload.receipt = 42;
        upload.toBytes(modern);
        assertEquals(legacy, modern.slice(0, legacy.readableBytes()));
        result = new ShareNetwork.Chunks();
        result.fromBytes(modern);
        assertEquals(42, result.receipt);
        assertEquals(1, result.records.size());
    }
}
