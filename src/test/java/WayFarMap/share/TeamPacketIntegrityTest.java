package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class TeamPacketIntegrityTest {

    private static ByteBuf packet() {
        ShareNetwork.Chunks upload = new ShareNetwork.Chunks(0, Collections.singletonList(new ChunkRecord()));
        ByteBuf wire = Unpooled.buffer();
        upload.toBytes(wire);
        return wire;
    }

    @Test
    void incompleteCompressedDataCannotBeAcknowledgedAsACompleteUpload() {
        ByteBuf wire = packet();
        wire.writerIndex(wire.writerIndex() - 1);
        wire.setInt(5, wire.getInt(5) - 1);
        ShareNetwork.Chunks decoded = new ShareNetwork.Chunks();
        decoded.fromBytes(wire);
        assertTrue(decoded.records.isEmpty());
    }

    @Test
    void rejectsTruncatedReceiptAndInvalidLength() {
        ByteBuf partial = packet();
        partial.writeInt(7);
        ByteBuf invalidLength = packet();
        invalidLength.setInt(5, Integer.MAX_VALUE);
        for (ByteBuf wire : new ByteBuf[] { partial, invalidLength }) {
            ShareNetwork.Chunks decoded = new ShareNetwork.Chunks();
            decoded.fromBytes(wire);
            assertTrue(decoded.records.isEmpty());
            assertEquals(0, decoded.receipt);
        }
    }

    @Test
    void validCoordinateLimitsRoundTripWhileTruncatedRequestsAreNotDispatched() {
        ByteBuf regions = Unpooled.buffer();
        new ShareNetwork.SavedRequest(new int[2 * ShareNetwork.SavedRequest.MAX]).toBytes(regions);
        ShareNetwork.SavedRequest saved = new ShareNetwork.SavedRequest();
        saved.fromBytes(regions);
        assertEquals(2 * ShareNetwork.SavedRequest.MAX, saved.regions.length);
        ByteBuf chunks = Unpooled.buffer();
        new ShareNetwork.LoadChunks(false, true, true, 7, new long[ShareNetwork.LoadChunks.MAX]).toBytes(chunks);
        ShareNetwork.LoadChunks loaded = new ShareNetwork.LoadChunks();
        loaded.fromBytes(chunks);
        assertEquals(ShareNetwork.LoadChunks.MAX, loaded.chunks.length);
        assertEquals(7, loaded.seq);

        saved = new ShareNetwork.SavedRequest();
        saved.fromBytes(
            Unpooled.buffer()
                .writeInt(1)
                .writeInt(4));
        new ShareNetwork.SavedRequestToServer().onMessage(saved, null);
        loaded = new ShareNetwork.LoadChunks();
        loaded.fromBytes(
            Unpooled.buffer()
                .writeZero(7)
                .writeInt(1));
        new ShareNetwork.LoadChunksToServer().onMessage(loaded, null);
    }

    @Test
    void invalidRequestCountsCannotAllocateNegativeArrays() {
        ShareNetwork.SavedRequest saved = new ShareNetwork.SavedRequest();
        saved.fromBytes(
            Unpooled.buffer()
                .writeInt(-1));
        assertEquals(0, saved.regions.length);
        ShareNetwork.LoadChunks load = new ShareNetwork.LoadChunks();
        load.fromBytes(
            Unpooled.buffer()
                .writeZero(7)
                .writeInt(-1));
        assertEquals(0, load.chunks.length);
    }
}
