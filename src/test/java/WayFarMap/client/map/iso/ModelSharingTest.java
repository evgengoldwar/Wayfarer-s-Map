package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class ModelSharingTest {

    @Test
    void proxyHashUsesTheChannelAndReadableBytesWithoutConsumingThePacket() {
        ByteBuf buffer = Unpooled.buffer();
        try {
            buffer.writeByte(99)
                .writeByte(12)
                .writeByte(34)
                .readerIndex(1);
            FMLProxyPacket packet = new FMLProxyPacket(buffer, "machine");
            long first = ModelCache.descriptionHash(packet);
            assertEquals(1, buffer.readerIndex());
            assertEquals(1, buffer.refCnt());
            buffer.setByte(0, 0);
            assertEquals(first, ModelCache.descriptionHash(packet));
            assertNotEquals(first, ModelCache.descriptionHash(new FMLProxyPacket(buffer, "tank")));
            buffer.setByte(2, 35);
            assertNotEquals(first, ModelCache.descriptionHash(packet));
            assertEquals(1, buffer.readerIndex());
        } finally {
            buffer.release();
        }
    }

    @Test
    void largeModelsKeepOverlaysOnEitherSideOfThePlaneBoundary() {
        for (int count : new int[] { 512, 513, 2048 }) {
            int[] data = new int[count * BlockModels.QUAD];
            for (int i = 0; i < count; i++) {
                face(data, i, 1, 16 + i);
            }
            face(data, 0, 2, -1);
            face(data, count - 2, 3, 0);
            face(data, count - 1, 2, 0);
            ModelQuads.layerOverlays(data, 0, data.length);
            int overlay = (count - 2) * BlockModels.QUAD;
            assertEquals(1, ModelQuads.layer(data[overlay + 3]));
            assertEquals(-1, data[overlay + 2] >> 16);
            assertEquals(0, ModelQuads.layer(data[overlay + BlockModels.QUAD + 3]));
        }
    }

    private static void face(int[] data, int index, int sprite, int z) {
        int start = index * BlockModels.QUAD;
        data[start] = sprite;
        for (int corner = 0; corner < 4; corner++) {
            int at = start + 1 + 4 * corner;
            int x = corner == 1 || corner == 2 ? 256 : 0;
            int y = corner >= 2 ? 256 : 0;
            data[at] = x << 16 | y;
            data[at + 1] = z << 16;
        }
    }
}
