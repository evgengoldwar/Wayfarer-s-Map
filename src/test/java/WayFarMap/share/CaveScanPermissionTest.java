package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;

import net.minecraft.network.INetHandler;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class CaveScanPermissionTest {

    @Test
    void oldServersNeverGrantEvenWhenEveryLegacyPermissionIsSet() {
        ByteBuf wire = Unpooled.buffer();
        try {
            for (int length = 1; length <= 3; length++) {
                wire.clear();
                for (int i = 0; i < length; i++) wire.writeBoolean(true);
                ShareNetwork.LoadAllowed decoded = new ShareNetwork.LoadAllowed(true, true, true);
                decoded.fromBytes(wire);
                assertTrue(decoded.allowed);
                assertEquals(length >= 2, decoded.teleport);
                assertEquals(length >= 3, decoded.scan);
                assertFalse(decoded.backgroundCaveScan);
            }
        } finally {
            wire.release();
        }
    }

    @Test
    void grantingAndRevokingDoNotChangeTheLegacyPrefixOrRequireOperatorRights() {
        ByteBuf wire = Unpooled.buffer();
        try {
            ShareNetwork.LoadAllowed decoded = new ShareNetwork.LoadAllowed();
            for (boolean grant : new boolean[] { true, false }) {
                wire.clear();
                new ShareNetwork.LoadAllowed(false, false, grant).toBytes(wire);
                assertEquals(grant ? 4 : 3, wire.readableBytes());
                assertEquals(0, wire.getByte(0));
                assertEquals(0, wire.getByte(1));
                assertEquals(1, wire.getByte(2));
                decoded.fromBytes(wire);
                assertFalse(decoded.allowed);
                assertFalse(decoded.teleport);
                assertTrue(decoded.scan);
                assertEquals(grant, decoded.backgroundCaveScan);
                assertFalse(wire.isReadable());
            }
        } finally {
            wire.release();
        }
    }

    @Test
    void queuedGrantIsValidOnlyOnItsOriginalConnection() {
        INetHandler first = connection();
        INetHandler second = connection();
        ShareNetwork.LoadAllowed grant = new ShareNetwork.LoadAllowed(false, false, true);
        assertFalse(grant.sentBy(first));
        grant.receivedFrom(first);
        assertTrue(grant.sentBy(first));
        assertFalse(grant.sentBy(null));
        assertFalse(grant.sentBy(second));
    }

    private static INetHandler connection() {
        return (INetHandler) Proxy.newProxyInstance(
            INetHandler.class.getClassLoader(),
            new Class<?>[] { INetHandler.class },
            (proxy, method, args) -> null);
    }
}
