package WayFarMap.share;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.DimensionManager;

import WayFarMap.Config;
import WayFarMap.Perf;
import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;
import WayFarMap.share.TeamFiles.StoredChunk;
import WayFarMap.share.TeamFiles.StoredRegion;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.simpleimpl.IMessage;

/**
 * Server side of the team map: every ServerUtilities team gets a shared map. Clients with the mod upload the chunks
 * they map, and on joining a team (or the server, while in one) the whole map they already had; the server keeps
 * the most recently mapped version of each chunk per team, passes new chunks on to all online teammates (whatever
 * dimension they are in), and when a player joins sends everything the team got since that player last synced, in
 * every dimension: the player's own first, nearest regions first. So the maps of a team merge, newer chunks winning,
 * and every dimension the team explored can be looked at right away.
 * <p>
 * Stored in {@code <world>/wayfarmap/teams/<team>/dim<id>/<surface|caveN>/r.X.Z.bin}, one file per 32x32 chunks.
 * <p>
 * The waypoints teammates share with each other go through here too, to {@link TeamWaypointServer}.
 */
public final class TeamMapServer {

    public static final TeamMapServer INSTANCE = new TeamMapServer();

    private static final int REGION_SHIFT = TeamFiles.REGION_SHIFT;
    /** Upload sanity limits: chunks must be near the uploader, and not too many per second. */
    private static final int MAX_UPLOAD_DISTANCE = 96;
    /** Messages of teammates' chunks sent per player per tick while catching up. */
    private static final int SYNC_MESSAGES_PER_TICK = 1;
    private static final long SAVE_INTERVAL_MS = 30_000, IDLE_UNLOAD_MS = 120_000;

    private static Boolean active;

    /**
     * Region files are written here, not on the server thread: a save of many changed regions (a teammate uploading
     * a big map) would otherwise lag the server. One thread, so writes of the same file never overlap.
     */
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "WayFarMap team map saver");
        thread.setDaemon(true);
        return thread;
    });

    /** Team maps are shared only where ServerUtilities (teams) is installed. */
    public static boolean isActive() {
        if (active == null) {
            active = Loader.isModLoaded("serverutilities");
        }
        return active;
    }

    private final Queue<Object[]> inbox = new ConcurrentLinkedQueue<>();
    /** Players whose client has the mod (said hello). */
    private final Set<UUID> capable = new HashSet<>();
    /** Those of them whose client knows team waypoints. */
    private final Set<UUID> waypointCapable = new HashSet<>();
    private final TeamWaypointServer waypoints = new TeamWaypointServer(this);
    private final Map<String, TeamStore> teams = new HashMap<>();
    private final Map<UUID, UUID> mapIds = new HashMap<>();
    private final Map<UUID, Sync> syncs = new HashMap<>();
    /** Server tick owns player state. The writer owns TeamStore data and publishes detached results only. */
    private final Map<UUID, UploadQueue> uploads = new HashMap<>();
    private Queue<Runnable> replies = new ConcurrentLinkedQueue<>();
    private UploadLimits limits = new UploadLimits();
    private long lastFlush;
    /** The team each capable player was last told about, to notice joining, creating or leaving one. */
    private final Map<UUID, String> knownTeams = new HashMap<>();
    private File root;
    private long lastSave;
    private int tick;

    private TeamMapServer() {}

    /** Keep incoming messages queued until the end of the server tick. */
    static void receive(EntityPlayerMP player, IMessage message) {
        if (isActive() && player != null) {
            INSTANCE.inbox.add(new Object[] { player, message });
        }
    }

    // ---------------------------------------------------------------- events

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        long perf = Perf.start();
        try {
            serverTick(event);
        } finally {
            Perf.end(Perf.Part.TEAM_MAP, perf);
        }
    }

    private void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        tick++;
        long now = System.currentTimeMillis();
        if (tick % 100 == 0) {
            checkTeams();
        }
        if (tick % 10 == 0) {
            sendTeammates();
        }
        Runnable reply;
        while ((reply = replies.poll()) != null) {
            try {
                reply.run();
            } catch (RuntimeException e) {
                WayFarMap.LOG.warn("Team map: could not deliver upload result", e);
            }
        }
        Object[] entry;
        while ((entry = inbox.poll()) != null) {
            EntityPlayerMP player = (EntityPlayerMP) entry[0];
            if (!isOnline(player)) {
                // Came after the player left (or from the world before a restart): handled, it would add them back
                // as online, keeping the old player and its world.
                continue;
            }
            try {
                if (entry[1] instanceof ShareNetwork.Hello) {
                    onHello(player, (ShareNetwork.Hello) entry[1]);
                } else if (entry[1] instanceof ShareNetwork.Waypoints) {
                    String team = knownTeams.get(player.getUniqueID());
                    if (team != null && !team.isEmpty() && waypointCapable.contains(player.getUniqueID())) {
                        waypoints.receive(player, team, (ShareNetwork.Waypoints) entry[1]);
                    }
                } else if (entry[1] instanceof ShareNetwork.Chunks) {
                    onUpload(player, (ShareNetwork.Chunks) entry[1]);
                }
            } catch (Exception e) {
                WayFarMap.LOG.warn("Team map: could not handle a message from " + player.getCommandSenderName(), e);
            }
        }
        for (Map.Entry<UUID, UploadQueue> upload : uploads.entrySet()) {
            UploadQueue queue = upload.getValue();
            UploadQueue.Part part;
            while ((part = queue.next(now)) != null) {
                submit(upload.getKey(), queue, part);
            }
        }
        if (now - lastFlush >= 1000L) {
            lastFlush = now;
            for (TeamStore store : teams.values()) {
                WRITER.execute(store::flushUploads);
            }
        }
        for (Sync sync : new ArrayList<>(syncs.values())) {
            try {
                sync.step();
            } catch (Exception e) {
                WayFarMap.LOG.warn("Team map: sync failed for " + sync.id, e);
                syncs.remove(sync.id);
            }
        }
        if (now - lastSave >= SAVE_INTERVAL_MS) {
            lastSave = now;
            List<TeamStore> stores = new ArrayList<>(teams.values());
            UploadLimits current = limits;
            WRITER.execute(() -> {
                current.expire(now);
                for (TeamStore store : stores) {
                    store.save();
                    store.unloadIdle(now);
                }
            });
            waypoints.save();
        }
    }

    @SubscribeEvent
    public void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) {
            return;
        }
        UUID id = event.player.getUniqueID();
        finishSync(id);
        mapIds.remove(id);
        capable.remove(id);
        waypointCapable.remove(id);
        uploads.remove(id);
        knownTeams.remove(id);
        toldAlone.remove(id);
    }

    /** Saves everything and forgets the world (server stopping). */
    public void stop() {
        for (Sync sync : new ArrayList<>(syncs.values())) {
            finishSync(sync.id);
        }
        for (TeamStore store : teams.values()) {
            WRITER.execute(store::save);
        }
        // Wait for the writes, so the files are complete even if the server exits right after.
        Future<?> done = WRITER.submit(() -> {});
        try {
            done.get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            WayFarMap.LOG.warn("Team map: saving took too long", e);
        }
        waypoints.stop();
        teams.clear();
        replies = new ConcurrentLinkedQueue<>();
        uploads.clear();
        limits = new UploadLimits();
        syncs.clear();
        mapIds.clear();
        capable.clear();
        waypointCapable.clear();
        knownTeams.clear();
        toldAlone.clear();
        inbox.clear();
        root = null;
    }

    /** Whether this very player object is one of the server's online players now. */
    static boolean isOnline(EntityPlayerMP player) {
        MinecraftServer server = MinecraftServer.getServer();
        return player != null && server != null
            && server.getConfigurationManager() != null
            && server.getConfigurationManager().playerEntityList.contains(player);
    }

    /** The online player with the id, null if none. */
    private static EntityPlayerMP online(UUID id) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) {
            return null;
        }
        for (Object o : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) o;
            if (player.getUniqueID()
                .equals(id)) {
                return player;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- messages

    private void onHello(EntityPlayerMP player, ShareNetwork.Hello hello) {
        capable.add(player.getUniqueID());
        if (hello.protocol >= ShareNetwork.WAYPOINTS_PROTOCOL) {
            waypointCapable.add(player.getUniqueID());
        }
        String team = SuTeams.teamId(player);
        knownTeams.put(player.getUniqueID(), team == null ? "" : team);
        // The client learns its team (for waypoints) and the map it shares: with one it starts uploading the map it
        // already has.
        ShareNetwork.sendTo(new ShareNetwork.Hello(team, mapGroup(player)), player);
        startSync(player);
        sendWaypoints(player, team);
    }

    private void sendWaypoints(EntityPlayerMP player, String team) {
        if (team != null && waypointCapable.contains(player.getUniqueID())) {
            waypoints.sendAll(player, team);
        }
    }

    /** To the online members of a team whose client knows team waypoints, but for one of them. */
    void sendToTeam(String teamId, UUID except, IMessage message) {
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) o;
            UUID id = player.getUniqueID();
            if (!id.equals(except) && waypointCapable.contains(id) && teamId.equals(knownTeams.get(id))) {
                ShareNetwork.sendTo(message, player);
            }
        }
    }

    File teamDirectory(String teamId) {
        if (root == null) {
            root = new File(DimensionManager.getCurrentSaveRootDirectory(), "wayfarmap/teams");
        }
        return new File(root, teamId);
    }

    /** Players last told they have no teammates online, so the empty list isn't sent again and again. */
    private final Set<UUID> toldAlone = new HashSet<>();

    /** Tells every player with the mod where their online teammates are, in any dimension. */
    private void sendTeammates() {
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) o;
            UUID id = player.getUniqueID();
            if (!capable.contains(id)) {
                continue;
            }
            ShareNetwork.Teammates message = new ShareNetwork.Teammates();
            for (EntityPlayerMP mate : SuTeams.onlineTeammates(player)) {
                if (mate == player) {
                    continue;
                }
                ShareNetwork.Teammates.Mate entry = new ShareNetwork.Teammates.Mate();
                entry.id = mate.getUniqueID();
                entry.name = mate.getCommandSenderName();
                entry.dimension = mate.dimension;
                entry.x = mate.posX;
                entry.y = mate.posY;
                entry.z = mate.posZ;
                entry.yaw = mate.rotationYaw;
                message.mates.add(entry);
            }
            if (message.mates.isEmpty()) {
                if (!toldAlone.add(id)) {
                    continue;
                }
            } else {
                toldAlone.remove(id);
            }
            ShareNetwork.sendTo(message, player);
        }
    }

    /** A player who created, joined or left a team gets the new team's map, and uploads theirs to it. */
    private void checkTeams() {
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) o;
            UUID id = player.getUniqueID();
            if (!capable.contains(id)) {
                continue;
            }
            String team = SuTeams.teamId(player);
            String current = team == null ? "" : team;
            String old = knownTeams.get(id);
            if (!current.equals(old)) {
                knownTeams.put(id, current);
                uploads.remove(id);
                finishSync(id);
                if (old != null && !old.isEmpty()) {
                    // What the player shared stays with the player, not with the team left.
                    waypoints.removeOwner(old, id);
                }
                ShareNetwork.sendTo(new ShareNetwork.Hello(team, mapGroup(player)), player);
                startSync(player);
                sendWaypoints(player, team);
            }
        }
    }

    /** The map everyone shares when the server says so ({@link Config#shareMapWithEveryone}). */
    static final String EVERYONE = "everyone";

    /** Whose map the player's goes into: the team's, or everyone's; null to none (no team). Not for waypoints. */
    private static String mapGroup(EntityPlayerMP player) {
        return Config.shareMapWithEveryone ? EVERYONE : SuTeams.teamId(player);
    }

    /** The online players who share the player's map (the player too): the team, or everyone. */
    private static List<EntityPlayerMP> mapSharers(EntityPlayerMP player) {
        if (!Config.shareMapWithEveryone) {
            return SuTeams.onlineTeammates(player);
        }
        List<EntityPlayerMP> all = new ArrayList<>();
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            all.add((EntityPlayerMP) o);
        }
        return all;
    }

    private void onUpload(EntityPlayerMP player, ShareNetwork.Chunks message) {
        UUID id = player.getUniqueID();
        String teamId = mapGroup(player);
        // Chunks just mapped must be in the player's dimension; the map a player already had can be anywhere.
        if (teamId == null || !capable.contains(id) || !DimensionManager.isDimensionRegistered(message.dimension)
            || !message.backfill && message.dimension != player.dimension) {
            return;
        }
        int playerChunkX = (int) Math.floor(player.posX) >> 4, playerChunkZ = (int) Math.floor(player.posZ) >> 4;
        long now = System.currentTimeMillis();
        List<ChunkRecord> valid = new ArrayList<>();
        for (ChunkRecord record : message.records) {
            if (!UploadLimits.inside(record.chunkX, record.chunkZ)) {
                continue;
            }
            if (!message.backfill && (Math.abs(record.chunkX - playerChunkX) > MAX_UPLOAD_DISTANCE
                || Math.abs(record.chunkZ - playerChunkZ) > MAX_UPLOAD_DISTANCE)) {
                continue;
            }
            // The client's time of mapping it (clocks may differ a little; never in the future).
            record.time = record.time <= 0 ? now : Math.min(record.time, now);
            valid.add(record);
        }
        if (valid.isEmpty() || valid.size() != message.records.size()) return;
        UploadQueue queue = uploads.computeIfAbsent(id, key -> new UploadQueue(teamId));
        if (queue.group.equals(teamId)) {
            queue.offer(new UploadQueue.Part(message.dimension, valid, 0));
        }
    }

    private void submit(UUID id, UploadQueue queue, UploadQueue.Part part) {
        TeamStore store = store(queue.group);
        Queue<Runnable> results = replies;
        UploadLimits current = limits;
        WRITER.execute(() -> {
            List<ChunkRecord> accepted = new ArrayList<>();
            Set<StoredRegion> touched = new HashSet<>();
            boolean complete = false;
            try {
                for (ChunkRecord record : part.records) {
                    StoredRegion region = store.put(part.dimension, record, id, current, accepted);
                    if (region == null) return;
                    touched.add(region);
                }
                complete = true;
            } catch (RuntimeException e) {
                WayFarMap.LOG.warn("Team map: upload failed for " + id, e);
            } finally {
                if (!accepted.isEmpty()) {
                    results.add(() -> {
                        EntityPlayerMP sender = online(id);
                        if (sender != null && queue.group.equals(mapGroup(sender))) {
                            broadcast(sender, part.dimension, accepted);
                        }
                    });
                }
                if (complete && part.receipt != 0) {
                    store.awaitSave(touched, ok -> results.add(() -> uploaded(id, queue, part, ok)));
                } else {
                    results.add(() -> queue.finish(part));
                }
            }
        });
    }

    private void uploaded(UUID id, UploadQueue queue, UploadQueue.Part part, boolean saved) {
        queue.finish(part);
    }

    private void broadcast(EntityPlayerMP player, int dimension, List<ChunkRecord> accepted) {
        if (accepted.isEmpty()) {
            return;
        }
        // Teammates get it right away, wherever they are: their client files it under its dimension. The messages
        // are made once for all of them (each is compressed only once).
        List<ShareNetwork.Chunks> parts = null;
        for (EntityPlayerMP mate : mapSharers(player)) {
            if (mate != player && capable.contains(mate.getUniqueID())) {
                if (parts == null) {
                    parts = messages(dimension, accepted);
                }
                for (ShareNetwork.Chunks part : parts) {
                    ShareNetwork.sendTo(part, mate);
                }
            }
        }
    }

    private static List<ShareNetwork.Chunks> messages(int dimension, List<ChunkRecord> records) {
        List<ShareNetwork.Chunks> parts = new ArrayList<>();
        for (int i = 0; i < records.size(); i += ShareNetwork.MAX_RECORDS) {
            parts.add(
                new ShareNetwork.Chunks(
                    dimension,
                    records.subList(i, Math.min(records.size(), i + ShareNetwork.MAX_RECORDS))));
        }
        return parts;
    }

    // ---------------------------------------------------------------- catching up

    private void startSync(EntityPlayerMP player) {
        String teamId = mapGroup(player);
        if (teamId == null) {
            return;
        }
        syncs.put(player.getUniqueID(), new Sync(player, store(teamId)));
    }

    /**
     * Remembers how far the player got, so next time only newer chunks are sent. Dimensions caught up on were kept
     * current by live updates until now; the others keep what they had.
     */
    private void finishSync(UUID id) {
        Sync sync = syncs.remove(id);
        if (sync != null) {
            long now = System.currentTimeMillis();
            for (int dimension : sync.completed) {
                WRITER.execute(() -> sync.store.setLastSync(id, sync.mapId, dimension, now));
            }
        }
    }

    /**
     * Sends a player everything the team got since the player's last sync, in every dimension the team mapped: the
     * player's own dimension first (nearest regions first), then the others, so they can be looked at on the world
     * map without going there.
     */
    private final class Sync {

        final UUID id, mapId;
        final TeamStore store;
        final List<Integer> completed = new ArrayList<>();
        final ArrayDeque<Integer> dimensions = new ArrayDeque<>();
        final ArrayDeque<RegionKey> regions = new ArrayDeque<>();
        final ArrayDeque<ChunkRecord> pending = new ArrayDeque<>();
        int dimension;
        long since, started;
        boolean done, incomplete;
        Future<List<Integer>> listing;
        Future<List<RegionKey>> indexing;
        Future<List<ChunkRecord>> reading;

        Sync(EntityPlayerMP player, TeamStore store) {
            this.id = player.getUniqueID();
            this.mapId = mapIds.get(id);
            this.store = store;
            dimensions.add(player.dimension);
            listing = WRITER.submit(store::dimensions);
        }

        private void nextDimension(EntityPlayerMP player) {
            if (dimensions.isEmpty()) {
                done = true;
                return;
            }
            dimension = dimensions.poll();
            incomplete = false;
            started = System.currentTimeMillis();
            final int rx = (int) Math.floor(player.posX) >> (4 + REGION_SHIFT);
            final int rz = (int) Math.floor(player.posZ) >> (4 + REGION_SHIFT);
            indexing = WRITER.submit(() -> {
                since = store.lastSync(id, mapId, dimension);
                List<RegionKey> keys = store.regionsNewerThan(dimension, since);
                // Nearest first, surface before caves. Only read the result after Future.get().
                Collections.sort(keys, (a, b) -> Integer.compare(
                    Math.max(Math.abs(a.rx - rx), Math.abs(a.rz - rz)) * 2 + (a.layer < 0 ? 0 : 1),
                    Math.max(Math.abs(b.rx - rx), Math.abs(b.rz - rz)) * 2 + (b.layer < 0 ? 0 : 1)));
                return keys;
            });
        }

        private List<ChunkRecord> read(RegionKey key) {
            StoredRegion region = store.peek(key);
            if (region == null) {
                return null;
            }
            List<ChunkRecord> result = new ArrayList<>();
            for (StoredChunk chunk : region.chunks.values()) {
                if (mapId != null && since == 0 || chunk.received > since && !id.equals(chunk.author)) {
                    result.add(chunk.record);
                }
            }
            return result;
        }

        void step() throws Exception {
            if (done) return;
            EntityPlayerMP player = online(id);
            if (player == null || player.playerNetServerHandler == null) {
                syncs.remove(id);
                return;
            }
            if (listing != null) {
                if (!listing.isDone()) return;
                for (int other : listing.get()) {
                    if (other != dimensions.getFirst()) dimensions.add(other);
                }
                listing = null;
                nextDimension(player);
            }
            if (indexing != null) {
                if (!indexing.isDone()) return;
                regions.addAll(indexing.get());
                indexing = null;
            }
            if (reading != null && reading.isDone()) {
                List<ChunkRecord> records = reading.get();
                if (records == null) {
                    incomplete = true;
                } else {
                    pending.addAll(records);
                }
                reading = null;
            }
            if (reading == null && pending.size() < ShareNetwork.MAX_RECORDS * SYNC_MESSAGES_PER_TICK
                && !regions.isEmpty()) {
                RegionKey key = regions.poll();
                reading = WRITER.submit(() -> read(key));
            }
            for (int i = 0; i < SYNC_MESSAGES_PER_TICK && !pending.isEmpty(); i++) {
                List<ChunkRecord> part = new ArrayList<>();
                while (part.size() < ShareNetwork.MAX_RECORDS && !pending.isEmpty()) {
                    part.add(pending.poll());
                }
                ShareNetwork.sendTo(new ShareNetwork.Chunks(dimension, part), player);
            }
            if (reading == null && regions.isEmpty() && pending.isEmpty()) {
                if (!incomplete) {
                    int finished = dimension;
                    long until = started;
                    WRITER.execute(() -> store.setLastSync(id, mapId, finished, until));
                    completed.add(dimension);
                }
                nextDimension(player);
            }
        }
    }

    // ---------------------------------------------------------------- storage

    private TeamStore store(String teamId) {
        TeamStore store = teams.get(teamId);
        if (store == null) {
            store = new TeamStore(teamDirectory(teamId));
            teams.put(teamId, store);
            if (EVERYONE.equals(teamId) && Config.mergeTeamMapsIntoShared) {
                TeamStore target = store;
                WRITER.execute(() -> mergeTeamMaps(target));
            }
        }
        return store;
    }

    /** Lists the team maps already copied into the shared map, one folder name a line. */
    private static final String MERGED_FILE = "merged-teams.txt";

    /**
     * Copies into the shared map the maps teams gathered before it was turned on, each team once (a newer chunk wins,
     * as with uploads), so turning it on loses nothing explored. The team maps are kept as they are.
     */
    private static void mergeTeamMaps(TeamStore shared) {
        File[] teamDirs = shared.dir.getParentFile() == null ? null
            : shared.dir.getParentFile()
                .listFiles(File::isDirectory);
        if (teamDirs == null) {
            return;
        }
        File mergedFile = new File(shared.dir, MERGED_FILE);
        Set<String> merged = new HashSet<>();
        try {
            if (!java.nio.file.Files.notExists(mergedFile.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                for (String line : java.nio.file.Files
                    .readAllLines(mergedFile.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                    if (!line.trim()
                        .isEmpty()) {
                        merged.add(line.trim());
                    }
                }
            }
        } catch (IOException e) {
            WayFarMap.LOG.warn("Team map: could not read " + mergedFile, e);
            return;
        }
        boolean any = false;
        for (File teamDir : teamDirs) {
            String name = teamDir.getName();
            if (name.equals(EVERYONE) || merged.contains(name)) {
                continue;
            }
            long start = System.currentTimeMillis();
            int chunks = shared.mergeFrom(new TeamStore(teamDir));
            if (chunks < 0) {
                continue;
            }
            merged.add(name);
            any = true;
            WayFarMap.LOG.info(
                "Team map: copied team {}'s map into the map shared with everyone ({} chunks, {} ms)",
                name,
                chunks,
                System.currentTimeMillis() - start);
        }
        if (any) {
            try {
                SafeFile.replace(
                    mergedFile,
                    out -> out.write(
                        String.join("\n", merged)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (IOException e) {
                WayFarMap.LOG.warn("Team map: could not save " + mergedFile, e);
            }
        }
    }

    private static final class RegionKey {

        final int dimension, layer, rx, rz;

        RegionKey(int dimension, int layer, int rx, int rz) {
            this.dimension = dimension;
            this.layer = layer;
            this.rx = rx;
            this.rz = rz;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof RegionKey)) {
                return false;
            }
            RegionKey k = (RegionKey) o;
            return k.dimension == dimension && k.layer == layer && k.rx == rx && k.rz == rz;
        }

        @Override
        public int hashCode() {
            return ((dimension * 31 + layer) * 31 + rx) * 31 + rz;
        }

        String layerFolder() {
            return layer < 0 ? "surface" : "cave" + layer;
        }
    }

    /** One team's map on disk, with its regions loaded on demand. */
    private static final class TeamStore {

        final File dir;
        final Map<RegionKey, StoredRegion> loaded = new HashMap<>();
        /** Newest chunk time of every region file, per dimension, read when first needed. */
        final Map<Integer, Map<RegionKey, Long>> index = new HashMap<>();
        NBTTagCompound lastSyncs;
        boolean lastSyncsDirty;

        TeamStore(File dir) {
            this.dir = dir;
        }

        File file(RegionKey key) {
            return new File(
                new File(new File(dir, "dim" + key.dimension), key.layerFolder()),
                "r." + key.rx + "." + key.rz + ".bin");
        }

        /** A repeated packet is complete too, provided the equal or newer version reaches disk. */
        StoredRegion put(int dimension, ChunkRecord record, UUID author, UploadLimits limits, List<ChunkRecord> accepted) {
            RegionKey key = new RegionKey(
                dimension,
                record.layer,
                record.chunkX >> REGION_SHIFT,
                record.chunkZ >> REGION_SHIFT);
            if (!loaded.containsKey(key) && !file(key).isFile()
                && !limits.reserve(author, System.currentTimeMillis())) {
                return null;
            }
            StoredRegion region = region(key);
            if (region == null) {
                return null;
            }
            int index = TeamFiles.index(record);
            StoredChunk existing = region.chunks.get(index);
            if (existing != null && existing.record.time >= record.time) {
                return region;
            }
            long received = System.currentTimeMillis();
            region.chunks.put(index, new StoredChunk(record, author, received));
            region.newest = Math.max(region.newest, received);
            region.dirty = true;
            index(dimension).put(key, region.newest);
            accepted.add(record);
            return region;
        }

        StoredRegion region(RegionKey key) {
            StoredRegion region = loaded.get(key);
            if (region == null) {
                region = TeamFiles.readRegion(file(key));
                if (region == null) {
                    return null;
                }
                loaded.put(key, region);
            }
            region.lastUse = System.currentTimeMillis();
            return region;
        }

        /**
         * Copies another map's chunks into this one where they are newer, region by region, writing each at once
         * rather than keeping them all loaded. They count as received now, so every player gets them on catching up.
         * Returns how many chunks were taken, or -1 if a file could not be read or saved.
         */
        int mergeFrom(TeamStore other) {
            int taken = 0;
            long now = System.currentTimeMillis();
            for (int dimension : other.dimensions()) {
                for (RegionKey key : new ArrayList<>(
                    other.index(dimension)
                        .keySet())) {
                    StoredRegion source = TeamFiles.readRegion(other.file(key));
                    if (source == null) {
                        return -1;
                    }
                    if (source.chunks.isEmpty()) {
                        continue;
                    }
                    boolean wasLoaded = loaded.containsKey(key);
                    StoredRegion target = region(key);
                    if (target == null) {
                        return -1;
                    }
                    boolean changed = false;
                    for (Map.Entry<Integer, StoredChunk> entry : source.chunks.entrySet()) {
                        StoredChunk mine = target.chunks.get(entry.getKey());
                        StoredChunk theirs = entry.getValue();
                        if (mine == null || mine.record.time < theirs.record.time) {
                            target.chunks.put(entry.getKey(), new StoredChunk(theirs.record, theirs.author, now));
                            changed = true;
                            taken++;
                        }
                    }
                    if (!changed) {
                        continue;
                    }
                    target.newest = Math.max(target.newest, now);
                    index(dimension).put(key, target.newest);
                    if (wasLoaded) {
                        target.dirty = true;
                        continue;
                    }
                    try {
                        TeamFiles.writeRegion(file(key), target.newest, new ArrayList<>(target.chunks.values()));
                        loaded.remove(key);
                    } catch (IOException e) {
                        WayFarMap.LOG.warn("Team map: could not save " + file(key), e);
                        target.dirty = true;
                        return -1;
                    }
                }
            }
            return taken;
        }

        /** The region as loaded, or read from its file without loading it; null if unavailable. */
        StoredRegion peek(RegionKey key) {
            StoredRegion region = loaded.get(key);
            return region != null ? region : TeamFiles.readRegion(file(key));
        }

        Map<RegionKey, Long> index(int dimension) {
            Map<RegionKey, Long> regions = index.get(dimension);
            if (regions == null) {
                regions = new HashMap<>();
                File[] layers = new File(dir, "dim" + dimension).listFiles();
                if (layers != null) {
                    for (File layerDir : layers) {
                        String name = layerDir.getName();
                        int layer;
                        if (name.equals("surface")) {
                            layer = -1;
                        } else if (name.startsWith("cave")) {
                            try {
                                layer = Integer.parseInt(name.substring(4));
                            } catch (NumberFormatException e) {
                                continue;
                            }
                        } else {
                            continue;
                        }
                        File[] files = layerDir.listFiles();
                        if (files == null) {
                            continue;
                        }
                        for (File file : files) {
                            String[] parts = file.getName()
                                .split("\\.");
                            if (parts.length != 4 || !parts[0].equals("r") || !parts[3].equals("bin")) {
                                continue;
                            }
                            try {
                                RegionKey key = new RegionKey(
                                    dimension,
                                    layer,
                                    Integer.parseInt(parts[1]),
                                    Integer.parseInt(parts[2]));
                                try {
                                    regions.put(key, TeamFiles.readNewest(file));
                                } catch (IOException e) {
                                    // Keep this key in the index so sync/merge can retry the full read.
                                    WayFarMap.LOG.warn("Team map: could not index " + file, e);
                                    regions.put(key, Long.MAX_VALUE);
                                }
                            } catch (NumberFormatException e) {
                                WayFarMap.LOG.warn("Team map: invalid region file name " + file, e);
                            }
                        }
                    }
                }
                index.put(dimension, regions);
            }
            return regions;
        }

        /** Every dimension the team has a map of. */
        List<Integer> dimensions() {
            List<Integer> result = new ArrayList<>(index.keySet());
            File[] dirs = dir.listFiles(
                file -> file.isDirectory() && file.getName()
                    .matches("dim-?\\d+"));
            if (dirs != null) {
                for (File dimensionDir : dirs) {
                    int id = Integer.parseInt(
                        dimensionDir.getName()
                            .substring(3));
                    if (!result.contains(id)) {
                        result.add(id);
                    }
                }
            }
            return result;
        }

        List<RegionKey> regionsNewerThan(int dimension, long since) {
            List<RegionKey> keys = new ArrayList<>();
            for (Map.Entry<RegionKey, Long> entry : index(dimension).entrySet()) {
                if (since == 0 || entry.getValue() > since) {
                    keys.add(entry.getKey());
                }
            }
            return keys;
        }

        long lastSync(UUID player, UUID mapId, int dimension) {
            NBTTagCompound players = lastSyncs();
            if (players == null) {
                return 0;
            }
            return MapSyncHistory.lastSync(players, player, mapId, dimension);
        }

        void setLastSync(UUID player, UUID mapId, int dimension, long time) {
            NBTTagCompound players = lastSyncs();
            if (players == null) {
                return;
            }
            MapSyncHistory.record(players, player, mapId, dimension, time);
            lastSyncsDirty = true;
        }

        NBTTagCompound lastSyncs() {
            if (lastSyncs == null) {
                File file = new File(dir, "players.dat");
                lastSyncs = TeamFiles.load(file, stream -> {
                    try {
                        return CompressedStreamTools.read(new DataInputStream(stream));
                    } catch (RuntimeException e) {
                        throw new IOException("Could not read team sync data", e);
                    }
                }, NBTTagCompound::new);
            }
            return lastSyncs;
        }

        /** Callbacks reference only the regions of their packet and are retired even on failure. */
        private final List<Runnable> receipts = new ArrayList<>();

        void awaitSave(Set<StoredRegion> touched, java.util.function.Consumer<Boolean> result) {
            receipts.add(() -> result.accept(touched.stream().noneMatch(r -> r.dirty)));
        }

        void flushUploads() {
            if (receipts.isEmpty()) return;
            saveRegions();
            for (Runnable receipt : receipts) receipt.run();
            receipts.clear();
        }

        private void saveRegions() {
            for (Map.Entry<RegionKey, StoredRegion> entry : loaded.entrySet()) {
                StoredRegion region = entry.getValue();
                if (region.dirty) {
                    File file = file(entry.getKey());
                    try {
                        TeamFiles.writeRegion(file, region.newest, region.chunks.values());
                        region.dirty = false;
                    } catch (IOException | RuntimeException e) {
                        WayFarMap.LOG.warn("Team map: could not save " + file, e);
                    }
                }
            }
        }

        /** Always on WRITER, as are all updates, reads and region indexing. */
        void save() {
            if (receipts.isEmpty()) saveRegions();
            else flushUploads();
            if (lastSyncsDirty && lastSyncs != null) {
                try {
                    SafeFile.replace(new File(dir, "players.dat"), stream -> {
                        try (DataOutputStream out = new DataOutputStream(stream)) {
                            CompressedStreamTools.write(lastSyncs, out);
                        }
                    });
                    lastSyncsDirty = false;
                } catch (IOException e) {
                    WayFarMap.LOG.warn("Team map: could not save " + dir, e);
                }
            }
        }

        void unloadIdle(long now) {
            Iterator<StoredRegion> it = loaded.values()
                .iterator();
            while (it.hasNext()) {
                StoredRegion region = it.next();
                if (!region.dirty && now - region.lastUse > IDLE_UNLOAD_MS) {
                    it.remove();
                }
            }
        }
    }
}
