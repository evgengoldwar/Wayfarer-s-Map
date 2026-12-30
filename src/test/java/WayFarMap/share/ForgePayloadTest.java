package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.client.C17PacketCustomPayload;
import net.minecraft.network.play.server.S3FPacketCustomPayload;

import org.junit.jupiter.api.Test;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** Round-trip the actual Minecraft 1.7.10 payload framing. Server and client use different length encodings. */
class ForgePayloadTest {

    @Test
    void fullWaypointSnapshotsSurviveServerPayloadFraming() throws Exception {
        for (int count : new int[] { 0, 1, 8191, 8192 }) {
            ShareNetwork.Waypoints sent = new ShareNetwork.Waypoints();
            sent.full = true;
            for (int i = 0; i < count; i++) sent.ids.add(new UUID(44, i));
            ByteBuf buffer = Unpooled.buffer();
            buffer.writeByte(14);
            sent.toBytes(buffer);
            // FMLIndexedMessageToMessageCodec wraps a copy of the encoded payload, including the discriminator.
            PacketBuffer wire = new PacketBuffer(Unpooled.buffer());
            new FMLProxyPacket(buffer.copy(), WayFarMap.MODID).toS3FPacket()
                .writePacketData(wire);
            S3FPacketCustomPayload packet = new S3FPacketCustomPayload();
            packet.readPacketData(wire);
            assertFalse(wire.isReadable());
            ByteBuf received = new FMLProxyPacket(packet).payload();
            assertEquals(14, received.readByte());
            ShareNetwork.Waypoints decoded = new ShareNetwork.Waypoints();
            decoded.fromBytes(received);
            assertFalse(received.isReadable());
            assertEquals(sent.ids, decoded.ids);
            assertTrue(decoded.full);
        }
    }

    @Test
    void poorlyCompressibleFullUploadFitsClientPayloadWithReceipt() throws Exception {
        Random random = new Random(128676);
        List<ChunkRecord> records = new ArrayList<>();
        for (int i = 0; i < ShareNetwork.MAX_UPLOAD_RECORDS; i++) {
            ChunkRecord chunk = new ChunkRecord();
            chunk.time = random.nextLong();
            chunk.chunkX = random.nextInt();
            chunk.chunkZ = random.nextInt();
            chunk.layer = -1;
            chunk.biomes = new byte[256];
            random.nextBytes(chunk.biomes);
            random.nextBytes(chunk.extra);
            for (int j = 0; j < chunk.colors.length; j++) chunk.colors[j] = random.nextInt();
            records.add(chunk);
        }
        ShareNetwork.Chunks sent = new ShareNetwork.Chunks(0, records, true);
        sent.receipt = 321;
        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(2);
        sent.toBytes(buffer);
        assertTrue(buffer.readableBytes() < 32767);
        PacketBuffer wire = new PacketBuffer(Unpooled.buffer());
        new FMLProxyPacket(buffer.copy(), WayFarMap.MODID).toC17Packet()
            .writePacketData(wire);
        C17PacketCustomPayload packet = new C17PacketCustomPayload();
        packet.readPacketData(wire);
        assertFalse(wire.isReadable());
        ByteBuf received = new FMLProxyPacket(packet).payload();
        assertEquals(2, received.readByte());
        ShareNetwork.Chunks decoded = new ShareNetwork.Chunks();
        decoded.fromBytes(received);
        assertFalse(received.isReadable());
        assertEquals(records.size(), decoded.records.size());
        assertEquals(sent.receipt, decoded.receipt);
        for (int i = 0; i < records.size(); i++) {
            ChunkRecord original = records.get(i), copy = decoded.records.get(i);
            assertArrayEquals(original.colors, copy.colors);
            assertArrayEquals(original.biomes, copy.biomes);
            assertArrayEquals(original.extra, copy.extra);
        }
    }
}
