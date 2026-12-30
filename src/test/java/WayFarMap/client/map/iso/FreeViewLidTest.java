package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

class FreeViewLidTest {

    @Test
    void fullColumnIsDistinctFromAnEmptyColumnAcrossTheRunsTexture() {
        ByteBuffer head = ByteBuffer.allocate(4);
        for (int address : new int[] { 0, 0x123456, 0x7FFF00 }) {
            for (int count : new int[] { 0, 1, 254, 255, 256 }) {
                head.clear();
                FreeViewLid.putHead(head, address, count);
                int encoded = head.getInt(0);
                assertEquals(address, encoded >>> 8 & 0x7FFFFF);
                assertEquals(count, (encoded >>> 31) * 256 + (encoded & 255));
            }
        }
    }
}
