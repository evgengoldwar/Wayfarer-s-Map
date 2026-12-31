package WayFarMap.client.map.iso;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.Config;
import WayFarMap.WayFarMap;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.map.ChunkScanner;
import WayFarMap.client.map.MapManager;
import WayFarMap.share.DevStress;

/**
 * The 3D (isometric) world map, drawn like Dynmap's HD maps from the blocks themselves: while playing, the blocks
 * of every explored chunk are kept ({@link BlockStore}); on the world map they are drawn by {@link FreeView}. Only
 * chunks whose blocks were copied are shown.
 */
public final class IsoMap implements BlockStore.Listener {

    public static final IsoMap INSTANCE = new IsoMap();

    /**
     * A chunk is copied again at most this often while the player is near it (building changes it), and farther
     * away only now and then: copying every loaded chunk again and again costs frames while flying around.
     */
    private static final long RECAPTURE_MS = 10_000, FAR_RECAPTURE_MS = 60_000, CHANGED_RECAPTURE_MS = 3_000;
    /**
     * A chunk whose changes were only noise lately (fluids flowing, leaves, light: see {@link BlockNoise}) is copied
     * again at most this often when it changes: an oil spring or a lava fall nearby changes it every few seconds.
     */
    static final long NOISY_RECAPTURE_MS = 30_000;
    /** Noise alone is stored at most this often: the map catches up with fluids and light once in a while. */
    static final long NOISE_STORE_MS = 60_000;
    /** Chunks from the player that count as near. */
    private static final int NEAR_CHUNKS = 2;
    /** Time for the models of a chunk copied as it is let go. */
    private static final long UNLOAD_NANOS = 1_000_000L;

    /** The maps of one dimension. */
    static final class Dimension {

        final int id;
        final File directory;
        final BlockStore store;
        /** Failed captures have no dirty region to retry yet. Do not silently export the old stored chunk. */
        final Set<Long> failedStores = ConcurrentHashMap.newKeySet();

        void checkExport() {
            if (!failedStores.isEmpty()) {
                throw new IllegalStateException("Some 3D chunks could not be stored in dimension " + id);
            }
        }

        /** Dark, no sky and a ceiling (the Nether, not the End): dim at any time of day, lit only by lava and lamps. */
        volatile boolean noSky;

        Dimension(int id, File directory, BlockStore.Listener listener) {
            this.id = id;
            this.directory = directory;
            this.store = new BlockStore(id, directory, listener);
        }
    }

    private File worldDirectory;
    private final Map<Integer, Dimension> dimensions = new HashMap<>();
    /** Stores the copied chunks, one after the other. */
    private ExecutorService writer;
    /**
     * Writes the block files to disk. Apart from the writer: saving whole regions takes seconds, and new
     * chunks would wait for it before they show on the map.
     */
    private ExecutorService saver;
    private final PendingSaves pendingSaves = new PendingSaves();
    private final Map<Long, Long> lastCapture = new HashMap<>();
    private int lastCaptureDimension = Integer.MIN_VALUE;
    /**
     * Chunks the surface map scanned that are due to be copied, oldest first. All of them get copied over the next
     * ticks, so the whole loaded area gets its blocks, not just what is near the player.
     */
    private final LinkedHashSet<Long> captureQueue = new LinkedHashSet<>();
    /**
     * Chunks not copied yet this session, copied before the others: flying over new land, its chunks come first,
     * not after the chunks near the player that are copied again every few seconds.
     */
    private final LinkedHashSet<Long> freshQueue = new LinkedHashSet<>();
    /** The eight chunks around one, in an order where {@code AROUND[7 - i]} is the opposite of {@code AROUND[i]}. */
    private static final int[][] AROUND = { { -1, -1 }, { 0, -1 }, { 1, -1 }, { -1, 0 }, { 1, 0 }, { -1, 1 }, { 0, 1 },
        { 1, 1 } };
    /**
     * Chunks copied while some of the chunks around them weren't loaded (bits by {@link #AROUND}): their edge toward
     * those was recorded as if the world ended there (models of pipes and cables). When one of those arrives, the
     * chunk is copied again.
     */
    private final Map<Long, Integer> partial = new HashMap<>();
    /** Chunks copied since the game loaded them (last time); let go, they arrive anew when they come back. */
    private final Set<Long> copiedWhileLoaded = new HashSet<>();
    /** Chunks whose models are still being made (stored meanwhile every {@link #EARLY_STORE_MS}). */
    private final Set<Long> unfinished = new HashSet<>();
    /** Chunks stored before all their models were made: when (ms). */
    private final Map<Long, Long> earlyStored = new HashMap<>();
    /** The last copy of a chunk whose models are still being made: more are made from it between copies. */
    private final Map<Long, ChunkBlocks> modelsCopy = new HashMap<>();
    /** How often a chunk whose models are still being made is stored meanwhile. */
    private static final long EARLY_STORE_MS = 15_000;
    /**
     * Per chunk, {@link ChunkBlocks#signature} of the copy last stored with all its models: a chunk copied again
     * whose blocks are the same is left as it is. {@code /wf chunkload 3d} stores it anew.
     */
    private final Map<Long, Long> signatures = new HashMap<>();
    /** {@link ChunkBlocks#quietSignature} of the copies in {@link #signatures}. */
    private final Map<Long, Long> quietSignatures = new HashMap<>();
    /** When the writer last stored a chunk with changes this session (ms). */
    private final Map<Long, Long> storedAt = new HashMap<>();
    /** Chunks whose last copies changed only by noise: copied again seldom ({@link #NOISY_RECAPTURE_MS}). */
    private final Set<Long> noisy = new HashSet<>();
    /**
     * Writer results for the render thread: {dimension, key, STORED, RETRY or NOISE, old signature for NOISE}.
     */
    private final Queue<long[]> writerResults = new ConcurrentLinkedQueue<>();
    private static final long STORED = 1, NOISE = 2, RETRY = 3;
    /**
     * Chunks copied before they settled (the 8 around them loaded, decoration maybe still arriving): copied again
     * when the surface map scans them settled, which costs next to nothing if they stayed the same.
     */
    private final Set<Long> early = new HashSet<>();
    /**
     * Chunks of {@code /wf chunkload} whose ForgeMultipart blocks have no parts yet ({@link MultipartParts}), and
     * since when: copied once they came, or after {@link #PARTS_WAIT_MS}. Once they never came, not waited for again.
     */
    private final Map<Long, Long> partsWait = new HashMap<>();
    private static final long PARTS_WAIT_MS = 3000;
    private boolean partsNeverCame;

    /**
     * Signatures of stored copies with all their models, worked out by the writer for chunks not yet copied this
     * session ({@link #NO_SIGNATURE} if there is none such): a chunk whose blocks are the same as stored isn't stored
     * again after the game is started again.
     */
    private final Map<Long, Long> storedSignatures = new ConcurrentHashMap<>();
    /**
     * {@link ChunkBlocks#quietSignature} of the same stored copies: a chunk whose stored copy differs only by noise
     * (in a flight's log, mostly leaves marked for decay since an earlier game) isn't stored again either.
     */
    private final Map<Long, Long> storedQuietSignatures = new ConcurrentHashMap<>();
    private static final long NO_SIGNATURE = 0;
    /** Chunks whose stored copy the writer is looking at; they come back to their queue when it is done. */
    private final Set<Long> checking = new HashSet<>();
    private final Queue<Long> checked = new ConcurrentLinkedQueue<>();
    /** Chunks being copied for {@code /wf chunkload}: they don't go into the queues (they are let go soon). */
    private final Set<Long> loading = new HashSet<>();
    /** Chunks copied anew for {@code /wf chunkload 3d}: copied and stored even if unchanged. */
    private final Set<Long> refreshing = new HashSet<>();
    /**
     * The chunk whose models are being made, finished before the next one is started: making a little of each of a
     * hundred such chunks in turn finished none of them for minutes.
     */
    private Long inProgress;
    /**
     * Chunks with nothing left to make but blocks whose tile entities aren't ready, and when they are tried again
     * (ms): being finished, one of them held all the others up for seconds.
     */
    private final Map<Long, Long> parked = new HashMap<>();
    private static final long PARKED_MS = 500;
    /**
     * With new chunks waiting to be on the map at all: time for the models of one at its first copy (the rest is
     * made once the others are on the map, cubes meanwhile).
     */
    private static final long FIRST_MODELS_NANOS = 4_000_000L;
    /** For the log: when the chunk being finished was started, and its tries since. */
    private long inProgressSince;
    private int inProgressTries;

    private final CaptureOrder order = new CaptureOrder();
    private boolean prioritizeView;

    void focus(int dimensionId, int cx, int cz) {
        order.focus(dimensionId, cx, cz, System.nanoTime());
    }

    private IsoMap() {}

    /** A world was joined: its maps live in {@code worldDirectory/dim<id>/}. */
    public void open(File worldDirectory) {
        close();
        awaitSaves(worldDirectory);
        this.worldDirectory = worldDirectory;
        IsoLog.open(Minecraft.getMinecraft().mcDataDir, worldDirectory);
        OldPictures.delete(Minecraft.getMinecraft().mcDataDir, worldDirectory);
        writer = backgroundThread("WayFarMap 3D writer");
        saver = backgroundThread("WayFarMap 3D saver");
    }

    private static ExecutorService backgroundThread(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, name);
            thread.setDaemon(true);
            // Below the game's threads, but not the lowest: busy, the system gave those next to no time and new
            // chunks waited seconds to be stored.
            thread.setPriority(Thread.NORM_PRIORITY - 2);
            return thread;
        });
    }

    /** Call before reopening, moving or deleting a world directory (render thread). */
    public void awaitSaves(File directory) {
        pendingSaves.await(directory);
    }

    /** The world was left: saves the blocks, waits for it, and frees everything (render thread). */
    public void close() {
        FreeView.INSTANCE.reset();
        if (writer != null) {
            // The chunks still to be stored first, then everything saved.
            writer.shutdown();
            PendingSaves.awaitTermination(writer);
            saver.submit(saveTask(null));
            pendingSaves.finish(worldDirectory, saver);
            writer = null;
            saver = null;
        }
        dimensions.clear();
        lastCapture.clear();
        captureQueue.clear();
        freshQueue.clear();
        partial.clear();
        copiedWhileLoaded.clear();
        unfinished.clear();
        earlyStored.clear();
        modelsCopy.clear();
        parked.clear();
        signatures.clear();
        quietSignatures.clear();
        storedAt.clear();
        noisy.clear();
        writerResults.clear();
        early.clear();
        partsWait.clear();
        partsNeverCame = false;
        refreshing.clear();
        storedSignatures.clear();
        storedQuietSignatures.clear();
        checking.clear();
        checked.clear();
        loading.clear();
        inProgress = null;
        lastCaptureDimension = Integer.MIN_VALUE;
        order.reset();
        worldDirectory = null;
        IsoLog.close();
    }

    private Callable<Void> saveTask(Future<?> captured) {
        List<Dimension> all = new ArrayList<>(dimensions.values());
        return () -> {
            if (captured != null) {
                captured.get();
            }
            IsoLog.saverStart("save all");
            try {
                boolean complete = true;
                for (Dimension dimension : all) {
                    complete &= dimension.store.saveChecked();
                }
                if (!complete) {
                    throw new IOException("Could not save all 3D map regions");
                }
                return null;
            } finally {
                IsoLog.saverEnd("save all");
            }
        };
    }

    /** The recorded blocks of a dimension, null when no world is open. */
    public BlockStore store(int dimensionId) {
        Dimension dimension = dimension(dimensionId);
        return dimension == null ? null : dimension.store;
    }

    Dimension dimension(int id) {
        if (worldDirectory == null) {
            return null;
        }
        Dimension dimension = dimensions.get(id);
        if (dimension == null) {
            dimension = new Dimension(id, new File(worldDirectory, "dim" + id), this);
            dimensions.put(id, dimension);
        }
        if (!dimension.noSky && MapManager.INSTANCE.isDark(id)) {
            dimension.noSky = true;
        }
        return dimension;
    }

    // ---------------------------------------------------------------- recording blocks while playing

    /** Called once per client tick (render thread): copies the chunks that are due, for a few milliseconds. */
    public void tick(World world) {
        long start = System.nanoTime();
        boolean outOfTime = false;
        try {
            outOfTime = tickCapture(world);
        } finally {
            if (IsoLog.on()) {
                IsoLog.tick(
                    System.nanoTime() - start,
                    outOfTime,
                    freshQueue.size(),
                    captureQueue.size(),
                    unfinished.size());
            }
        }
    }

    private static boolean showsLocal3d(Minecraft mc) {
        return mc.currentScreen instanceof GuiWorldMap && ((GuiWorldMap) mc.currentScreen).showsLocal3d();
    }

    /** @return whether the time ran out with chunks still waiting */
    private boolean tickCapture(World world) {
        drainWriterResults();
        long tickStart = System.nanoTime();
        Long done;
        while ((done = checked.poll()) != null) {
            // Its stored copy was looked at: copied when its turn comes (it kept its place in the queue).
            checking.remove(done);
        }
        if (world == null || writer == null
            || captureQueue.isEmpty() && freshQueue.isEmpty() && inProgress == null && parked.isEmpty()) {
            return false;
        }
        if (world.provider.dimensionId != lastCaptureDimension) {
            IsoLog
                .log("DIMENSION_CHANGED queues cleared: fresh=" + freshQueue.size() + " again=" + captureQueue.size());
            captureQueue.clear();
            freshQueue.clear();
            partial.clear();
            copiedWhileLoaded.clear();
            unfinished.clear();
            earlyStored.clear();
            modelsCopy.clear();
            parked.clear();
            refreshing.clear();
            inProgress = null;
            return false;
        }
        // A chunk takes a fraction of a millisecond, more with models.
        long start = tickStart, budget = Config.isoCaptureMs * 1_000_000L;
        unpark();
        // New land on the map first: while chunks that aren't on it yet wait, the one being finished gets a part of
        // the time; else most of it.
        prioritizeView = order.active(lastCaptureDimension, tickStart);
        if (prioritizeView && !showsLocal3d(Minecraft.getMinecraft())) {
            order.reset();
            prioritizeView = false;
        }
        if (prioritizeView && !order.startCapture()) {
            return true;
        }
        boolean central = prioritizeView && inProgress != null && order.central(inProgress);
        boolean newLand = !central && next(freshQueue, true) != null;
        long end = start + budget;
        // After three full slices even a continually changing central chunk must share time with the queue.
        continueInProgress(
            world,
            central && inProgressTries < 3 ? end : start + (newLand ? budget / 3 : budget * 3 / 4));
        boolean revisit = prioritizeView && !captureQueue.isEmpty()
            && !freshQueue.isEmpty()
            && System.nanoTime() < end
            && order.updatesFirst();
        captureFrom(world, revisit ? captureQueue : freshQueue, end);
        captureFrom(world, revisit ? freshQueue : captureQueue, end);
        return !freshQueue.isEmpty() || !captureQueue.isEmpty() || inProgress != null;
    }

    /** The chunks whose tile entities may be ready by now have their turn again. */
    private void unpark() {
        if (parked.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<Long, Long>> it = parked.entrySet()
            .iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Long> entry = it.next();
            if (now >= entry.getValue()) {
                it.remove();
                freshQueue.add(entry.getKey());
            }
        }
    }

    /**
     * The chunk of the queue whose turn it is, null if none can be copied now. The others keep their places: those
     * whose stored copy the writer is looking at, and those with models still to make while another is finished.
     *
     * @param newOnly only chunks not stored with their blocks yet
     */
    private Long next(LinkedHashSet<Long> queue, boolean newOnly) {
        if (prioritizeView && !newOnly) {
            return order.next(queue, checking, unfinished, inProgress != null, queue == captureQueue);
        }
        Long unfinishedOne = null;
        for (Long key : queue) {
            if (checking.contains(key)) {
                continue;
            }
            if (!unfinished.contains(key)) {
                return key;
            }
            if (unfinishedOne == null && inProgress == null) {
                unfinishedOne = key;
            }
        }
        return newOnly ? null : unfinishedOne;
    }

    /**
     * Whether the chunk's stored copy (maybe from an earlier game) is to be looked at before it is copied: done by
     * the writer while it waits for its turn, so it is copied once and doesn't wait in the queue twice.
     */
    private boolean checkFirst(Dimension dimension, long key) {
        if (signatures.containsKey(key) || refreshing.contains(key)
            || unfinished.contains(key)
            || storedSignatures.containsKey(key)) {
            return false;
        }
        if (dimension != null && checking.add(key)) {
            checkStored(dimension, key);
        }
        return dimension != null;
    }

    private void drainWriterResults() {
        long[] result;
        long now = System.currentTimeMillis();
        while ((result = writerResults.poll()) != null) {
            if (result[0] != lastCaptureDimension) {
                continue;
            }
            if (result[2] == RETRY) {
                // Capture put the signatures in these maps before the writer knew the region was unavailable.
                signatures.remove(result[1]);
                quietSignatures.remove(result[1]);
                storedSignatures.remove(result[1]);
                storedQuietSignatures.remove(result[1]);
            } else if (result[2] == STORED) {
                storedAt.put(result[1], now);
                noisy.remove(result[1]);
            } else {
                noisy.add(result[1]);
                if (signatures.containsKey(result[1])) {
                    signatures.put(result[1], result[3]);
                }
            }
        }
        if (storedAt.size() > 100_000) {
            storedAt.clear();
        }
        if (noisy.size() > 50_000) {
            noisy.clear();
        }
    }

    /** Makes more models of the chunk being finished, until the deadline. */
    private void continueInProgress(World world, long deadline) {
        Long key = inProgress;
        if (key == null) {
            return;
        }
        int cx = (int) (key >> 32), cz = (int) (long) key;
        if (!ChunkScanner.isChunkReady(world, cx, cz)) {
            inProgress = null;
            unfinished.remove(key);
            earlyStored.remove(key);
            modelsCopy.remove(key);
            IsoLog.dropped(cx, cz, "no longer loaded while its models were made");
            return;
        }
        inProgressTries++;
        ChunkBlocks copy = modelsCopy.get(key);
        Long stored = earlyStored.get(key);
        if (copy != null && stored != null
            && BlockModels.pending(cx, cz)
            && System.currentTimeMillis() - stored < EARLY_STORE_MS) {
            // More of its models made; the chunk is copied again (and stored) every few seconds and when all are.
            BlockModels.advance(world, world.getChunkFromChunkCoords(cx, cz), copy, deadline);
            if (BlockModels.pending(cx, cz)) {
                if (BlockModels.onlyWaiting(cx, cz)) {
                    park(key);
                    inProgress = null;
                }
                return;
            }
            // All made: copied with them at once.
        }
        if (capture(world, world.getChunkFromChunkCoords(cx, cz), false, false, deadline)) {
            inProgress = null;
            logInProgressDone(key);
        } else if (BlockModels.onlyWaiting(cx, cz)) {
            park(key);
            inProgress = null;
        }
    }

    /** Nothing to make for the chunk until its tile entities are ready: the others go on meanwhile. */
    private void park(long key) {
        parked.put(key, System.currentTimeMillis() + PARKED_MS);
        IsoLog.log(
            "PARKED " + (int) (key >> 32) + "," + (int) key + " only blocks whose tile entities aren't ready left");
    }

    private void logInProgressDone(long key) {
        int cx = (int) (key >> 32), cz = (int) key;
        IsoLog.log(
            "IN_PROGRESS_DONE " + cx
                + ","
                + cz
                + " finished in "
                + (System.currentTimeMillis() - inProgressSince)
                + " ms over "
                + inProgressTries
                + " more ticks; the next chunk may start");
    }

    /**
     * Copies chunks from the queue until the time is up. The first one is taken anew each time: copying a chunk may
     * put chunks in the queues.
     */
    private void captureFrom(World world, LinkedHashSet<Long> queue, long end) {
        Dimension dimension = dimension(world.provider.dimensionId);
        while (System.nanoTime() < end) {
            Long key = next(queue, false);
            if (key == null) {
                return;
            }
            if (checkFirst(dimension, key)) {
                // Keeps its place.
                continue;
            }
            queue.remove(key);
            int cx = (int) (key >> 32), cz = (int) (long) key;
            if (!world.getChunkProvider()
                .chunkExists(cx, cz)) {
                IsoLog.dropped(cx, cz, "no longer loaded when its turn came");
                continue;
            }
            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            if (chunk == null || chunk.isEmpty()) {
                IsoLog.dropped(cx, cz, "chunk empty when its turn came");
                continue;
            }
            // The chunks behind it that aren't on the map yet come before all of its models.
            boolean othersWait = queue == freshQueue && !unfinished.contains(key) && next(freshQueue, true) != null;
            // Keep the usual minimum slice when starting a chunk late in the tick.
            long now = System.nanoTime();
            long until = now + (othersWait ? FIRST_MODELS_NANOS : BlockModels.BUDGET_NANOS);
            // A complete first recording saves the writer, mesher and game renderers a provisional pass.
            // Use leftover time only when no other chunk is being finished. Distant work keeps its turn.
            if (prioritizeView && inProgress == null) {
                until = Math.max(until, end);
            }
            if (capture(world, chunk, false, false, until)) {
                continue;
            }
            if (BlockModels.onlyWaiting(cx, cz)) {
                park(key);
            } else if (inProgress == null) {
                // Its other models are made in the next ticks, before any other chunk starts on its own.
                inProgress = key;
                inProgressSince = System.currentTimeMillis();
                inProgressTries = 0;
                IsoLog.log("IN_PROGRESS " + cx + "," + cz + " models to make; finished first in the next ticks");
            } else {
                // Another one is being finished: this one waits its turn.
                queue.add(key);
                IsoLog.log(
                    "REQUEUED " + cx
                        + ","
                        + cz
                        + " models to make, another chunk is being finished; back at the end of "
                        + (queue == freshQueue ? "fresh" : "again")
                        + " queue (position "
                        + queue.size()
                        + ")");
            }
        }
    }

    /**
     * Whether every chunk from (cx0, cz0) to (cx1, cz1) that the client has with blocks in it is recorded and none of
     * them is waiting to be again (for the dev test: the map shows all of it). False if a chunk there isn't loaded yet.
     */
    public boolean recorded(World world, int cx0, int cz0, int cx1, int cz1) {
        return recorded(world, cx0, cz0, cx1, cz1, 0);
    }

    /**
     * For the dev test: the loaded chunks from (cx0, cz0) to (cx1, cz1) last copied before {@code sinceMs} (built on
     * since) are copied again now, not after the wait a change soon after a copy has.
     */
    public void copyAgain(World world, int cx0, int cz0, int cx1, int cz1, long sinceMs) {
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                if (world.getChunkFromChunkCoords(cx, cz) instanceof net.minecraft.world.chunk.EmptyChunk) {
                    continue;
                }
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                Long last = lastCapture.get(key);
                if (last != null && last < sinceMs
                    && !freshQueue.contains(key)
                    && !captureQueue.contains(key)
                    && !Long.valueOf(key)
                        .equals(inProgress)
                    && !unfinished.contains(key)
                    && !loading.contains(key)) {
                    captureQueue.add(key);
                }
            }
        }
    }

    /**
     * {@link #recorded(World, int, int, int, int)}, each chunk with blocks copied at {@code sinceMs} or later: a chunk
     * copied before it was built on is copied again only a while after (a change soon after a copy waits), and its
     * old copy does not count.
     */
    public boolean recorded(World world, int cx0, int cz0, int cx1, int cz1, long sinceMs) {
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                if (!world.getChunkProvider()
                    .chunkExists(cx, cz)) {
                    return false;
                }
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk instanceof net.minecraft.world.chunk.EmptyChunk) {
                    return false;
                }
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                // Waiting in a queue, being copied or copied before it settled: not yet as it is. Chunks elsewhere
                // still coming in do not count.
                if (freshQueue.contains(key) || captureQueue.contains(key)
                    || Long.valueOf(key)
                        .equals(inProgress)
                    || unfinished.contains(key)
                    || early.contains(key)
                    || checking.contains(key)
                    || loading.contains(key)) {
                    return false;
                }
                if (!chunk.isEmpty()) {
                    Long last = lastCapture.get(key);
                    if (last == null || last < sinceMs) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * A chunk is let go by the game (render thread). If it stays at the edge of the explored map (a chunk next to it
     * has no blocks), it is copied whole, down to the bottom of the world: the edge of the 3D map then shows the real
     * ground. Only the chunks left at the edge are kept this way.
     */
    public void onChunkUnload(World world, Chunk chunk, boolean mayCopy) {
        if (!Config.record3d || writer == null
            || chunk.isEmpty()
            || world.provider.dimensionId != lastCaptureDimension) {
            return;
        }
        Dimension dimension = dimension(world.provider.dimensionId);
        if (dimension == null) {
            return;
        }
        long key = ((long) chunk.xPosition << 32) | (chunk.zPosition & 0xFFFFFFFFL);
        // Waiting to be copied (for the first time, or again since it changed).
        boolean waitingFresh = freshQueue.contains(key);
        boolean waiting = freshQueue.remove(key) | captureQueue.remove(key);
        if (inProgress != null && inProgress == key) {
            inProgress = null;
            waiting = true;
        }
        waiting |= parked.remove(key) != null;
        // Copied again as a new chunk when it comes back.
        partial.remove(key);
        early.remove(key);
        copiedWhileLoaded.remove(key);
        if (!mayCopy) {
            unfinished.remove(key);
            earlyStored.remove(key);
            modelsCopy.remove(key);
            // No time left this tick: the chunk is copied the next time it is loaded.
            if (waiting) {
                IsoLog.dropped(
                    chunk.xPosition,
                    chunk.zPosition,
                    "unloaded while waiting in " + (waitingFresh ? "fresh" : "again") + " queue, no unload time left");
            }
            IsoLog.unload(
                chunk.xPosition,
                chunk.zPosition,
                "skipped (no time left this tick) waiting=" + waiting + " everCopied=" + lastCapture.containsKey(key));
            return;
        }
        int[][] sides = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
        boolean edge = false;
        for (int[] side : sides) {
            int cx = chunk.xPosition + side[0], cz = chunk.zPosition + side[1];
            if (dimension.store.time(cx, cz) == 0 && !world.getChunkProvider()
                .chunkExists(cx, cz)) {
                edge = true;
                break;
            }
        }
        boolean keptWhole = dimension.store.time(chunk.xPosition, chunk.zPosition) != 0
            && dimension.store.bottom(chunk.xPosition, chunk.zPosition) == 0;
        // Models only for a moment: the chunk goes away.
        long deadline = System.nanoTime() + UNLOAD_NANOS;
        if (edge && !keptWhole) {
            IsoLog.unload(chunk.xPosition, chunk.zPosition, "copy whole (edge of explored map) waiting=" + waiting);
            unloadReason = "unload-edge";
            capture(world, chunk, true, true, deadline);
        } else if (waiting || !lastCapture.containsKey(key)) {
            // Flying fast, it came and goes before its turn: copied now, while its blocks are still there.
            IsoLog.unload(
                chunk.xPosition,
                chunk.zPosition,
                "copy now (came and goes before its turn) waiting=" + waiting
                    + " waitingFresh="
                    + waitingFresh
                    + " everCopied="
                    + lastCapture.containsKey(key));
            unloadReason = "unload-late";
            capture(world, chunk, false, true, deadline);
        } else {
            IsoLog.unload(chunk.xPosition, chunk.zPosition, "nothing to do (copied already)");
        }
        unloadReason = null;
    }

    /** Why the chunk being copied as it is let go is copied, for the log. */
    private String unloadReason;

    private void selectDimension(int dimensionId) {
        if (dimensionId != lastCaptureDimension) {
            IsoLog.log("DIMENSION " + lastCaptureDimension + " -> " + dimensionId + ": queues cleared");
            lastCapture.clear();
            captureQueue.clear();
            freshQueue.clear();
            partial.clear();
            copiedWhileLoaded.clear();
            unfinished.clear();
            earlyStored.clear();
            modelsCopy.clear();
            parked.clear();
            signatures.clear();
            quietSignatures.clear();
            storedAt.clear();
            noisy.clear();
            early.clear();
            refreshing.clear();
            storedSignatures.clear();
            storedQuietSignatures.clear();
            checking.clear();
            checked.clear();
            inProgress = null;
            lastCaptureDimension = dimensionId;
        }
    }

    /** The surface map just scanned this chunk: its blocks are copied soon, unless they were lately (render thread). */
    public void onChunkScanned(World world, Chunk chunk, boolean changed) {
        if (!Config.record3d || writer == null) {
            return;
        }
        int dimensionId = world.provider.dimensionId;
        selectDimension(dimensionId);
        long key = ((long) chunk.xPosition << 32) | (chunk.zPosition & 0xFFFFFFFFL);
        Long last = lastCapture.get(key);
        int cx = chunk.xPosition, cz = chunk.zPosition;
        if (last == null) {
            // Copied once settled anyway: no second copy for having been ready early.
            early.remove(key);
            freshQueue.add(key);
            checkFirst(dimension(dimensionId), key);
            IsoLog.queued(cx, cz, "fresh", "fresh", freshQueue.size(), captureQueue.size());
            return;
        }
        if (early.remove(key) && !freshQueue.contains(key)) {
            // Copied before it settled: copied again now that its decoration is there (nothing to do if none came).
            captureQueue.add(key);
            IsoLog.queued(cx, cz, "settled", "again", freshQueue.size(), captureQueue.size());
            return;
        }
        if (!copiedWhileLoaded.contains(key)) {
            // Back after it was let go: copied again soon, so the chunks around it copied without it are too.
            captureQueue.add(key);
            IsoLog.queued(cx, cz, "back", "again", freshQueue.size(), captureQueue.size());
            return;
        }
        EntityPlayer player = Minecraft.getMinecraft().thePlayer;
        boolean near = player != null
            && Math.abs(chunk.xPosition - MathHelper.floor_double(player.posX / 16)) <= NEAR_CHUNKS
            && Math.abs(chunk.zPosition - MathHelper.floor_double(player.posZ / 16)) <= NEAR_CHUNKS;
        // A chunk whose blocks changed (trees and snow added after it arrived, or built on) is copied again soon.
        long interval = changed ? (noisy.contains(key) ? NOISY_RECAPTURE_MS : CHANGED_RECAPTURE_MS)
            : near ? RECAPTURE_MS : FAR_RECAPTURE_MS;
        long since = System.currentTimeMillis() - last;
        if (since < interval || freshQueue.contains(key)) {
            IsoLog.scanDecision(
                cx,
                cz,
                freshQueue.contains(key) ? "skip (still in fresh queue)"
                    : "skip (copied lately, interval " + interval
                        + "ms, changed="
                        + changed
                        + (noisy.contains(key) ? ", noisy" : "")
                        + ")",
                since);
            return;
        }
        captureQueue.add(key);
        IsoLog.queued(
            cx,
            cz,
            changed ? "changed" : near ? "near" : "far",
            "again",
            freshQueue.size(),
            captureQueue.size());
    }

    /**
     * The surface map found a new chunk with the 8 around it loaded, still settling (render thread): its blocks are
     * copied now rather than once it settled, seconds later; it is copied again when it is scanned settled.
     */
    public void onChunkReady(World world, Chunk chunk) {
        if (!Config.record3d || writer == null) {
            return;
        }
        // During the first scan the scanner walks from one corner. Only take this early batch when the view
        // can order it around the camera. Otherwise the subsequent settled scan starts around the player.
        if (world.provider.dimensionId != lastCaptureDimension) {
            if (!order.active(world.provider.dimensionId, System.nanoTime())) {
                // A tick can run before the first draw. Keep the one-shot notification in that case, too.
                Minecraft mc = Minecraft.getMinecraft();
                if (!showsLocal3d(mc) || mc.thePlayer == null) {
                    return;
                }
                focus(world.provider.dimensionId, mc.thePlayer.chunkCoordX, mc.thePlayer.chunkCoordZ);
            }
            selectDimension(world.provider.dimensionId);
        }
        long key = ((long) chunk.xPosition << 32) | (chunk.zPosition & 0xFFFFFFFFL);
        if (lastCapture.containsKey(key) || freshQueue.contains(key) || loading.contains(key)) {
            return;
        }
        if (early.size() > 50_000) {
            early.clear();
        }
        early.add(key);
        freshQueue.add(key);
        checkFirst(dimension(lastCaptureDimension), key);
        IsoLog.queued(chunk.xPosition, chunk.zPosition, "fresh", "fresh-early", freshQueue.size(), captureQueue.size());
    }

    /**
     * Copies the chunk's blocks and stores them in the background.
     *
     * @param whole     down to the bottom of the world (see {@link #onChunkUnload})
     * @param unloading the chunk is being let go by the game
     * @param deadline  {@link System#nanoTime()} after which no more models are made
     * @return false if some models are still to be made (the chunk should be copied again soon)
     */
    private boolean capture(World world, Chunk chunk, boolean whole, boolean unloading, long deadline) {
        return capture(world, chunk, whole, unloading, deadline, false);
    }

    /**
     * Copies a chunk sent for {@code /wf chunkload} (render thread), for up to the deadline, also with block recording
     * off (the loading was asked for the 3D map). False until it is done:
     * its stored copy is looked at first (unchanged: nothing to do), then its models may take several ticks. The
     * chunk is let go after, so it isn't put in the queues.
     */
    public boolean captureForLoad(World world, Chunk chunk, long deadline) {
        // Not tied to Config.record3d: the area loading view's 3D switch asks for it on its own.
        if (writer == null || chunk == null || chunk.isEmpty()) {
            return true;
        }
        long key = ((long) chunk.xPosition << 32) | (chunk.zPosition & 0xFFFFFFFFL);
        if (loading.add(key)) {
            // Copied and stored again whatever is stored (an old copy): the loading is asked for to make the 3D map
            // of the area anew.
            refreshing.add(key);
            IsoLog.log("CHUNKLOAD_CAPTURE " + chunk.xPosition + "," + chunk.zPosition + " forced (stored again)");
        }
        if (!partsNeverCame && MultipartParts.missing(chunk)) {
            long now = System.currentTimeMillis();
            Long since = partsWait.putIfAbsent(key, now);
            if (since == null) {
                IsoLog.log(
                    "CHUNKLOAD_WAIT " + chunk.xPosition
                        + ","
                        + chunk.zPosition
                        + " ForgeMultipart parts not here yet: copied once they come");
                return false;
            }
            if (now - since < PARTS_WAIT_MS) {
                return false;
            }
            partsNeverCame = true;
            IsoLog.log(
                "CHUNKLOAD_WAIT_GAVE_UP " + chunk.xPosition
                    + ","
                    + chunk.zPosition
                    + " no ForgeMultipart parts after "
                    + PARTS_WAIT_MS
                    + " ms: copied without them, not waited for again this game");
        } else {
            Long since = partsWait.remove(key);
            if (since != null) {
                IsoLog.log(
                    "CHUNKLOAD_WAIT_DONE " + chunk.xPosition
                        + ","
                        + chunk.zPosition
                        + " ForgeMultipart parts came after "
                        + (System.currentTimeMillis() - since)
                        + " ms");
            }
        }
        boolean done = capture(world, chunk, false, false, deadline, true);
        if (done) {
            loading.remove(key);
        }
        return done;
    }

    /** The chunks of a batch of {@code /wf chunkload} were let go: what was left of them is forgotten. */
    public void forgetLoaded(long key) {
        if (loading.remove(key)) {
            IsoLog.log("CHUNKLOAD_UNFINISHED " + (int) (key >> 32) + "," + (int) key + " let go before stored");
            refreshing.remove(key);
        }
        unfinished.remove(key);
        earlyStored.remove(key);
        modelsCopy.remove(key);
        freshQueue.remove(key);
        captureQueue.remove(key);
        partsWait.remove(key);
        parked.remove(key);
        if (inProgress != null && inProgress == key) {
            inProgress = null;
        }
    }

    /**
     * @param forLoad for {@code /wf chunkload}: false (not done) while its stored copy is being looked at, instead
     *                of coming back through the queues
     */
    private boolean capture(World world, Chunk chunk, boolean whole, boolean unloading, long deadline,
        boolean forLoad) {
        Dimension dimension = dimension(world.provider.dimensionId);
        if (dimension == null) {
            return true;
        }
        long key = ((long) chunk.xPosition << 32) | (chunk.zPosition & 0xFFFFFFFFL);
        lastCapture.put(key, System.currentTimeMillis());
        if (!unloading && !forLoad) {
            boolean first = copiedWhileLoaded.add(key);
            if (copiedWhileLoaded.size() > 50_000) {
                copiedWhileLoaded.clear();
            }
            updateNeighbours(world, chunk, key, first);
        }
        if (lastCapture.size() > 50_000) {
            lastCapture.clear();
        }
        ChunkBlocks blocks;
        int cx = chunk.xPosition, cz = chunk.zPosition;
        long t0 = System.nanoTime(), t1 = t0;
        long signature = 0;
        boolean refresh = refreshing.contains(key);
        boolean modelsToMake = false;
        try {
            // A chunk let go, or loaded for the map, isn't in anyone's way: its models get their whole time.
            long modelsUntil = unloading || forLoad ? t0 + BlockModels.BUDGET_NANOS : deadline;
            blocks = BlockCapture.capture(world, chunk, whole || Config.isoWholeChunks, modelsUntil);
            t1 = System.nanoTime();
            DevStress.step("copied", cx, cz, "(copy " + (t1 - t0) / 1_000_000 + " ms)");
            if (blocks != null) {
                signature = blocks.signature();
                Long stored = signatures.get(key);
                if (stored != null && stored == signature && !refresh) {
                    // Nothing changed: left as it is.
                    unfinished.remove(key);
                    IsoLog.unchanged(cx, cz, unloading ? unloadReason : null, t1 - t0);
                    return true;
                }
                Long quietStored = quietSignatures.get(key);
                Long lastStored = storedAt.get(key);
                if (quietStored != null && lastStored != null
                    && !refresh
                    && !unloading
                    && System.currentTimeMillis() - lastStored < NOISE_STORE_MS
                    && quietStored == blocks.quietSignature()) {
                    // Only fluids flowing, leaves or light changed: nothing stored, copied again seldom.
                    unfinished.remove(key);
                    noisy.add(key);
                    IsoLog.noise(cx, cz, "render thread", System.nanoTime() - t0);
                    return true;
                }
                if (stored == null && !refresh && !unloading && !unfinished.contains(key)) {
                    // Not copied yet this session: the copy stored before (maybe in an earlier game) may be it.
                    Long onDisk = storedSignatures.remove(key);
                    Long quietOnDisk = storedQuietSignatures.remove(key);
                    if (onDisk == null) {
                        if (checking.add(key)) {
                            checkStored(dimension, key);
                        }
                        if (!forLoad) {
                            freshQueue.add(key);
                        }
                        return !forLoad;
                    }
                    if (onDisk == signature) {
                        signatures.put(key, signature);
                        IsoLog.unchanged(cx, cz, "stored copy has the same blocks", t1 - t0);
                        return true;
                    }
                    if (onDisk != NO_SIGNATURE && quietOnDisk != null && quietOnDisk == blocks.quietSignature()) {
                        // Only noise since it was stored: the stored copy stays, and copies alike to this one are
                        // left as they are too.
                        signatures.put(key, signature);
                        quietSignatures.put(key, quietOnDisk);
                        IsoLog.noise(cx, cz, "stored copy (only noise since an earlier game)", System.nanoTime() - t0);
                        return true;
                    }
                    IsoLog.log(
                        "DISK_CHECK " + cx
                            + ","
                            + cz
                            + (onDisk == NO_SIGNATURE ? " no usable stored copy" : " blocks changed since stored")
                            + ": stored anew");
                }
            }
            modelsToMake = blocks != null && BlockModels.pending(cx, cz);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            WayFarMap.LOG.debug("Could not copy chunk blocks for the 3D map", e);
            // Where it was thrown too: an exception thrown often loses its message (and its stack trace).
            StackTraceElement[] trace = e.getStackTrace();
            IsoLog.captureFailed(cx, cz, "exception " + e + (trace.length > 0 ? " at " + trace[0] : ""));
            return true;
        }
        long t2 = System.nanoTime();
        if (blocks == null) {
            unfinished.remove(key);
            IsoLog.captureFailed(cx, cz, "no blocks (empty chunk)");
            if (dimension.store.time(cx, cz) != 0) {
                // Everything in it was taken away: the copy of what was there goes too.
                signatures.remove(key);
                quietSignatures.remove(key);
                writer.submit(() -> {
                    if (dimension.store.remove(cx, cz)) {
                        dimension.failedStores.remove(key);
                        IsoLog.log("EMPTIED " + cx + "," + cz + " nothing left in it: taken off the map");
                    }
                });
            }
            return true;
        }
        String reason = unloading ? unloadReason : null;
        if (modelsToMake && !unloading) {
            // Stored now (the map shows it at once, blocks without their model yet as cubes), and every few seconds
            // as more models are made; copied again next tick until they all are.
            unfinished.add(key);
            signatures.remove(key);
            quietSignatures.remove(key);
            modelsCopy.put(key, blocks);
            long now = System.currentTimeMillis();
            Long last = earlyStored.get(key);
            if (last == null || now - last >= EARLY_STORE_MS) {
                earlyStored.put(key, now);
                if (ViewLog.on()) {
                    ViewLog.log(
                        "MODELS",
                        cx + " "
                            + cz
                            + " pending: made "
                            + BlockModels.lastMade
                            + ", shared "
                            + BlockModels.lastShared
                            + ", left "
                            + BlockModels.lastLeft
                            + " ("
                            + BlockModels.lastTimes
                            + ")");
                }
                IsoLog.log(
                    "MODELS_PENDING " + cx
                        + ","
                        + cz
                        + " stored before all its models are made ("
                        + BlockModels.lastMade
                        + " made, "
                        + BlockModels.lastShared
                        + " shared at this copy, "
                        + BlockModels.lastLeft
                        + " left; "
                        + BlockModels.lastTimes
                        + ")");
                submitStore(dimension, blocks, cx, cz, key, false, false, true);
            }
            return false;
        }
        modelsCopy.remove(key);
        if (earlyStored.remove(key) != null) {
            DevStress.step("all models made, stored", cx, cz);
        }
        IsoLog.captured(cx, cz, reason, whole, unloading, t1 - t0, t2 - t1, true, false, 0, deadline - t2);
        unfinished.remove(key);
        if (modelsToMake) {
            // Let go with models still to make: copied again when it comes back.
            signatures.remove(key);
            quietSignatures.remove(key);
        } else {
            if (signatures.size() > 100_000) {
                signatures.clear();
                quietSignatures.clear();
            }
            signatures.put(key, signature);
            quietSignatures.put(key, blocks.quietSignature());
        }
        boolean force = refreshing.remove(key);
        boolean mayBeNoise = !unloading && !whole;
        submitStore(dimension, blocks, cx, cz, key, force, mayBeNoise, false);
        return true;
    }

    /**
     * Has the writer store a chunk's copy (unless only noise changed, or nothing).
     *
     * @param partial a copy whose models are still being made: not stored over a copy of the same blocks with more
     *                models (one stored in an earlier game), whose models are given to the ones being made instead
     */
    private void submitStore(Dimension dimension, ChunkBlocks blocks, int cx, int cz, long key, boolean force,
        boolean mayBeNoise, boolean partial) {
        int dimensionId = dimension.id;
        IsoLog.Trace trace = IsoLog.submitted(cx, cz);
        writer.submit(() -> {
            IsoLog.writerStart(trace);
            long[] timing = new long[7];
            boolean failed = false;
            try {
                ChunkBlocks before = dimension.store.chunk(cx, cz);
                if (partial && before != null
                    && before.modelCells.length >= blocks.modelCells.length
                    && !blocks.blocksDiffer(before)) {
                    // Use stored models as placeholders while the current ones are being recorded.
                    BlockModels.seed(cx, cz, before);
                    IsoLog.log(
                        "STORE_KEPT " + cx
                            + ","
                            + cz
                            + " the stored copy has the same blocks and "
                            + before.modelCells.length
                            + " models (this one "
                            + blocks.modelCells.length
                            + "): kept, its models taken");
                    return;
                }
                if (IsoLog.on() && before != null && !blocks.blocksDiffer(before) && !blocks.sameModels(before)) {
                    IsoLog.log("MODELS_DIFFER " + cx + "," + cz + " " + blocks.modelDiff(before));
                }
                if (!force && blocks.sameAs(before)) {
                    IsoLog.log("STORE_SKIPPED " + cx + "," + cz + " same as stored");
                    return;
                }
                if (!force && mayBeNoise
                    && blocks.onlyNoiseChanged(before)
                    && System.currentTimeMillis() - dimension.store.time(cx, cz) < NOISE_STORE_MS) {
                    // Fluids flowing or drawing back, leaves, light: the stored copy stays a while longer. Its
                    // signature goes back (the render thread took this copy's): the next copy alike isn't taken
                    // for stored, and is stored once the time is up.
                    writerResults.add(new long[] { dimensionId, key, NOISE, before.signature() });
                    IsoLog.noise(cx, cz, "writer", 0);
                    return;
                }
                int[] box = blocks.changedBox(before);
                if (!dimension.store.put(cx, cz, blocks, timing, box)) {
                    failed = true;
                    return;
                }
                if (timing[5] != 0) {
                    writerResults.add(new long[] { dimensionId, key, STORED, 0 });
                }
                if (timing[5] != 0 && before != null) {
                    IsoLog.chunkDiff(cx, cz, trace, before, blocks);
                }
            } catch (RuntimeException e) {
                failed = true;
                WayFarMap.LOG.warn("Could not store chunk blocks for the 3D map", e);
                IsoLog.log("STORE_FAILED " + cx + "," + cz + " " + e);
            } finally {
                if (failed) {
                    dimension.failedStores.add(key);
                    writerResults.add(new long[] { dimensionId, key, RETRY, 0 });
                } else {
                    dimension.failedStores.remove(key);
                }
                IsoLog.stored(trace, cx, cz, 0, timing);
            }
        });
    }

    /**
     * Has the writer work out the signature of the chunk's stored copy (reading it may take the disk), if all its
     * models were made; the chunk then comes back to the queue.
     */
    private void checkStored(Dimension dimension, long key) {
        int cx = (int) (key >> 32), cz = (int) key;
        writer.submit(() -> {
            long signature = NO_SIGNATURE;
            try {
                ChunkBlocks stored = dimension.store.chunk(cx, cz);
                if (stored != null && !stored.modelsPending) {
                    signature = stored.signature();
                    // Before the signature: the render thread reads both once the chunk is back in its queue.
                    storedQuietSignatures.put(key, stored.quietSignature());
                }
            } catch (RuntimeException e) {
                WayFarMap.LOG.debug("Could not read the stored 3D map chunk", e);
            } finally {
                if (storedSignatures.size() > 100_000) {
                    storedSignatures.clear();
                    storedQuietSignatures.clear();
                }
                storedSignatures.put(key, signature);
                checked.add(key);
            }
        });
    }

    /**
     * Remembers which chunks around this one are missing, and, the first time it is copied (it just arrived), copies
     * again the chunks around it that were copied without it.
     */
    private void updateNeighbours(World world, Chunk chunk, long key, boolean first) {
        int missing = 0;
        for (int i = 0; i < AROUND.length; i++) {
            int cx = chunk.xPosition + AROUND[i][0], cz = chunk.zPosition + AROUND[i][1];
            boolean ready = ChunkScanner.isChunkReady(world, cx, cz);
            if (!ready) {
                missing |= 1 << i;
                continue;
            }
            if (!first) {
                continue;
            }
            long other = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
            Integer otherMissing = partial.get(other);
            // This chunk lies at AROUND[7 - i] from the other one.
            if (otherMissing != null && (otherMissing & 1 << (7 - i)) != 0 && !freshQueue.contains(other)) {
                captureQueue.add(other);
                IsoLog.queued(cx, cz, "neighbour", "again", freshQueue.size(), captureQueue.size());
            }
        }
        if (missing != 0) {
            if (partial.size() > 50_000) {
                partial.clear();
            }
            partial.put(key, missing);
        } else {
            partial.remove(key);
        }
    }

    @Override
    public void chunkChanged(BlockStore store, int chunkX, int chunkZ, int top, int[] box, boolean added) {
        // The 3D map looks at the stored blocks itself each frame (FreeView).
    }

    /**
     * Deletes chunks from the 3D map of a dimension: their recorded blocks are forgotten and the tiles over them drawn
     * again. Chunks still loaded around the player are recorded again as the flat map maps them anew. Render thread.
     *
     * @param chunks packed as {@code x << 32 | z & 0xFFFFFFFF}
     */
    public void deleteChunks(int dimensionId, Collection<Long> chunks) {
        Dimension dimension = dimension(dimensionId);
        if (dimension == null || writer == null || chunks.isEmpty()) {
            return;
        }
        if (dimensionId == lastCaptureDimension) {
            // Copied anew when next seen, not skipped as unchanged.
            for (long key : chunks) {
                lastCapture.remove(key);
                signatures.remove(key);
                quietSignatures.remove(key);
                storedAt.remove(key);
                noisy.remove(key);
                storedSignatures.remove(key);
                storedQuietSignatures.remove(key);
                partial.remove(key);
                unfinished.remove(key);
            }
        }
        List<Long> list = new ArrayList<>(chunks);
        writer.submit(() -> {
            int removed = 0;
            for (long key : list) {
                // Looked at just before it was deleted: that copy is gone.
                storedSignatures.remove(key);
                storedQuietSignatures.remove(key);
                try {
                    if (dimension.store.remove((int) (key >> 32), (int) (long) key)) {
                        removed++;
                    }
                    dimension.failedStores.remove(key);
                } catch (RuntimeException e) {
                    WayFarMap.LOG.warn("Could not delete a chunk from the 3D map", e);
                }
            }
            IsoLog.log("DELETE_CHUNKS dim=" + dimensionId + " asked=" + list.size() + " removed=" + removed);
        });
    }

    /** Whether the 3D map of the dimension has the chunk's blocks (false while no world is open). Render thread. */
    public boolean hasChunk(int dimensionId, int chunkX, int chunkZ) {
        Dimension dimension = dimension(dimensionId);
        return dimension != null && dimension.store.top(chunkX, chunkZ) >= 0;
    }

    /** Whether the 3D map of the dimension has any chunk of the region. Render thread. */
    public boolean hasRegion(int dimensionId, int rx, int rz) {
        Dimension dimension = dimension(dimensionId);
        return dimension != null && dimension.store.anyInRegion(rx, rz);
    }

    /** Starts writing the changed block files in the background. */
    public Future<?> save() {
        if (writer == null) {
            return null;
        }
        // The writer encodes captured chunks. The saver must not snapshot their stores before it gets that far.
        return saver.submit(saveTask(writer.submit(() -> {})));
    }

    /** Resource packs changed: blocks look different. */
    public void onResourcesReloaded() {
        FreeView.INSTANCE.reset();
    }

    /** Chunks waiting to be copied for the 3D map (render thread). */
    public int chunksQueued() {
        return freshQueue.size() + captureQueue.size() + parked.size() + (inProgress != null ? 1 : 0);
    }
}
