package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class HelloTest {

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
