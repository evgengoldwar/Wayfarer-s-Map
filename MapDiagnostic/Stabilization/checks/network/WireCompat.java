package WayFarMap.share;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.UUID;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** Load exactly one revision's real codecs per JVM. Only optional fields are accessed reflectively. */
public final class WireCompat {

    private static final UUID INSTALLATION = new UUID(11, 99);

    private static void write(Path path, IMessage message) throws Exception {
        ByteBuf wire = Unpooled.buffer();
        try {
            message.toBytes(wire);
            byte[] data = new byte[wire.readableBytes()];
            wire.readBytes(data);
            Files.write(path, data);
        } finally {
            wire.release();
        }
    }

    private static int read(Path path, IMessage message) throws Exception {
        ByteBuf wire = Unpooled.wrappedBuffer(Files.readAllBytes(path));
        try {
            message.fromBytes(wire);
            return wire.readableBytes();
        } finally {
            wire.release();
        }
    }

    private static void send(Path dir, int version) throws Exception {
        Files.createDirectories(dir);
        ShareNetwork.Hello client = new ShareNetwork.Hello();
        if (version >= 6) ShareNetwork.Hello.class.getField("mapId").set(client, INSTALLATION);
        write(dir.resolve("client"), client);
        write(dir.resolve("server"), new ShareNetwork.Hello("red", "everyone"));

        ChunkRecord record = new ChunkRecord();
        record.layer = -1;
        record.chunkX = -1025;
        record.chunkZ = 513;
        record.colors[17] = 0xff0099ff;
        record.biomes = new byte[256];
        record.biomes[7] = 19;
        ShareNetwork.Chunks upload = new ShareNetwork.Chunks(-1, Collections.singletonList(record), true);
        write(dir.resolve("chunks"), upload);
        if (version >= 6) {
            ShareNetwork.Chunks.class.getField("receipt").setLong(upload, 101);
            write(dir.resolve("receipt"), upload);
        }

        ShareNetwork.Waypoints full = new ShareNetwork.Waypoints();
        full.full = true;
        for (int i = 0; i < 8192; i++) full.ids.add(new UUID(0, i));
        write(dir.resolve("snapshot"), full);
    }

    private static void receive(Path dir, int version, String receiver) throws Exception {
        ShareNetwork.Hello client = new ShareNetwork.Hello();
        int remaining = read(dir.resolve("client"), client);
        int sender = client.protocol;
        boolean receipts = sender >= 6 && version >= 6;
        assert remaining == (sender >= 6 && version == 5 ? 16 : 0);
        if (receipts) assert INSTALLATION.equals(ShareNetwork.Hello.class.getField("mapId").get(client));
        ShareNetwork.Hello server = new ShareNetwork.Hello();
        assert read(dir.resolve("server"), server) == 0;
        assert server.protocol == sender && server.team.equals("red") && server.mapGroup.equals("everyone");

        ShareNetwork.Chunks upload = new ShareNetwork.Chunks();
        assert read(dir.resolve(receipts ? "receipt" : "chunks"), upload) == 0;
        assert upload.dimension == -1 && upload.backfill && upload.records.size() == 1;
        ChunkRecord record = upload.records.get(0);
        assert record.layer == -1 && record.chunkX == -1025 && record.chunkZ == 513;
        assert record.colors[17] == 0xff0099ff && record.biomes[7] == 19;
        if (version >= 6) assert ShareNetwork.Chunks.class.getField("receipt").getLong(upload) == (receipts ? 101 : 0);

        ShareNetwork.Waypoints full = new ShareNetwork.Waypoints();
        assert read(dir.resolve("snapshot"), full) == 0;
        assert full.full && full.ids.size() == 8192;
        for (int i = 0; i < 8192; i++) assert full.ids.get(i).equals(new UUID(0, i));
        System.out.printf("OK %s (v%d) -> %s (v%d), hello remainder %d, receipts %s%n",
            dir.getFileName(), sender, receiver, version, remaining, receipts);
    }

    public static void main(String[] args) throws Exception {
        if (!WireCompat.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        int version = ShareNetwork.class.getField("PROTOCOL").getInt(null);
        Path dir = Paths.get(args[1]);
        if ("send".equals(args[0])) send(dir, version);
        else receive(dir, version, args[2]);
    }
}
