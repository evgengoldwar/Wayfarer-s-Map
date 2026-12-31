package WayFarMap.client.map;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.WayFarMap;
import WayFarMap.client.map.iso.IsoLog;
import WayFarMap.client.map.iso.IsoMap;

/** Decides which loaded chunks to scan into one map, starting with nearby and unexplored chunks. */
final class ScanTracker {

    private final MapManager manager;

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    /** A chunk whose blocks changed is scanned again at most this often (ticks). */
    private static final int CHANGED_RESCAN_TICKS = 40;
    /** The same right around the player, where building shows at once. */
    private static final int NEAR_CHANGED_RESCAN_TICKS = 10;
    /** Ticks before the scan queue is built again once it ran empty. */
    private static final int QUEUE_REBUILD_TICKS = 2;
    /** Time per tick for scanning chunks into one map (besides the number of chunks in the settings). */
    private static final long SCAN_BUDGET_NANOS = 3_000_000L;
    /**
     * Ticks a new chunk's surface (heights and top blocks) must stay unchanged, with its 8 neighbours loaded, before
     * it is first mapped: its decoration (snow, ice, trees) has arrived. Only changes of the surface count: the game
     * marks chunks changed for light and water too, which kept many waiting until the timeout. Picked by replaying a
     * flight's log (MARK / CHANGE / NEIGHBOURS lines) under other settings: against 10 ticks of no mark at all, chunks
     * show 18% sooner on average and half as late at the 90th percentile, with no more snow or ice arriving late.
     */
    private static final int SETTLE_QUIET_TICKS = 20;
    /** A new chunk is mapped after this long anyway (a neighbour not sent, flowing water that never settles). */
    private static final int SETTLE_MAX_TICKS = 100;
    /**
     * The same at the edge of the view distance, whose outer neighbours come only when the player gets closer: they
     * waited the whole 5 s. Replaying two flights' logs, 2 s brings the 90th percentile of the time to the map from
     * 5 s to 2 s on a straight flight, with about the same snow and ice arriving after the first scan (6 chunks more
     * of 8516).
     */
    private static final int SETTLE_EDGE_MAX_TICKS = 40;

    /**
     * What the chunk looks like from above, as one number (heights and top blocks), for the log: a scan or a
     * "changed" mark with the same signature can't change the map.
     */
    static long surfaceSignature(Chunk chunk) {
        long hash = 1125899906842597L;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = chunk.getHeightValue(x, z);
                hash = hash * 31 + y;
                if (y > 0) {
                    hash = hash * 31 + Block.getIdFromBlock(chunk.getBlock(x, y - 1, z));
                    hash = hash * 31 + chunk.getBlockMetadata(x, y - 1, z);
                }
            }
        }
        return hash == 0 ? 1 : hash;
    }

    private final Map<Long, Integer> lastScanTick = new HashMap<>();
    /**
     * New chunks not mapped yet: {tick first seen, tick of the last change seen}. A chunk is sent before the
     * server decorated it (trees, snow, ores come as the chunks around it are made): it is mapped only once it
     * is whole, so the map shows it finished at once instead of bare first.
     */
    private final Map<Long, int[]> settling = new HashMap<>();
    /**
     * Chunks last scanned without all 8 neighbours loaded (mostly at the edge of the view, mapped by timeout):
     * their decoration (snow over half the chunk, trees) comes only once the neighbours are made, as the player
     * gets closer, often seconds after. Their changes are picked up as quickly as those next to the player.
     */
    private final Set<Long> alreadySettled = new HashSet<>();
    private final Set<Long> pendingChanges = new HashSet<>();
    private final Set<Long> incomplete = new HashSet<>();
    private final ArrayDeque<Long> queue = new ArrayDeque<>();
    private int nextQueueBuild;
    /** Chunk the player was in when the queue was built. */
    private long queuedAround = Long.MIN_VALUE;
    /** Whether this tracker maps the surface: it owns the chunks' changed marks (the cave one leaves them). */
    private final boolean surface;

    ScanTracker(MapManager manager, boolean surface) {
        this.manager = manager;
        this.surface = surface;
    }

    /** Forgets that a chunk was scanned (it is scanned again as a new one); the tick of its last scan, or -1. */
    int forget(int chunkX, int chunkZ) {
        alreadySettled.remove(chunkKey(chunkX, chunkZ));
        pendingChanges.remove(chunkKey(chunkX, chunkZ));
        incomplete.remove(chunkKey(chunkX, chunkZ));
        Integer last = lastScanTick.remove(chunkKey(chunkX, chunkZ));
        return last == null ? -1 : last;
    }

    /** Builds the queue again on the next tick (chunks were forgotten and are to be mapped at once). */
    void requeue() {
        queuedAround = Long.MIN_VALUE;
    }

    void reset() {
        alreadySettled.clear();
        clearScans();
    }

    void changeLayer() {
        alreadySettled.addAll(lastScanTick.keySet());
        clearScans();
    }

    private void clearScans() {
        lastScanTick.clear();
        pendingChanges.clear();
        incomplete.clear();
        settling.clear();
        queue.clear();
        nextQueueBuild = 0;
        queuedAround = Long.MIN_VALUE;
    }

    /**
     * Whether a chunk never mapped is finished: all eight chunks around it are there (so the server decorated
     * it) and its blocks stayed unchanged for a moment (the decoration arrived); or it waited long enough.
     */
    private boolean settled(WorldClient world, Chunk chunk, long key) {
        int tick = manager.scanTick();
        int[] state = settling.get(key);
        if (state == null) {
            // First seen, last change of the surface, neighbours all loaded once (for the log), the surface then,
            // the 3D map told it is ready.
            state = new int[] { tick, tick, 0, signatureBits(chunk), 0 };
            settling.put(key, state);
            if (surface) {
                manager.consumeChange(chunk);
                IsoLog.seen(chunk.xPosition, chunk.zPosition, allAroundReady(world, chunk));
                tell3dIfReady(world, chunk, state);
            }
            if (FlatLog.on()) {
                FlatLog.seen(
                    chunk.xPosition,
                    chunk.zPosition,
                    missingNeighbours(world, chunk),
                    where(chunk),
                    surfaceSignature(chunk));
                if (surface) {
                    FlatLog.arrived(chunk.xPosition, chunk.zPosition, ArrivalCheck.take(world, chunk));
                    FlatLog.look(world, chunk, "seen");
                }
            }
            return false;
        }
        if (surface) {
            tell3dIfReady(world, chunk, state);
        }
        if (surface && state[2] == 0 && FlatLog.on() && allAroundReady(world, chunk)) {
            state[2] = 1;
            FlatLog.neighboursReady(chunk.xPosition, chunk.zPosition);
        }
        if (tick - state[0] >= (atEdge(chunk) ? SETTLE_EDGE_MAX_TICKS : SETTLE_MAX_TICKS)) {
            if (surface && IsoLog.enabled()) {
                IsoLog.settled(
                    chunk.xPosition,
                    chunk.zPosition,
                    "timeout(neighboursReady=" + allAroundReady(world, chunk)
                        + ", quietTicks="
                        + (tick - state[1])
                        + ")",
                    tick - state[0]);
            }
            if (FlatLog.on()) {
                FlatLog.settled(
                    chunk.xPosition,
                    chunk.zPosition,
                    true,
                    tick - state[1],
                    missingNeighbours(world, chunk),
                    where(chunk),
                    atEdge(chunk),
                    tick - state[0]);
            }
            return true;
        }
        if (surface && chunk.isModified) {
            manager.consumeChange(chunk);
            long signature = surfaceSignature(chunk);
            if (signatureBits(signature) != state[3]) {
                // The surface changed: its decoration is still arriving.
                state[3] = signatureBits(signature);
                state[1] = tick;
            }
            if (FlatLog.on()) {
                FlatLog.marked(chunk.xPosition, chunk.zPosition, signature);
                FlatLog.look(world, chunk, "waiting");
            }
        }
        if (tick - state[1] < SETTLE_QUIET_TICKS) {
            return false;
        }
        if (!allAroundReady(world, chunk)) {
            return false;
        }
        if (surface) {
            IsoLog.settled(chunk.xPosition, chunk.zPosition, "quiet+neighbours", tick - state[0]);
        }
        if (FlatLog.on()) {
            FlatLog.settled(
                chunk.xPosition,
                chunk.zPosition,
                false,
                tick - state[1],
                "",
                where(chunk),
                atEdge(chunk),
                tick - state[0]);
        }
        return true;
    }

    /**
     * The 3D map copies a new chunk as soon as the 8 around it are loaded, without waiting for it to settle (a
     * second or two): it copies it again once it is scanned settled, which costs nothing if it stayed the same.
     */
    private void tell3dIfReady(WorldClient world, Chunk chunk, int[] state) {
        if (state[4] == 0 && allAroundReady(world, chunk)) {
            state[4] = 1;
            IsoMap.INSTANCE.onChunkReady(world, chunk);
        }
    }

    /** The neighbours not loaded (for the log): "+x-z,-x" style, empty if all are. */
    private String missingNeighbours(WorldClient world, Chunk chunk) {
        StringBuilder missing = new StringBuilder();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx != 0 || dz != 0)
                    && !ChunkScanner.isChunkReady(world, chunk.xPosition + dx, chunk.zPosition + dz)) {
                    if (missing.length() > 0) {
                        missing.append(',');
                    }
                    missing.append(dx < 0 ? "-x" : dx > 0 ? "+x" : "")
                        .append(dz < 0 ? "-z" : dz > 0 ? "+z" : "");
                }
            }
        }
        return missing.toString();
    }

    /** Chunks from the player (the larger of x and z), for the log. */
    private int distance(Chunk chunk) {
        EntityPlayer player = Minecraft.getMinecraft().thePlayer;
        if (player == null) {
            return -1;
        }
        return Math.max(
            Math.abs(chunk.xPosition - (MathHelper.floor_double(player.posX) >> 4)),
            Math.abs(chunk.zPosition - (MathHelper.floor_double(player.posZ) >> 4)));
    }

    /** At the edge of the area the server sends: the chunks past it come only when the player gets closer. */
    private boolean atEdge(Chunk chunk) {
        return distance(chunk) >= Minecraft.getMinecraft().gameSettings.renderDistanceChunks;
    }

    private String where(Chunk chunk) {
        return "distance=" + distance(chunk)
            + "/"
            + Minecraft.getMinecraft().gameSettings.renderDistanceChunks
            + (atEdge(chunk) ? " (edge)" : "");
    }

    private int signatureBits(Chunk chunk) {
        return signatureBits(surfaceSignature(chunk));
    }

    private int signatureBits(long signature) {
        return (int) (signature ^ signature >>> 32);
    }

    private boolean allAroundReady(WorldClient world, Chunk chunk) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx != 0 || dz != 0)
                    && !ChunkScanner.isChunkReady(world, chunk.xPosition + dx, chunk.zPosition + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Maps a chunk now if it never was, or changed since (it is about to be let go by the game). */
    void scanIfStale(WorldClient world, Chunk chunk, MapDimension map, MapDimension biomeMap) {
        long key = chunkKey(chunk.xPosition, chunk.zPosition);
        boolean scanned = lastScanTick.containsKey(key);
        if (scanned && !chunk.isModified || chunk.isEmpty()) {
            return;
        }
        int rx = chunk.xPosition >> (MapRegion.SHIFT - 4), rz = chunk.zPosition >> (MapRegion.SHIFT - 4);
        // Only if its regions are in memory: waiting for the disk here would freeze the game.
        if (!map.prepareRegion(rx, rz) | (biomeMap != null && !biomeMap.prepareRegion(rx, rz))) {
            FlatLog.unloadScan(
                chunk.xPosition,
                chunk.zPosition,
                "SKIPPED region not in memory (being read), never scanned=" + !scanned);
            IsoLog.log(
                "UNLOAD_SCAN_SKIPPED " + chunk.xPosition
                    + ","
                    + chunk.zPosition
                    + " flat region not in memory, never scanned="
                    + !scanned);
            return;
        }
        FlatLog.unloadScan(chunk.xPosition, chunk.zPosition, scanned ? "scanned (changed)" : "scanned (never was)");
        unloading = true;
        try {
            scanChunk(world, chunk, map, -1, biomeMap, rx, rz, scanned);
        } finally {
            unloading = false;
        }
        lastScanTick.put(key, manager.scanTick());
        settling.remove(key);
    }

    /** While a chunk let go by the game is scanned (for the log). */
    private boolean unloading;

    /**
     * Maps a chunk of {@code /wf chunkload} now (its surface and biomes; not queued for the 3D map, the loading
     * does that itself). False if its regions are still being read: tried again next tick.
     */
    boolean scanForLoad(WorldClient world, Chunk chunk, MapDimension map, MapDimension biomeMap, boolean with3d) {
        int rx = chunk.xPosition >> (MapRegion.SHIFT - 4), rz = chunk.zPosition >> (MapRegion.SHIFT - 4);
        boolean surfaceReady = map.prepareRegion(rx, rz);
        boolean biomesReady = biomeMap == null || biomeMap.prepareRegion(rx, rz);
        if (!surfaceReady || !biomesReady) {
            FlatLog.deferred(chunk.xPosition, chunk.zPosition, map.label() + " (chunkload)", surfaceReady, biomesReady);
            return false;
        }
        scanChunk(world, chunk, map, -1, biomeMap, rx, rz, false, false);
        FlatLog.log("CHUNKLOAD_SCAN " + chunk.xPosition + "," + chunk.zPosition + (with3d ? " 3D" : " 2D"));
        return true;
    }

    boolean scanCaveForLoad(WorldClient world, Chunk chunk, MapDimension map, int caveLayer) {
        int rx = chunk.xPosition >> (MapRegion.SHIFT - 4), rz = chunk.zPosition >> (MapRegion.SHIFT - 4);
        if (!map.prepareRegion(rx, rz)) {
            FlatLog.deferred(chunk.xPosition, chunk.zPosition, map.label() + " (chunkload)", false, true);
            return false;
        }
        scanChunk(world, chunk, map, caveLayer, null, rx, rz, false, false);
        return true;
    }

    private void scanChunk(WorldClient world, Chunk chunk, MapDimension map, int caveLayer, MapDimension biomeMap,
        int rx, int rz, boolean changed) {
        scanChunk(world, chunk, map, caveLayer, biomeMap, rx, rz, changed, true);
    }

    /**
     * @param changed scanned before, and its blocks changed since
     * @param for3d   the 3D map is told (it copies the chunk's blocks soon)
     */
    private void scanChunk(WorldClient world, Chunk chunk, MapDimension map, int caveLayer, MapDimension biomeMap,
        int rx, int rz, boolean changed, boolean for3d) {
        int cx = chunk.xPosition, cz = chunk.zPosition;
        try {
            // The game marks a chunk changed when its blocks or light change (the client never saves chunks,
            // so the mark is free to use): changes from now on bring the chunk up again.
            boolean modified = chunk.isModified;
            if (caveLayer < 0) {
                manager.consumeChange(chunk);
            }
            MapRegion before = map.getLoadedRegion(rx, rz);
            int changesBefore = before == null ? -1 : before.getChanges();
            long onMapSince = before == null ? 0
                : before.getChunkTime(cx & (MapRegion.CHUNKS - 1), cz & (MapRegion.CHUNKS - 1));
            ArrivalCheck.Snapshot arrived = caveLayer < 0 ? FlatLog.takeArrival(cx, cz) : null;
            int[] arrival = null;
            if (arrived != null) {
                arrival = new int[8];
                ArrivalCheck.compare(chunk, arrived, world.provider.hasNoSky, arrival);
            }
            long scanStart = System.nanoTime();
            ChunkScanner.scan(world, chunk, map, caveLayer, biomeMap);
            if (caveLayer >= 0 && caveLayer == manager.getActiveCaveLayer()) {
                pendingChanges.remove(chunkKey(cx, cz));
            }
            if (caveLayer < 0 && for3d) {
                IsoLog.scanned(cx, cz, changed, changed && modified, modified, System.nanoTime() - scanStart);
                // The 3D map keeps the surface's blocks.
                // Copied again soon only if its blocks really changed: a chunk scanned again on schedule is
                // copied again rarely, instead of taking the time of new chunks.
                IsoMap.INSTANCE.onChunkScanned(world, chunk, changed && modified);
            }
            MapRegion scanned = map.getLoadedRegion(rx, rz);
            if (FlatLog.on()) {
                String why = !for3d ? "chunkload"
                    : unloading ? (changed ? "unloading(changed)" : "unloading(never scanned)")
                        : !changed ? "new" : modified ? "changed" : "rescan";
                FlatLog.scanned(
                    cx,
                    cz,
                    caveLayer,
                    why,
                    System.nanoTime() - scanStart,
                    scanned == null ? 0 : scanned.getChanges() - Math.max(0, changesBefore),
                    before == null,
                    map.label(),
                    caveLayer < 0 ? surfaceSignature(chunk) : 0,
                    onMapSince);
                if (arrival != null) {
                    FlatLog.arrival(cx, cz, arrival, System.nanoTime() - arrived.at, why);
                }
                if (caveLayer < 0) {
                    FlatLog.look(world, chunk, "scan:" + why);
                }
            }
            // The time says when the chunk last looked like this: kept if nothing changed, so a region scanned
            // again and again isn't saved again each time (and teammates' newer versions still win).
            boolean same = scanned != null && scanned == before
                && scanned.getChanges() == changesBefore
                && scanned.getChunkTime(cx & (MapRegion.CHUNKS - 1), cz & (MapRegion.CHUNKS - 1)) != 0;
            if (scanned != null && !same) {
                scanned
                    .setChunkTime(cx & (MapRegion.CHUNKS - 1), cz & (MapRegion.CHUNKS - 1), System.currentTimeMillis());
            }
            TeamMapClient.INSTANCE.onChunkScanned(map, biomeMap, caveLayer, cx, cz);
        } catch (Exception e) {
            WayFarMap.LOG.warn("Failed to map chunk " + cx + ", " + cz, e);
        }
    }

    /** @param caveLayer layer to scan, or -1 for the surface */
    void scan(Minecraft mc, WorldClient world, EntityPlayer player, MapDimension map, int caveLayer,
        MapDimension biomeMap, int budget) {
        int tick = manager.scanTick();
        long around = chunkKey(MathHelper.floor_double(player.posX) >> 4, MathHelper.floor_double(player.posZ) >> 4);
        // Built again when the player moved to another chunk too: flying fast, the new chunks ahead come first
        // instead of waiting for the old queue to be worked through.
        if (queue.isEmpty() && tick >= nextQueueBuild || around != queuedAround) {
            queue.clear();
            buildQueue(mc, world, player);
            nextQueueBuild = tick + QUEUE_REBUILD_TICKS;
            queuedAround = around;
        }
        long tickStart = System.nanoTime();
        long end = tickStart + SCAN_BUDGET_NANOS;
        int budgetGiven = budget, deferredCount = 0;
        boolean first = true;
        while (budget > 0 && !queue.isEmpty() && (first || System.nanoTime() < end)) {
            first = false;
            long key = queue.poll();
            int cx = (int) (key >> 32);
            int cz = (int) key;
            if (!ChunkScanner.isChunkReady(world, cx, cz)) {
                continue;
            }
            // Reading a region from disk takes tens of milliseconds: it is done in the background, and the
            // chunk is scanned on a later tick instead of freezing the game (both reads start right away).
            int rx = cx >> (MapRegion.SHIFT - 4), rz = cz >> (MapRegion.SHIFT - 4);
            boolean surfaceReady = map.prepareRegion(rx, rz);
            boolean biomesReady = biomeMap == null || biomeMap.prepareRegion(rx, rz);
            if (!surfaceReady || !biomesReady) {
                if (surface) {
                    IsoLog.scanDeferred(cx, cz);
                }
                FlatLog.deferred(cx, cz, map.label(), surfaceReady, biomesReady);
                deferredCount++;
                continue;
            }
            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            boolean scanned = lastScanTick.containsKey(key);
            // Only ordinary surface scans feed the background pass, never /wf chunkload or unload handlers.
            if (surface && (!scanned || chunk.isModified)) manager.queueCaves(key);
            scanChunk(world, chunk, map, caveLayer, biomeMap, rx, rz, scanned);
            lastScanTick.put(key, tick);
            alreadySettled.remove(key);
            settling.remove(key);
            if (surface) {
                if (allAroundReady(world, chunk)) {
                    incomplete.remove(key);
                } else {
                    incomplete.add(key);
                }
            }
            budget--;
        }
        if (FlatLog.on()) {
            FlatLog.tick(
                caveLayer,
                budgetGiven - budget,
                deferredCount,
                queue.size(),
                System.nanoTime() - tickStart,
                budgetGiven);
        }
    }

    /** The background pass starts with settled chunks, in the same range as normal scanning. */
    void seedCaves(BackgroundCaveScan caves, int layers, EntityPlayer player, int viewDistance) {
        caves.start(
            layers,
            lastScanTick.keySet(),
            MathHelper.floor_double(player.posX) >> 4,
            MathHelper.floor_double(player.posZ) >> 4,
            viewDistance + 1);
    }

    int queueSize() {
        return queue.size();
    }

    int settlingSize() {
        return settling.size();
    }

    private void buildQueue(Minecraft mc, WorldClient world, EntityPlayer player) {
        int tick = manager.scanTick();
        long buildStart = System.nanoTime();
        int loaded = 0, fresh = 0, changedCount = 0, rescans = 0;
        int pcx = MathHelper.floor_double(player.posX) >> 4;
        int pcz = MathHelper.floor_double(player.posZ) >> 4;
        int radius = mc.gameSettings.renderDistanceChunks + 1;

        // Forget chunks well out of range that the game has let go; they get rescanned when the player comes
        // back. Flying fast, the game keeps chunks well past this range for a while: forgotten while still
        // loaded, each was mapped again as "never scanned" when let go (over a hundred in one tick).
        Iterator<Long> it = lastScanTick.keySet()
            .iterator();
        while (it.hasNext()) {
            long key = it.next();
            int cx = (int) (key >> 32);
            int cz = (int) key;
            if ((Math.abs(cx - pcx) > radius + 4 || Math.abs(cz - pcz) > radius + 4)
                && !ChunkScanner.isChunkReady(world, cx, cz)) {
                it.remove();
                incomplete.remove(key);
                pendingChanges.remove(key);
            }
        }
        alreadySettled.removeIf(key -> !ChunkScanner.isChunkReady(world, (int) (key >> 32), key.intValue()));
        Iterator<Long> waiting = settling.keySet()
            .iterator();
        while (waiting.hasNext()) {
            long key = waiting.next();
            if (Math.abs((int) (key >> 32) - pcx) > radius + 4 || Math.abs((int) key - pcz) > radius + 4) {
                waiting.remove();
            }
        }

        List<long[]> candidates = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                long key = chunkKey(cx, cz);
                Integer last = lastScanTick.get(key);
                int distance = Math.max(Math.abs(dx), Math.abs(dz));
                if (!ChunkScanner.isChunkReady(world, cx, cz)) {
                    continue;
                }
                loaded++;
                boolean changed = false;
                if (last == null && !alreadySettled.contains(key)
                    && !settled(world, world.getChunkFromChunkCoords(cx, cz), key)) {
                    continue;
                }
                if (last != null) {
                    // Keep the area around the player up to date; far chunks rarely change, except right after
                    // they arrive: trees, snow and ores are added as the chunks around them are made, after the
                    // chunk itself was sent (flying fast, the map would keep chunks without them).
                    // Changes are caught by the chunk's changed mark: scanning again without one is only a
                    // fallback, now and then.
                    int interval = distance <= 1 ? 200 : distance <= 4 ? 600 : 1200;
                    int changedInterval = distance <= 1 || incomplete.contains(key) ? NEAR_CHANGED_RESCAN_TICKS
                        : CHANGED_RESCAN_TICKS;
                    changed = tick - last >= changedInterval
                        && (pendingChanges.contains(key) || world.getChunkFromChunkCoords(cx, cz).isModified);
                    if (tick - last < interval && !changed) {
                        continue;
                    }
                }
                if (last == null) {
                    fresh++;
                } else if (changed) {
                    changedCount++;
                } else {
                    rescans++;
                }
                long priority = (last == null ? 0 : changed ? 500 : 1000) + distance;
                candidates.add(new long[] { priority, key });
            }
        }
        Collections.sort(candidates, (a, b) -> Long.compare(a[0], b[0]));
        for (long[] candidate : candidates) {
            queue.add(candidate[1]);
        }
        if (FlatLog.on()) {
            FlatLog.queueBuilt(
                surface ? -1 : manager.getActiveCaveLayer(),
                radius,
                loaded,
                fresh,
                changedCount,
                rescans,
                settling.size(),
                System.nanoTime() - buildStart);
        }
    }

    /** The surface clears the world's change bit. Keep that change until the cave can consume it. */
    void rememberChange(Chunk chunk) {
        long key = chunkKey(chunk.xPosition, chunk.zPosition);
        if (lastScanTick.containsKey(key)) {
            pendingChanges.add(key);
        }
    }
}
