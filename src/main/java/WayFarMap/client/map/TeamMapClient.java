package WayFarMap.client.map;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;

import WayFarMap.Config;
import WayFarMap.WayFarMap;
import WayFarMap.client.TeamMates;
import WayFarMap.client.waypoint.TeamWaypoints;
import WayFarMap.io.SafeFile;
import WayFarMap.share.ChunkRecord;
import WayFarMap.share.ShareNetwork;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.simpleimpl.IMessage;

/**
 * Client side of the team map. Every account keeps its own map; in a ServerUtilities team (on a server with this
 * mod) it is also the team's:
 * <ul>
 * <li>on joining the server the client says hello, and the server answers with the player's team (and again
 * whenever the player creates, joins or leaves one);</li>
 * <li>in a team, the client uploads in the background the whole map it already has (all dimensions and caves),
 * only what it hasn't given this team yet, and from then on every chunk it maps;</li>
 * <li>the server sends what the team mapped meanwhile in every dimension, and teammates' new chunks as they come;
 * chunks of other dimensions go straight into those dimensions' maps, to be looked at from the world map.</li>
 * </ul>
 * Every chunk carries the time it was mapped, so when maps merge the newer chunk wins on both sides.
 * <p>
 * The same channel carries the waypoints teammates share: see {@link TeamWaypoints}.
 */
public final class TeamMapClient {

    public static final TeamMapClient INSTANCE = new TeamMapClient();

    /** Received chunks written into the map per tick (each is 256 pixels). */
    private static final int APPLY_PER_TICK = 48;
    /** More than that per tick while there is time left. */
    private static final long APPLY_NANOS = 2_000_000L;
    /** Chunks waiting to be uploaded at most; the oldest are dropped (they get rescanned anyway). */
    private static final int MAX_OUTGOING = 2048;
    private static final int SENT_MEMORY = 8192;
    /** Old map chunks uploaded per tick: 160 a second, a large map takes minutes but costs little bandwidth. */
    private static final int BACKFILL_PER_TICK = 8;
    /**
     * Chunks uploaded per tick in all (new and old ones): 320 a second, under the server's limit of 400, which would
     * drop the rest.
     */
    private static final int UPLOADS_PER_TICK = ShareNetwork.MAX_UPLOAD_RECORDS;

    private final Queue<IMessage> inbox = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<ChunkRecord> outgoing = new ArrayDeque<>();
    private final ArrayDeque<Object[]> incoming = new ArrayDeque<>();
    /** What each recently uploaded chunk looked like, so unchanged rescans aren't sent again. */
    private final Map<Long, Integer> sent = new LinkedHashMap<Long, Integer>(1024, 0.75f, true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Integer> eldest) {
            return size() > SENT_MEMORY;
        }
    };
    private CompletableFuture<UUID> identity;
    private boolean helloSent;
    private boolean confirmedUploads;
    private UploadWindow<ShareNetwork.Chunks> live = new UploadWindow<>();
    private boolean serverShares;
    /**
     * Whose map this one shares, as the server last said: the player's team, or everyone on the server when the
     * server is set so; empty for none. Team waypoints go by the team itself ({@link #waypointTeam}).
     */
    private String team = "";
    /** The player's team as the server last said, for team waypoints and teammates; empty without one. */
    private String waypointTeam = "";
    private int dimension = Integer.MIN_VALUE;
    private Backfill backfill;

    private TeamMapClient() {}

    /** True while connected to a server that shares team maps, in a team, with sharing on. */
    public boolean isActive() {
        return serverShares && !team.isEmpty() && Config.shareMapWithTeam;
    }

    /** Queued by the message handler for the next tick. */
    public void receive(IMessage message) {
        inbox.add(message);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) {
            // Left the server: start over on the next one.
            if (identity != null || helloSent || serverShares) {
                identity = null;
                live = new UploadWindow<>();
                confirmedUploads = false;
                helloSent = false;
                serverShares = false;
                team = "";
                waypointTeam = "";
                TeamMates.INSTANCE.clear();
                TeamWaypoints.INSTANCE.reset();
                stopBackfill();
                inbox.clear();
                outgoing.clear();
                incoming.clear();
                sent.clear();
            }
            return;
        }
        if (!helloSent) {
            if (identity == null) {
                File folder = MapManager.INSTANCE.getWorldDirectory();
                if (folder == null) return;
                identity = CompletableFuture.supplyAsync(() -> MapIdentity.load(folder));
            }
            if (!identity.isDone()) return;
            ShareNetwork.Hello hello = new ShareNetwork.Hello();
            try {
                hello.mapId = identity.join();
            } catch (RuntimeException e) {
                WayFarMap.LOG.warn("Team map: using a temporary ID", e);
                hello.mapId = UUID.randomUUID();
            }
            helloSent = true;
            ShareNetwork.sendToServer(hello);
        }
        int currentDimension = mc.theWorld.provider.dimensionId;
        if (currentDimension != dimension) {
            dimension = currentDimension;
            outgoing.clear();
            sent.clear();
        }

        IMessage message;
        while ((message = inbox.poll()) != null) {
            if (message instanceof ShareNetwork.Hello) {
                onServerHello((ShareNetwork.Hello) message);
            } else if (message instanceof ShareNetwork.UploadAck && confirmedUploads) {
                long receipt = ((ShareNetwork.UploadAck) message).receipt;
                live.confirm(receipt);
                if (backfill != null) backfill.confirm(receipt);
            } else if (message instanceof ShareNetwork.Teammates) {
                TeamMates.INSTANCE.update(((ShareNetwork.Teammates) message).mates);
            } else if (message instanceof ShareNetwork.Waypoints) {
                TeamWaypoints.INSTANCE.receive((ShareNetwork.Waypoints) message);
            } else if (message instanceof ShareNetwork.Chunks && Config.shareMapWithTeam) {
                ShareNetwork.Chunks chunks = (ShareNetwork.Chunks) message;
                for (ChunkRecord record : chunks.records) {
                    incoming.add(new Object[] { chunks.dimension, record });
                }
            }
        }
        TeamWaypoints.INSTANCE.tick();
        if (backfill == null && isActive()) {
            // Sharing was turned back on, or the world folder is ready now.
            startBackfill();
        } else if (backfill != null && !isActive()) {
            stopBackfill();
        }

        // Teammates' chunks: written as their regions are ready, without waiting for disk reads. By time: a burst
        // (many teammates exploring at once) is worked through quickly without costing frames.
        long applyEnd = System.nanoTime() + APPLY_NANOS;
        int size = incoming.size();
        for (int i = 0; i < size && !incoming.isEmpty() && (i < APPLY_PER_TICK || System.nanoTime() < applyEnd); i++) {
            Object[] next = incoming.peek();
            if (!MapManager.INSTANCE.applySharedChunk((Integer) next[0], (ChunkRecord) next[1])) {
                // Its region is still loading; move it to the back and go on with the others.
                incoming.add(incoming.poll());
                continue;
            }
            incoming.poll();
        }

        if (!isActive()) {
            return;
        }
        int budget = UPLOADS_PER_TICK;
        long now = System.currentTimeMillis();
        ShareNetwork.Chunks retry = live.retry(now);
        if (live.takeFailure()) sent.clear();
        if (retry != null) {
            // The player may have moved or changed dimension since the scan.
            retry.backfill = true;
            ShareNetwork.sendToServer(retry);
            budget -= retry.records.size();
        } else if (!outgoing.isEmpty() && !live.full()) {
            List<ChunkRecord> part = new ArrayList<>();
            while (part.size() < UPLOADS_PER_TICK && !outgoing.isEmpty()) {
                part.add(outgoing.poll());
            }
            ShareNetwork.Chunks upload = new ShareNetwork.Chunks(dimension, part);
            if (confirmedUploads) upload.receipt = live.track(upload, now);
            ShareNetwork.sendToServer(upload);
            budget -= part.size();
        }
        if (backfill != null) {
            backfill.sendSome(Math.min(BACKFILL_PER_TICK, budget), now, ShareNetwork::sendToServer);
        }
    }

    private void onServerHello(ShareNetwork.Hello hello) {
        if (!serverShares) {
            WayFarMap.LOG.info("This server shares the map between team members");
        }
        serverShares = true;
        confirmedUploads = hello.protocol >= ShareNetwork.RECEIPTS_PROTOCOL;
        TeamWaypoints.INSTANCE.onTeam(hello.protocol >= ShareNetwork.WAYPOINTS_PROTOCOL, hello.team);
        if (!hello.team.equals(waypointTeam)) {
            waypointTeam = hello.team;
            TeamMates.INSTANCE.clear();
        }
        // An older server says only the team: the map goes with it.
        String mapGroup = hello.mapGroup != null ? hello.mapGroup : hello.team;
        if (!mapGroup.equals(team)) {
            team = mapGroup;
            WayFarMap.LOG.info(
                team.isEmpty() ? "Team map: not in a team"
                    : team.equals("everyone") ? "Team map: this server shares the map with every player"
                        : "Team map: in team " + team);
            stopBackfill();
            live = new UploadWindow<>();
            outgoing.clear();
            sent.clear();
        }
    }

    private void startBackfill() {
        File worldDirectory = MapManager.INSTANCE.getWorldDirectory();
        if (worldDirectory == null) {
            return;
        }
        // What was mapped so far may still be only in memory: saved first, and the upload reads the files after.
        long started = System.currentTimeMillis();
        backfill = new Backfill(worldDirectory, team, MapManager.INSTANCE.saveAll(), confirmedUploads, started);
        Thread thread = new Thread(backfill, "WayFarMap team map upload");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void stopBackfill() {
        if (backfill != null) {
            backfill.cancelled = true;
            backfill = null;
        }
    }

    /** Called by the map right after it scanned a chunk: queues it for the teammates if it changed. */
    void onChunkScanned(MapDimension map, MapDimension biomeMap, int layer, int chunkX, int chunkZ) {
        if (!isActive() || map.dimensionId != dimension) {
            return;
        }
        int rx = chunkX >> (MapRegion.SHIFT - 4), rz = chunkZ >> (MapRegion.SHIFT - 4);
        MapRegion region = map.getLoadedRegion(rx, rz);
        if (region == null) {
            return;
        }
        MapRegion biomeRegion = layer < 0 && biomeMap != null ? biomeMap.getLoadedRegion(rx, rz) : null;
        ChunkRecord record = toRecord(
            region,
            biomeRegion,
            biomeRegion != null ? biomeMap.biomePalette() : null,
            layer,
            chunkX,
            chunkZ);
        if (record == null) {
            return;
        }
        record.time = System.currentTimeMillis();
        long key = uploadKey(chunkX, chunkZ, layer);
        int hash = record.contentHash();
        Integer previous = sent.get(key);
        if (previous != null && previous == hash) {
            return;
        }
        sent.put(key, hash);
        if (outgoing.size() >= MAX_OUTGOING) {
            outgoing.poll();
        }
        outgoing.add(record);
    }

    /** The surface and 16 cave layers need five bits, including layer 15 next to the low bit of Z. */
    static long uploadKey(int chunkX, int chunkZ, int layer) {
        return ((long) chunkX << 36) | ((chunkZ & 0xFFFFFFFL) << 5) | (layer + 1);
    }

    /** The chunk of a region as a record (time not set), or null if nothing of it is explored. */
    static ChunkRecord toRecord(MapRegion region, MapRegion biomeRegion, BiomePalette palette, int layer, int chunkX,
        int chunkZ) {
        ChunkRecord record = new ChunkRecord();
        record.chunkX = chunkX;
        record.chunkZ = chunkZ;
        record.layer = layer;
        if (biomeRegion != null) {
            record.biomes = new byte[ChunkRecord.AREA];
        }
        int baseX = (chunkX * 16) & (MapRegion.SIZE - 1);
        int baseZ = (chunkZ * 16) & (MapRegion.SIZE - 1);
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int i = lz * 16 + lx;
                record.colors[i] = region.getPixel(baseX + lx, baseZ + lz);
                if (layer < 0) {
                    record.extra[i] = (byte) region.getExtra(baseX + lx, baseZ + lz);
                }
                if (biomeRegion != null) {
                    // Sent as the biome's id + 1, which teammates read whatever their palettes; a biome with an id
                    // above 254 can't be told that way, and goes as unknown.
                    int id = palette == null ? -1 : palette.biomeId(biomeRegion.getExtra(baseX + lx, baseZ + lz));
                    record.biomes[i] = (byte) (id >= 0 && id < 255 ? id + 1 : 0);
                }
            }
        }
        return record.hasPixels() ? record : null;
    }

    /**
     * Uploads the map the account already has to its team: reads the saved regions of every dimension and cave
     * layer on a background thread and hands the chunks newer than what this team already got from us to the
     * game thread, which sends a few per tick. What was sent is remembered per team in {@code team-<id>.dat}.
     */
    static final class Backfill implements Runnable {

        private final File worldDirectory;
        private final File progressFile;
        private final List<Future<?>> saves;
        private final BlockingQueue<Object[]> ready = new ArrayBlockingQueue<>(256);
        volatile boolean cancelled;

        private final boolean confirmed;
        private final long started;
        private final UploadWindow<ShareNetwork.Chunks> pending = new UploadWindow<>();
        private boolean savesFailed;
        private volatile boolean skipLayer;

        Backfill(File worldDirectory, String team, List<Future<?>> saves, boolean confirmed, long started) {
            this.worldDirectory = worldDirectory;
            this.confirmed = confirmed;
            this.started = started;
            // Do not trust v2 cursors on a confirming server. They may include packets that were dropped.
            String suffix = confirmed ? ".v3.dat" : ".v2.dat";
            this.progressFile = new File(worldDirectory, "team-" + team.replaceAll("[^a-zA-Z0-9_-]", "_") + suffix);
            this.saves = saves;
        }

        @Override
        public void run() {
            if (!MapFolders.unlinkedLayer(worldDirectory, progressFile)) {
                WayFarMap.LOG.warn("Team map: refusing linked account or cursor {}", progressFile);
                return;
            }
            // Only read the map once everything mapped so far is on disk; what is mapped from now on is uploaded
            // as it is mapped, so marking a layer as sent "up to when we started reading it" loses nothing.
            for (Future<?> save : saves) {
                try {
                    save.get();
                } catch (InterruptedException e) {
                    Thread.currentThread()
                        .interrupt();
                    cancelled = true;
                    return;
                } catch (Exception e) {
                    savesFailed = true;
                    WayFarMap.LOG.warn("Team map: save failed, leaving upload cursors unchanged", e);
                }
            }
            WayFarMap.LOG.info("Team map: uploading the existing map from {}", worldDirectory);
            Properties progress = new Properties();
            if (progressFile.isFile()) {
                try (InputStream in = new FileInputStream(progressFile)) {
                    progress.load(in);
                } catch (IOException | IllegalArgumentException e) {
                    savesFailed = true;
                    WayFarMap.LOG.warn("Team map: could not read " + progressFile, e);
                }
            }
            File[] dimensions = worldDirectory.listFiles(
                file -> Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.getName()
                    .matches("dim-?\\d+"));
            if (dimensions == null) {
                return;
            }
            int total = 0;
            for (File dimensionDir : dimensions) {
                int dimensionId;
                try {
                    dimensionId = Integer.parseInt(
                        dimensionDir.getName()
                            .substring(3));
                } catch (NumberFormatException e) {
                    WayFarMap.LOG.warn("Team map: skipping invalid dimension " + dimensionDir, e);
                    continue;
                }
                // The surface (with its biomes), then every cave layer.
                total += upload(progress, dimensionId, -1, dimensionDir, new File(dimensionDir, "biomes"));
                for (int layer = 0; layer < 16; layer++) {
                    File caveDir = new File(new File(dimensionDir, "caves"), String.valueOf(layer));
                    if (caveDir.isDirectory()) {
                        total += upload(progress, dimensionId, layer, caveDir, null);
                    }
                }
                if (cancelled) {
                    return;
                }
            }
            WayFarMap.LOG.info("Team map: existing map uploaded ({} chunks)", total);
        }

        /** Uploads one layer of one dimension; returns the number of chunks queued. */
        private int upload(Properties progress, int dimensionId, int layer, File dir, File biomeDir) {
            String key = "dim" + dimensionId + (layer < 0 ? ".surface" : ".cave" + layer);
            long since = parseLong(progress.getProperty(key));
            boolean complete = !savesFailed;
            if (!MapFolders.unlinkedLayer(worldDirectory, dir)) return 0;
            File[] files = dir.listFiles(
                (folder, name) -> name.startsWith("r.") && (name.endsWith(".png") || name.endsWith(".png.pending")));
            if (files == null) {
                return 0;
            }
            // The first publication may have no PNG yet. A replacement may still have the old PNG's timestamp.
            Set<File> recovering = new HashSet<>();
            for (File file : files) {
                if (file.getName()
                    .endsWith(".pending")) {
                    String name = file.getName();
                    recovering.add(new File(dir, name.substring(0, name.length() - ".pending".length())));
                }
            }
            int count = 0;
            files: for (File file : files) {
                if (skipLayer) break;
                if (cancelled) {
                    return count;
                }
                if (file.getName()
                    .endsWith(".pending")) {
                    String name = file.getName();
                    file = new File(dir, name.substring(0, name.length() - ".pending".length()));
                } else {
                    if (recovering.contains(file)) continue;
                    long modified = file.lastModified();
                    if (modified > 0 && modified <= since) continue;
                }
                String[] parts = file.getName()
                    .split("\\.");
                int rx, rz;
                try {
                    rx = Integer.parseInt(parts[1]);
                    rz = Integer.parseInt(parts[2]);
                } catch (Exception e) {
                    continue;
                }
                MapRegion region, biomeRegion = null;
                try {
                    region = MapRegion.readForUpload(file, rx, rz, false);
                } catch (IOException e) {
                    if (SafeFile.failure(e) != SafeFile.State.DAMAGED) complete = false;
                    WayFarMap.LOG.warn("Team map: cannot read " + file, e);
                    continue;
                }
                File biomeFile = biomeDir != null ? MapRegion.getFile(biomeDir, rx, rz) : null;
                if (biomeFile != null) {
                    try {
                        if (Files.isSymbolicLink(biomeDir.toPath()))
                            throw new IOException("Linked biome folder " + biomeDir);
                        biomeRegion = MapRegion.readForUpload(biomeFile, rx, rz, true);
                    } catch (IOException e) {
                        WayFarMap.LOG.warn("Team map: cannot read " + biomeFile, e);
                        // A damaged optional layer must not hide good terrain. Retry temporary failures in full.
                        if (SafeFile.failure(e) != SafeFile.State.DAMAGED) {
                            complete = false;
                            continue;
                        }
                    }
                }
                for (int cz = 0; cz < MapRegion.CHUNKS; cz++) {
                    for (int cx = 0; cx < MapRegion.CHUNKS; cx++) {
                        if (skipLayer) break files;
                        long time = region.getChunkTime(cx, cz);
                        // Chunks we got from a team are not ours to upload again.
                        if (time <= since || region.isFromTeammate(cx, cz)) {
                            continue;
                        }
                        ChunkRecord record = toRecord(
                            region,
                            biomeRegion,
                            biomeRegion != null ? BiomePalette.of(biomeDir) : null,
                            layer,
                            rx * MapRegion.CHUNKS + cx,
                            rz * MapRegion.CHUNKS + cz);
                        if (record == null) {
                            continue;
                        }
                        record.time = time;
                        try {
                            while (!ready.offer(new Object[] { dimensionId, record }, 1, TimeUnit.SECONDS)) {
                                if (skipLayer) break files;
                                if (cancelled) {
                                    return count;
                                }
                            }
                        } catch (InterruptedException e) {
                            cancelled = true;
                            Thread.currentThread()
                                .interrupt();
                            return count;
                        }
                        count++;
                    }
                }
            }
            // Poll both queues under the same lock as the handoff in sendSome.
            while (!drained()) {
                if (cancelled) {
                    return count;
                }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    cancelled = true;
                    Thread.currentThread()
                        .interrupt();
                    return count;
                }
            }
            if (takeFailure()) {
                complete = false;
                WayFarMap.LOG.warn("Team map: missing confirmations for {}, retrying next session", key);
            }
            if (complete && !cancelled) {
                progress.setProperty(key, String.valueOf(started));
                try {
                    SafeFile.replace(progressFile, out -> progress.store(out, "WayFarMap: map uploaded per layer"));
                } catch (IOException e) {
                    WayFarMap.LOG.warn("Team map: could not save " + progressFile, e);
                }
            }
            return count;
        }

        private static long parseLong(String value) {
            try {
                return value == null ? 0 : Long.parseLong(value);
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        private synchronized boolean drained() {
            // An offer may have unblocked just after sendSome discarded the layer.
            if (skipLayer) ready.clear();
            return ready.isEmpty() && pending.empty();
        }

        private synchronized boolean takeFailure() {
            skipLayer = false;
            return pending.takeFailure();
        }

        synchronized void confirm(long receipt) {
            pending.confirm(receipt);
        }

        /** Game thread: sends a few of the prepared chunks, one dimension per message. */
        synchronized void sendSome(int max, long now, Consumer<ShareNetwork.Chunks> send) {
            if (max <= 0) return;
            if (skipLayer || pending.abandonUnanswered(now)) {
                skipLayer = true;
                ready.clear();
                return;
            }
            ShareNetwork.Chunks retry = pending.retry(now);
            if (retry != null) {
                send.accept(retry);
                return;
            }
            if (pending.full()) return;
            List<ChunkRecord> part = new ArrayList<>();
            int dimensionId = 0;
            while (part.size() < max) {
                Object[] next = ready.peek();
                if (next == null || !part.isEmpty() && (Integer) next[0] != dimensionId) {
                    break;
                }
                ready.poll();
                dimensionId = (Integer) next[0];
                part.add((ChunkRecord) next[1]);
            }
            if (!part.isEmpty()) {
                ShareNetwork.Chunks upload = new ShareNetwork.Chunks(dimensionId, part, true);
                if (confirmed) upload.receipt = pending.track(upload, now);
                send.accept(upload);
            }
        }
    }
}
