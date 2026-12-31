package WayFarMap.share;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.INetHandler;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufOutputStream;

/**
 * The team map channel. The client says hello when it joins; a server with this mod and ServerUtilities answers,
 * and from then on the client uploads the chunks it maps and gets its teammates' ones, and the same for the waypoints
 * shared with the team. Servers without the mod never answer, so nothing else is ever sent there.
 */
public final class ShareNetwork {

    public static final int PROTOCOL = 6;
    /** 6: per-installation cursors and durable upload acknowledgements. */
    public static final int RECEIPTS_PROTOCOL = 6;
    /** 3: team waypoints ({@link Waypoints}), sent only when both sides say at least that. */
    public static final int WAYPOINTS_PROTOCOL = 3;
    /** 4: AE2 wireless access points ({@link Wireless}), sent only to clients that say at least that. */
    public static final int WIRELESS_PROTOCOL = 4;
    /**
     * 5: wireless chargers, drone centres, Monster Repellators, MagLev Pylons and Thaumostatic Spires the client has
     * seen ({@link MachineAsk}, {@link MachineList}), only with clients that say at least that. A layer added later
     * needs no new number: an older client ignores a list of a layer it doesn't know, an older server an ask of one.
     */
    public static final int MACHINES_PROTOCOL = 5;
    /** Records per message from the server: at most ~50 KB even uncompressed. */
    public static final int MAX_RECORDS = 32;
    /**
     * Records per upload: client packets are limited to 32 KB, and 16 records stay under it even if they don't
     * compress at all.
     */
    public static final int MAX_UPLOAD_RECORDS = 16;

    private static SimpleNetworkWrapper channel;

    private ShareNetwork() {}

    public static void register() {
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(WayFarMap.MODID);
        channel.registerMessage(HelloToServer.class, Hello.class, 0, Side.SERVER);
        channel.registerMessage(HelloToClient.class, Hello.class, 1, Side.CLIENT);
        channel.registerMessage(ChunksToServer.class, Chunks.class, 2, Side.SERVER);
        channel.registerMessage(ChunksToClient.class, Chunks.class, 3, Side.CLIENT);
        channel.registerMessage(TeammatesToClient.class, Teammates.class, 5, Side.CLIENT);
        channel.registerMessage(LoadBatchToClient.class, LoadBatch.class, 6, Side.CLIENT);
        channel.registerMessage(LoadDoneToServer.class, LoadDone.class, 7, Side.SERVER);
        channel.registerMessage(LoadChunksToServer.class, LoadChunks.class, 8, Side.SERVER);
        channel.registerMessage(SavedRequestToServer.class, SavedRequest.class, 9, Side.SERVER);
        channel.registerMessage(SavedChunksToClient.class, SavedChunks.class, 10, Side.CLIENT);
        channel.registerMessage(LoadAllowedToClient.class, LoadAllowed.class, 11, Side.CLIENT);
        channel.registerMessage(LoadEndedToClient.class, LoadEnded.class, 12, Side.CLIENT);
        channel.registerMessage(WaypointsToServer.class, Waypoints.class, 13, Side.SERVER);
        channel.registerMessage(WaypointsToClient.class, Waypoints.class, 14, Side.CLIENT);
        channel.registerMessage(TeleportToServer.class, TeleportRequest.class, 15, Side.SERVER);
        channel.registerMessage(WirelessToClient.class, Wireless.class, 16, Side.CLIENT);
        channel.registerMessage(MachinesToClient.class, MachineList.class, 17, Side.CLIENT);
        channel.registerMessage(MachineAskToServer.class, MachineAsk.class, 18, Side.SERVER);
        channel.registerMessage(SavedScanToServer.class, SavedScan.class, 19, Side.SERVER);
        channel.registerMessage(SavedScanToClient.class, SavedScan.class, 20, Side.CLIENT);
        channel.registerMessage(PollutionToClient.class, PollutionData.class, 21, Side.CLIENT);
        channel.registerMessage(UploadAckToClient.class, UploadAck.class, 22, Side.CLIENT);
    }

    public static void sendToServer(IMessage message) {
        channel.sendToServer(message);
    }

    public static void sendTo(IMessage message, EntityPlayerMP player) {
        channel.sendTo(message, player);
    }

    /**
     * Client hello (asks whether the server shares team maps) and the server's answer, which it sends again
     * whenever the player's team changes: {@code team} is the team id, empty without a team.
     */
    public static final class Hello implements IMessage {

        public int protocol = PROTOCOL;
        /** The player's team, for team waypoints; empty without one. */
        public String team = "";
        /**
         * From the server: whose map the player's goes into, the team's or the one shared with everyone (empty: none).
         * Added later, at the end: null from an older server, which shares the map with the team.
         */
        public String mapGroup;
        /** Optional client map identity. Older peers stop at team or mapGroup. */
        public UUID mapId;

        public Hello() {}

        public Hello(String team) {
            this(team, team);
        }

        public Hello(String team, String mapGroup) {
            this.team = team == null ? "" : team;
            this.mapGroup = mapGroup == null ? "" : mapGroup;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            try {
                protocol = buf.readInt();
                team = readString(buf);
                mapGroup = buf.isReadable() ? readString(buf) : null;
                mapId = protocol >= RECEIPTS_PROTOCOL && buf.isReadable() ? new UUID(buf.readLong(), buf.readLong())
                    : null;
            } catch (IOException | IndexOutOfBoundsException e) {
                // An invalid hello must neither change teams nor initiate an upload.
                WayFarMap.LOG.warn("Bad team map handshake", e);
                buf.skipBytes(buf.readableBytes());
                protocol = 0;
                team = "";
                mapGroup = null;
                mapId = null;
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(protocol);
            writeString(buf, team);
            boolean withId = protocol >= RECEIPTS_PROTOCOL && mapId != null;
            if (mapGroup != null || withId) {
                writeString(buf, mapGroup == null ? "" : mapGroup);
            }
            if (withId) {
                buf.writeLong(mapId.getMostSignificantBits());
                buf.writeLong(mapId.getLeastSignificantBits());
            }
        }

        private static String readString(ByteBuf buf) throws IOException {
            int length = buf.readUnsignedShort();
            if (length > 64) throw new IOException("Invalid team map ID length " + length);
            byte[] bytes = new byte[length];
            buf.readBytes(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        private static void writeString(ByteBuf buf, String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            buf.writeShort(bytes.length);
            buf.writeBytes(bytes);
        }
    }

    /** Map chunks of one dimension: uploads from a client, or teammates' chunks from the server. */
    public static final class Chunks implements IMessage {

        public int dimension;
        /** An upload of the map the player already had (any dimension, anywhere), not of chunks just mapped. */
        public boolean backfill;
        /** Zero for unconfirmed uploads (legacy peers) and all server broadcasts. */
        public long receipt;
        public final List<ChunkRecord> records = new ArrayList<>();
        /**
         * The records compressed, made on the first send: the server sends the same message to every teammate,
         * and compressing it once instead of once per teammate spares the server's tick.
         */
        private byte[] encoded;

        public Chunks() {}

        public Chunks(int dimension, List<ChunkRecord> records) {
            this.dimension = dimension;
            this.records.addAll(records);
        }

        public Chunks(int dimension, List<ChunkRecord> records, boolean backfill) {
            this(dimension, records);
            this.backfill = backfill;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            records.clear();
            receipt = 0;
            encoded = null;
            try {
                dimension = buf.readInt();
                backfill = buf.readBoolean();
                int length = buf.readInt();
                // v5 ends at the zlib stream. v6 may append exactly one receipt.
                int remaining = buf.readableBytes();
                if (length <= 0 || length != remaining && length != remaining - 8) {
                    throw new IOException("Invalid team map packet length");
                }
                byte[] data = new byte[length];
                buf.readBytes(data);
                try (
                    DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
                    int count = in.readShort();
                    if (count < 0 || count > MAX_RECORDS * 2) throw new IOException("Invalid team map record count");
                    for (int i = 0; i < count; i++) {
                        records.add(ChunkRecord.read(in));
                    }
                    // Verify the end of the stream and its checksum before accepting the receipt.
                    if (in.read() != -1) throw new IOException("Extra team map records");
                }
                if (buf.isReadable()) receipt = buf.readLong();
            } catch (IOException | IndexOutOfBoundsException e) {
                WayFarMap.LOG.warn("Bad team map message", e);
                records.clear();
                buf.skipBytes(buf.readableBytes());
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            byte[] data = encoded;
            if (data == null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
                    out.writeShort(records.size());
                    for (ChunkRecord record : records) {
                        record.write(out);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                data = bytes.toByteArray();
                encoded = data;
            }
            buf.writeInt(dimension);
            buf.writeBoolean(backfill);
            buf.writeInt(data.length);
            buf.writeBytes(data);
            if (receipt != 0) buf.writeLong(receipt);
        }
    }

    /** The server has persisted all chunks in this packet, or a more recent version of them. */
    public static final class UploadAck implements IMessage {

        public long receipt;

        public UploadAck() {}

        public UploadAck(long receipt) {
            this.receipt = receipt;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            receipt = buf.readLong();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeLong(receipt);
        }
    }

    /** Where the player's online teammates are (the player not included); sent twice a second. */
    public static final class Teammates implements IMessage {

        /** One teammate. */
        public static final class Mate {

            public UUID id;
            public String name;
            public int dimension;
            public double x, y, z;
            public float yaw;
        }

        public final List<Mate> mates = new ArrayList<>();

        @Override
        public void fromBytes(ByteBuf buf) {
            int count = Math.min(buf.readShort(), 256);
            for (int i = 0; i < count; i++) {
                Mate mate = new Mate();
                mate.id = new UUID(buf.readLong(), buf.readLong());
                byte[] name = new byte[Math.min(64, Math.max(0, buf.readShort()))];
                buf.readBytes(name);
                mate.name = new String(name, StandardCharsets.UTF_8);
                mate.dimension = buf.readInt();
                mate.x = buf.readDouble();
                mate.y = buf.readDouble();
                mate.z = buf.readDouble();
                mate.yaw = buf.readFloat();
                mates.add(mate);
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeShort(mates.size());
            for (Mate mate : mates) {
                buf.writeLong(mate.id.getMostSignificantBits());
                buf.writeLong(mate.id.getLeastSignificantBits());
                byte[] name = mate.name.getBytes(StandardCharsets.UTF_8);
                buf.writeShort(name.length);
                buf.writeBytes(name);
                buf.writeInt(mate.dimension);
                buf.writeDouble(mate.x);
                buf.writeDouble(mate.y);
                buf.writeDouble(mate.z);
                buf.writeFloat(mate.yaw);
            }
        }
    }

    /**
     * A batch of chunks of {@code /wf chunkload} was sent to the player (as the game sends chunks, just before this):
     * the client maps the inner ones (the outer ring is there for their neighbours), lets them all go, and answers
     * with {@link LoadDone}.
     */
    public static final class LoadBatch implements IMessage {

        public int job, index, dimension;
        public boolean with3d;
        /** Inner chunks to map and the chunks sent (inner and a ring around), inclusive. */
        public int innerX0, innerZ0, innerX1, innerZ1, outerX0, outerZ0, outerX1, outerZ1;
        /** Chunks of the whole area done before this batch, and in all. */
        public long doneBefore, total;
        /** The server's view distance: chunks this close to the player are the game's, not let go. */
        public int viewDistance;
        /**
         * For the log: chunks sent, those loaded again because the server had let them go before they were sent,
         * those it could not give, and the server's time on the batch (from its start, and working on it).
         */
        public int sent, reloaded, missing;
        public int serverMs, workMs;
        /** For the log: of those sent, the ones the player was made to watch, and those it watched already. */
        public int watched, alreadyWatched;
        /**
         * For chunks picked on the world map: which inner chunks to map (bit (z - innerZ0) * width + x - innerX0);
         * null maps them all. The others are only there for their neighbours (loaded so the picked ones get
         * finished), not to be put on the map.
         */
        public long[] picked;

        @Override
        public void fromBytes(ByteBuf buf) {
            job = buf.readInt();
            index = buf.readInt();
            dimension = buf.readInt();
            with3d = buf.readBoolean();
            innerX0 = buf.readInt();
            innerZ0 = buf.readInt();
            innerX1 = buf.readInt();
            innerZ1 = buf.readInt();
            outerX0 = buf.readInt();
            outerZ0 = buf.readInt();
            outerX1 = buf.readInt();
            outerZ1 = buf.readInt();
            doneBefore = buf.readLong();
            total = buf.readLong();
            viewDistance = buf.readInt();
            sent = buf.readInt();
            reloaded = buf.readInt();
            missing = buf.readInt();
            serverMs = buf.readInt();
            workMs = buf.readInt();
            int words = buf.readInt();
            if (words > 0) {
                picked = new long[Math.min(words, 1024)];
                for (int i = 0; i < picked.length; i++) {
                    picked[i] = buf.readLong();
                }
            }
            // Added later, at the end: a server of an older version sends none (read as 0), an older client
            // leaves them unread.
            if (buf.readableBytes() >= 8) {
                watched = buf.readInt();
                alreadyWatched = buf.readInt();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(job);
            buf.writeInt(index);
            buf.writeInt(dimension);
            buf.writeBoolean(with3d);
            buf.writeInt(innerX0);
            buf.writeInt(innerZ0);
            buf.writeInt(innerX1);
            buf.writeInt(innerZ1);
            buf.writeInt(outerX0);
            buf.writeInt(outerZ0);
            buf.writeInt(outerX1);
            buf.writeInt(outerZ1);
            buf.writeLong(doneBefore);
            buf.writeLong(total);
            buf.writeInt(viewDistance);
            buf.writeInt(sent);
            buf.writeInt(reloaded);
            buf.writeInt(missing);
            buf.writeInt(serverMs);
            buf.writeInt(workMs);
            buf.writeInt(picked == null ? 0 : picked.length);
            if (picked != null) {
                for (long word : picked) {
                    buf.writeLong(word);
                }
            }
            buf.writeInt(watched);
            buf.writeInt(alreadyWatched);
        }
    }

    /** The client mapped a batch of {@code /wf chunkload}: the server may send the next one. */
    public static final class LoadDone implements IMessage {

        public int job, index;

        public LoadDone() {}

        public LoadDone(int job, int index) {
            this.job = job;
            this.index = index;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            job = buf.readInt();
            index = buf.readInt();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(job);
            buf.writeInt(index);
        }
    }

    /** Both chunk selections and saved-region requests carry a count of 8-byte coordinate pairs. */
    private static int pairCount(ByteBuf buf, int limit) {
        int count = buf.readableBytes() < 4 ? -1 : buf.readInt();
        if (count < 0 || count > limit || buf.readableBytes() != 8 * count) {
            buf.skipBytes(buf.readableBytes());
            WayFarMap.LOG.warn("Invalid map coordinate count {}", count);
            return 0;
        }
        return count;
    }

    /**
     * Chunks picked on the world map's chunk loading view: to load (generating those not made yet) and map, or to
     * take off the queue again.
     */
    public static final class LoadChunks implements IMessage {

        /** Chunks per message: client packets are limited to 32 KB. */
        public static final int MAX = 3000;

        public boolean remove;
        /** Loaded for the 3D map too (the player records its blocks). */
        public boolean with3d;
        /** Only from the world's saved chunks (the region loading view): nothing is generated. */
        public boolean savedOnly;
        /**
         * The client's number of the pick (the parts of one pick share it): the server tells it back when the loading
         * ends ({@link LoadEnded}), so the client knows which of its queued chunks ended with it.
         */
        public int seq;
        public long[] chunks = new long[0];

        public LoadChunks() {}

        public LoadChunks(boolean remove, boolean with3d, boolean savedOnly, int seq, long[] chunks) {
            this.remove = remove;
            this.with3d = with3d;
            this.savedOnly = savedOnly;
            this.seq = seq;
            this.chunks = chunks;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            if (buf.readableBytes() < 11) {
                buf.skipBytes(buf.readableBytes());
                WayFarMap.LOG.warn("Truncated chunk selection");
                return;
            }
            remove = buf.readBoolean();
            with3d = buf.readBoolean();
            savedOnly = buf.readBoolean();
            seq = buf.readInt();
            int count = pairCount(buf, MAX);
            chunks = new long[count];
            for (int i = 0; i < count; i++) {
                chunks[i] = buf.readLong();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeBoolean(remove);
            buf.writeBoolean(with3d);
            buf.writeBoolean(savedOnly);
            buf.writeInt(seq);
            buf.writeInt(chunks.length);
            for (long chunk : chunks) {
                buf.writeLong(chunk);
            }
        }
    }

    /** The region loading view asks which chunks of these regions (x, z pairs) are saved in the world. */
    public static final class SavedRequest implements IMessage {

        /** Regions per message. */
        public static final int MAX = 64;

        public int[] regions = new int[0];

        public SavedRequest() {}

        public SavedRequest(int[] regions) {
            this.regions = regions;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            int count = pairCount(buf, MAX);
            regions = new int[count * 2];
            for (int i = 0; i < regions.length; i++) {
                regions[i] = buf.readInt();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(regions.length / 2);
            for (int value : regions) {
                buf.writeInt(value);
            }
        }
    }

    /**
     * From the client: asks which chunks of every region file of the player's dimension are saved (for "load only
     * the missing chunks"). The server answers a {@link SavedChunks} per region file, a few a tick, then this message
     * back with {@link #regions} the number of region files, as the end.
     */
    public static final class SavedScan implements IMessage {

        public int dimension, regions;

        public SavedScan() {}

        public SavedScan(int dimension, int regions) {
            this.dimension = dimension;
            this.regions = regions;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            dimension = buf.readInt();
            regions = buf.readInt();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeInt(regions);
        }
    }

    /** Which chunks of a region are saved in the world (or loaded): bit lz * 32 + lx. */
    public static final class SavedChunks implements IMessage {

        public int dimension, regionX, regionZ;
        public long[] bits = new long[16];

        @Override
        public void fromBytes(ByteBuf buf) {
            dimension = buf.readInt();
            regionX = buf.readInt();
            regionZ = buf.readInt();
            for (int i = 0; i < 16; i++) {
                bits[i] = buf.readLong();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeInt(regionX);
            buf.writeInt(regionZ);
            for (int i = 0; i < 16; i++) {
                buf.writeLong(bits[i]);
            }
        }
    }

    /**
     * Whether the player may load chunks from the world map (an operator, like the commands), and whether they may
     * use {@code /tp} (by a ServerUtilities rank as well as by being an operator): the client can't tell the second
     * from tab completion, which ignores ranks.
     */
    public static final class LoadAllowed implements IMessage {

        public boolean allowed;
        /** May use /tp. Added later, at the end: an older server sends none (read as false). */
        public boolean teleport;
        /**
         * The server answers {@link SavedScan}. Added later, at the end: an older server sends none (read as false),
         * and is not sent a message it doesn't know.
         */
        public boolean scan = true;
        /** Explicit opt-in for background mapping of loaded cave layers. Independent of /wf and SavedScan. */
        public boolean backgroundCaveScan;

        // A permission can arrive before the first world tick. Do not retain the old connection or let its
        // queued answer grant access after joining another server.
        private WeakReference<INetHandler> sender;

        public LoadAllowed() {}

        public LoadAllowed(boolean allowed, boolean teleport) {
            this(allowed, teleport, false);
        }

        public LoadAllowed(boolean allowed, boolean teleport, boolean backgroundCaveScan) {
            this.allowed = allowed;
            this.teleport = teleport;
            this.backgroundCaveScan = backgroundCaveScan;
        }

        void receivedFrom(INetHandler connection) {
            sender = new WeakReference<>(connection);
        }

        public boolean sentBy(INetHandler connection) {
            return connection != null && sender != null && sender.get() == connection;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            allowed = buf.readBoolean();
            teleport = buf.isReadable() && buf.readBoolean();
            scan = buf.isReadable() && buf.readBoolean();
            backgroundCaveScan = buf.isReadable() && buf.readBoolean();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeBoolean(allowed);
            buf.writeBoolean(teleport);
            buf.writeBoolean(scan);
            if (backgroundCaveScan) buf.writeBoolean(true);
        }
    }

    /**
     * The player's area loading ended: finished, stopped ({@code /wf chunkload stop}, the map's Stop button),
     * replaced by a new command, or none is running when the player joins. The chunks the client still shows queued
     * from picks up to {@link #seq} are no longer waited for (they would stay red forever).
     */
    public static final class LoadEnded implements IMessage {

        /** Picks up to this number ({@link LoadChunks#seq}) ended; {@link Integer#MAX_VALUE} for all of them. */
        public int seq;
        /** The area was loaded to the end (not stopped). */
        public boolean finished;

        public LoadEnded() {}

        public LoadEnded(int seq, boolean finished) {
            this.seq = seq;
            this.finished = finished;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            seq = buf.readInt();
            finished = buf.readBoolean();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(seq);
            buf.writeBoolean(finished);
        }
    }

    /**
     * Waypoints shared with the team. From a client: its own ones, new or changed ({@link #puts}) and no longer shared
     * ({@link #ids}). From the server: the same of the teammates. With {@link #full}, {@link #ids} are instead all
     * that are shared (by this player, or by the teammates): the receiver drops the others it knew.
     */
    public static final class Waypoints implements IMessage {

        /** One full ID snapshot must be atomic, otherwise each part deletes the preceding ones. */
        public static final int MAX_PER_PLAYER = 512;
        public static final int MAX_PUTS = 8;
        private static final int MAX_BYTES = 32_700;
        private static final int HEADER_BYTES = 1 + 4 + 4;
        static final int MAX_IDS = 8192;

        public boolean full;
        public final List<UUID> ids = new ArrayList<>();
        public final List<SharedWaypoint> puts = new ArrayList<>();

        /** Changes are independent packets. Measure the actual modified UTF-8 bytes used by writeUTF. */
        public static List<Waypoints> parts(List<UUID> removed, List<SharedWaypoint> changed) {
            List<Waypoints> result = new ArrayList<>();
            int idsPerPacket = Math.min(MAX_IDS, (MAX_BYTES - HEADER_BYTES) / 16);
            for (int i = 0; i < removed.size(); i += idsPerPacket) {
                Waypoints packet = new Waypoints();
                packet.ids.addAll(removed.subList(i, Math.min(i + idsPerPacket, removed.size())));
                result.add(packet);
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream counter = new DataOutputStream(buffer);
            Waypoints packet = null;
            int bytes = HEADER_BYTES;
            for (SharedWaypoint waypoint : changed) {
                buffer.reset();
                try {
                    waypoint.write(counter);
                } catch (IOException e) {
                    throw new IllegalArgumentException("Invalid waypoint text", e);
                }
                int size = buffer.size();
                if (size + HEADER_BYTES > MAX_BYTES) throw new IllegalArgumentException("Waypoint too large");
                if (packet == null || packet.puts.size() >= MAX_PUTS || bytes + size > MAX_BYTES) {
                    packet = new Waypoints();
                    result.add(packet);
                    bytes = HEADER_BYTES;
                }
                packet.puts.add(waypoint);
                bytes += size;
            }
            return result;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            ids.clear();
            puts.clear();
            try (ByteBufInputStream in = new ByteBufInputStream(buf)) {
                int flag = in.readUnsignedByte();
                if (flag > 1) throw new IOException("Invalid team waypoint flag");
                full = flag == 1;
                int count = in.readInt();
                if (count < 0 || count > MAX_IDS || in.available() < count * 16 + 4) {
                    throw new IOException("Invalid team waypoint ID count " + count);
                }
                for (int i = 0; i < count; i++) {
                    ids.add(new UUID(in.readLong(), in.readLong()));
                }
                count = in.readInt();
                if (count < 0 || count > MAX_PUTS) throw new IOException("Invalid team waypoint count " + count);
                for (int i = 0; i < count; i++) {
                    puts.add(SharedWaypoint.read(in));
                }
                if (in.available() != 0) throw new IOException("Trailing team waypoint data");
            } catch (IOException | RuntimeException e) {
                WayFarMap.LOG.warn("Bad team waypoints message", e);
                buf.skipBytes(buf.readableBytes());
                full = false;
                ids.clear();
                puts.clear();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            if (ids.size() > MAX_IDS || puts.size() > MAX_PUTS) {
                throw new IllegalArgumentException("Team waypoints exceed the packet limits");
            }
            try (ByteBufOutputStream out = new ByteBufOutputStream(buf)) {
                out.writeBoolean(full);
                out.writeInt(ids.size());
                for (UUID id : ids) {
                    out.writeLong(id.getMostSignificantBits());
                    out.writeLong(id.getLeastSignificantBits());
                }
                out.writeInt(puts.size());
                for (SharedWaypoint waypoint : puts) {
                    waypoint.write(out);
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // Forge dispatches on the main thread. Inboxes defer work to the corresponding tick.

    public static final class WaypointsToServer implements IMessageHandler<Waypoints, IMessage> {

        @Override
        public IMessage onMessage(Waypoints message, MessageContext context) {
            TeamMapServer.receive(context.getServerHandler().playerEntity, message);
            return null;
        }
    }

    public static final class WaypointsToClient implements IMessageHandler<Waypoints, IMessage> {

        @Override
        public IMessage onMessage(Waypoints message, MessageContext context) {
            WayFarMap.proxy.receiveTeamMap(message);
            return null;
        }
    }

    public static final class LoadBatchToClient implements IMessageHandler<LoadBatch, IMessage> {

        @Override
        public IMessage onMessage(LoadBatch message, MessageContext context) {
            WayFarMap.proxy.receiveChunkLoad(message);
            return null;
        }
    }

    public static final class LoadDoneToServer implements IMessageHandler<LoadDone, IMessage> {

        @Override
        public IMessage onMessage(LoadDone message, MessageContext context) {
            ChunkLoadServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            return null;
        }
    }

    public static final class LoadChunksToServer implements IMessageHandler<LoadChunks, IMessage> {

        @Override
        public IMessage onMessage(LoadChunks message, MessageContext context) {
            if (message.chunks.length > 0) {
                ChunkLoadServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            }
            return null;
        }
    }

    public static final class SavedRequestToServer implements IMessageHandler<SavedRequest, IMessage> {

        @Override
        public IMessage onMessage(SavedRequest message, MessageContext context) {
            if (message.regions.length > 0) {
                ChunkLoadServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            }
            return null;
        }
    }

    public static final class SavedScanToServer implements IMessageHandler<SavedScan, IMessage> {

        @Override
        public IMessage onMessage(SavedScan message, MessageContext context) {
            ChunkLoadServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            return null;
        }
    }

    public static final class SavedScanToClient implements IMessageHandler<SavedScan, IMessage> {

        @Override
        public IMessage onMessage(SavedScan message, MessageContext context) {
            WayFarMap.proxy.receiveChunkLoad(message);
            return null;
        }
    }

    public static final class SavedChunksToClient implements IMessageHandler<SavedChunks, IMessage> {

        @Override
        public IMessage onMessage(SavedChunks message, MessageContext context) {
            WayFarMap.proxy.receiveChunkLoad(message);
            return null;
        }
    }

    public static final class LoadEndedToClient implements IMessageHandler<LoadEnded, IMessage> {

        @Override
        public IMessage onMessage(LoadEnded message, MessageContext context) {
            WayFarMap.proxy.receiveChunkLoad(message);
            return null;
        }
    }

    public static final class LoadAllowedToClient implements IMessageHandler<LoadAllowed, IMessage> {

        @Override
        public IMessage onMessage(LoadAllowed message, MessageContext context) {
            message.receivedFrom(context.netHandler);
            WayFarMap.proxy.receiveChunkLoad(message);
            return null;
        }
    }

    /**
     * Teleport from the world map, also into another dimension (operators only, see {@link TeleportServer}).
     * {@code y} is 0 when the client doesn't know the height there: the server finds it.
     */
    public static final class TeleportRequest implements IMessage {

        public int dimension, x, y, z;

        public TeleportRequest() {}

        public TeleportRequest(int dimension, int x, int y, int z) {
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            dimension = buf.readInt();
            x = buf.readInt();
            y = buf.readInt();
            z = buf.readInt();
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeInt(x);
            buf.writeInt(y);
            buf.writeInt(z);
        }
    }

    /**
     * The AE2 wireless access points of the networks the player's wireless terminals are linked to, all of them each
     * time (sent again when one changes). {@link #infinite}: one of those terminals has an Infinity Booster Card, so
     * the range doesn't matter.
     */
    public static final class Wireless implements IMessage {

        private static final int MAX = 4096;

        public boolean infinite;
        public final List<WirelessPoint> points = new ArrayList<>();

        public Wireless() {}

        public Wireless(boolean infinite, List<WirelessPoint> points) {
            this.infinite = infinite;
            this.points.addAll(points);
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            infinite = buf.readBoolean();
            int count = Math.min(MAX, buf.readInt());
            for (int i = 0; i < count; i++) {
                points.add(WirelessPoint.read(buf));
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeBoolean(infinite);
            int count = Math.min(MAX, points.size());
            buf.writeInt(count);
            for (int i = 0; i < count; i++) {
                points.get(i)
                    .write(buf);
            }
        }
    }

    /**
     * The server's answer about the machines of one layer the client asked about ({@link MachineAsk}), those of them
     * in loaded chunks; all of them each time, sent again when one changes. An empty one after the hello tells the
     * client the server answers. {@code foreign}: GregTech chargers there that don't charge this player.
     */
    public static final class MachineList implements IMessage {

        /**
         * {@link #POLLUTION}: an empty list of it says the server can tell GregTech pollution; the client then asks
         * with a {@link MachineAsk} of that layer ({dimension, radius in chunks, 0, 0}) and gets a
         * {@link PollutionData}.
         */
        public static final int CHARGERS = 0, DRONES = 1, GUARDS = 2, FLIGHT = 3, POLLUTION = 4, LAYERS = 5;

        public int layer;
        public final List<MachinePoint> points = new ArrayList<>(), foreign = new ArrayList<>();

        public MachineList() {}

        public MachineList(int layer) {
            this.layer = layer;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            layer = buf.readByte();
            read(buf, points);
            read(buf, foreign);
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeByte(layer);
            write(buf, points);
            write(buf, foreign);
        }

        private static void read(ByteBuf buf, List<MachinePoint> into) {
            int count = Math.min(MachineAsk.MAX, buf.readInt());
            for (int i = 0; i < count; i++) {
                into.add(MachinePoint.read(buf));
            }
        }

        private static void write(ByteBuf buf, List<MachinePoint> from) {
            int count = Math.min(MachineAsk.MAX, from.size());
            buf.writeInt(count);
            for (int i = 0; i < count; i++) {
                from.get(i)
                    .write(buf);
            }
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof MachineList && layer == ((MachineList) o).layer
                && points.equals(((MachineList) o).points)
                && foreign.equals(((MachineList) o).foreign);
        }

        @Override
        public int hashCode() {
            return points.hashCode() * 31 + foreign.hashCode();
        }
    }

    /**
     * GregTech pollution of the loaded chunks around the player, from the server: each chunk's offset from
     * ({@link #chunkX}, {@link #chunkZ}) and its pollution (0 too, so the client forgets what was cleaned). Only sent
     * to a client that asked for it.
     */
    public static final class PollutionData implements IMessage {

        /** Chunks per message at most: a square of 129 x 129. */
        public static final int MAX = 129 * 129;

        public int dimension, chunkX, chunkZ;
        public short[] dx = new short[0], dz = new short[0];
        public int[] values = new int[0];

        @Override
        public void fromBytes(ByteBuf buf) {
            dimension = buf.readInt();
            chunkX = buf.readInt();
            chunkZ = buf.readInt();
            int count = Math.max(0, Math.min(MAX, buf.readInt()));
            dx = new short[count];
            dz = new short[count];
            values = new int[count];
            for (int i = 0; i < count; i++) {
                dx[i] = buf.readShort();
                dz[i] = buf.readShort();
                values[i] = buf.readInt();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeInt(chunkX);
            buf.writeInt(chunkZ);
            int count = Math.min(MAX, values.length);
            buf.writeInt(count);
            for (int i = 0; i < count; i++) {
                buf.writeShort(dx[i]);
                buf.writeShort(dz[i]);
                buf.writeInt(values[i]);
            }
        }
    }

    public static final class PollutionToClient implements IMessageHandler<PollutionData, IMessage> {

        @Override
        public IMessage onMessage(PollutionData message, MessageContext context) {
            WayFarMap.proxy.receiveMachines(message);
            return null;
        }
    }

    /** The machines of one layer the client has seen: {dimension, x, y, z} each, at most {@link #MAX}. */
    public static final class MachineAsk implements IMessage {

        public static final int MAX = 256;

        public int layer;
        public final List<int[]> positions = new ArrayList<>();

        public MachineAsk() {}

        public MachineAsk(int layer, List<int[]> positions) {
            this.layer = layer;
            this.positions.addAll(positions.subList(0, Math.min(MAX, positions.size())));
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            layer = buf.readByte();
            int count = buf.readInt();
            if (layer < 0 || layer >= MachineList.LAYERS || count < 0 || count > MAX) {
                layer = -1;
                return;
            }
            for (int i = 0; i < count; i++) {
                positions.add(new int[] { buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt() });
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeByte(layer);
            buf.writeInt(positions.size());
            for (int[] p : positions) {
                for (int v : p) {
                    buf.writeInt(v);
                }
            }
        }
    }

    public static final class MachinesToClient implements IMessageHandler<MachineList, IMessage> {

        @Override
        public IMessage onMessage(MachineList message, MessageContext context) {
            WayFarMap.proxy.receiveMachines(message);
            return null;
        }
    }

    public static final class MachineAskToServer implements IMessageHandler<MachineAsk, IMessage> {

        @Override
        public IMessage onMessage(MachineAsk message, MessageContext context) {
            if (message.layer >= 0) {
                MachineServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            }
            return null;
        }
    }

    public static final class WirelessToClient implements IMessageHandler<Wireless, IMessage> {

        @Override
        public IMessage onMessage(Wireless message, MessageContext context) {
            WayFarMap.proxy.receiveWireless(message);
            return null;
        }
    }

    public static final class TeleportToServer implements IMessageHandler<TeleportRequest, IMessage> {

        @Override
        public IMessage onMessage(TeleportRequest message, MessageContext context) {
            TeleportServer.INSTANCE.receive(context.getServerHandler().playerEntity, message);
            return null;
        }
    }

    public static final class HelloToServer implements IMessageHandler<Hello, IMessage> {

        // Each login may start a new session. A disconnect must not retain a player or their world.
        private static final WeakHashMap<EntityPlayerMP, Long> NEXT = new WeakHashMap<>();

        static void reset() {
            NEXT.clear();
        }

        @Override
        public IMessage onMessage(Hello message, MessageContext context) {
            if (message.protocol <= 0) return null;
            EntityPlayerMP player = context.getServerHandler().playerEntity;
            long now = System.currentTimeMillis();
            if (player == null || now < NEXT.getOrDefault(player, 0L)) return null;
            NEXT.put(player, now + 3000L);
            TeamMapServer.receive(player, message);
            WirelessServer.INSTANCE.receive(player, message);
            MachineServer.INSTANCE.receive(player, message);
            return null;
        }
    }

    public static final class ChunksToServer implements IMessageHandler<Chunks, IMessage> {

        @Override
        public IMessage onMessage(Chunks message, MessageContext context) {
            TeamMapServer.receive(context.getServerHandler().playerEntity, message);
            return null;
        }
    }

    /** The client proxy passes these to the client's team map (the dedicated server never gets them). */
    public static final class HelloToClient implements IMessageHandler<Hello, IMessage> {

        @Override
        public IMessage onMessage(Hello message, MessageContext context) {
            if (message.protocol <= 0) return null;
            WayFarMap.proxy.receiveTeamMap(message);
            return null;
        }
    }

    public static final class TeammatesToClient implements IMessageHandler<Teammates, IMessage> {

        @Override
        public IMessage onMessage(Teammates message, MessageContext context) {
            WayFarMap.proxy.receiveTeamMap(message);
            return null;
        }
    }

    public static final class UploadAckToClient implements IMessageHandler<UploadAck, IMessage> {

        @Override
        public IMessage onMessage(UploadAck message, MessageContext context) {
            WayFarMap.proxy.receiveTeamMap(message);
            return null;
        }
    }

    public static final class ChunksToClient implements IMessageHandler<Chunks, IMessage> {

        @Override
        public IMessage onMessage(Chunks message, MessageContext context) {
            WayFarMap.proxy.receiveTeamMap(message);
            return null;
        }
    }
}
