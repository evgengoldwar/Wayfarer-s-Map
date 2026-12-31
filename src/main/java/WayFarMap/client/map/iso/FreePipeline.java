package WayFarMap.client.map.iso;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;

import WayFarMap.Config;
import WayFarMap.WayFarMap;

/**
 * How the free 3D view's drawings get made, for one dimension's recorded blocks: one loader thread reads and unpacks
 * whole regions (32x32 chunks), the only one touching the region files for the view; a pool of builders does all the
 * work on the unpacked blocks (the chunks' columns, the drawings up close and from afar) and never waits on the disk.
 *
 * <p>
 * The loader takes the view's plan (what to build, most urgent first), works out which regions each job needs (a
 * chunk drawn block by block reads the chunks around it, so one at a region's edge needs the next region too; a tile
 * from afar needs its chunks' columns), loads the regions in that order within a memory budget, and hands the jobs
 * that can be done to the builders, grouped by region, the most urgent region first. Builders take the next job of the
 * most urgent region themselves (one job one builder, taken atomically); a job that turns out not to be ready is put
 * back, never waited for. Unpacked chunks are shared by reference and never changed once handed out: a chunk recorded
 * again is unpacked anew and replaces the old one.
 */
final class FreePipeline {

    static final int NEAR = 0, TILE = 1, COLUMNS = 2;
    private static final int CHUNKS = 32;

    /** Spread each 4x4 neighbourhood over all sixteen decode locks, including chunks in the same column. */
    static int decodeStripe(int index) {
        return (index & 3) | ((index >>> 5) & 3) << 2;
    }

    /** A chunk drawn block by block reads at most this many regions (the 3x3 chunks around it). */
    private static final int MIN_REGIONS = 4;
    /** Regions known to have no blocks kept as such at most (they cost no memory but a little bookkeeping). */
    private static final int MAX_EMPTY = 8192;
    private static final boolean LOG = Boolean.getBoolean("wayfarmap.pipelineLog");
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory
        .getThreadMXBean();

    // ---------------------------------------------------------------- jobs

    /** A job of the plan: what to build, where, how urgent (lower first). */
    static final class Job {

        final int kind, level, x, z;
        final long priority, hash, id;

        Job(int kind, int level, int x, int z, long priority, long hash) {
            this.kind = kind;
            this.level = level;
            this.x = x;
            this.z = z;
            this.priority = priority;
            this.hash = hash;
            this.id = id(kind, level, x, z);
        }

        static long id(long kind, long level, long x, long z) {
            return kind << 61 | level << 57 | (x & 0xFFFFFFFL) << 28 | z & 0xFFFFFFFL;
        }
    }

    /** The jobs of one region (or one tile) ready to be built: taken one by one by whichever builder is free. */
    private static final class Batch {

        final long priority;
        final Job[] jobs;
        final AtomicInteger next = new AtomicInteger();

        Batch(long priority, Job[] jobs) {
            this.priority = priority;
            this.jobs = jobs;
        }
    }

    /** Does a job on a builder thread (the view's side of it). */
    interface Runner {

        /** Builds the job; {@link FreeAccess.NotReady} if something it needs isn't in memory. */
        void run(Job job, Worker worker);
    }

    // ---------------------------------------------------------------- unpacked regions

    /**
     * One version of a region's chunks, never changed once made but for unpacking: each chunk is unpacked when first
     * read, by whichever thread reads it (the builders, side by side), not the whole region by the loader alone.
     */
    final class Snapshot {

        final long[] times;
        /** The chunks unpacked so far. */
        private final AtomicReferenceArray<ChunkBlocks> blocks;
        /** The packed chunks not unpacked yet (null once unpacked). */
        private final byte[][] blobs;
        private final int[] sizes;
        // A builder finishing an old snapshot can only adjust that snapshot's own weight.
        final AtomicLong ints = new AtomicLong();
        volatile Unpacked owner;
        private final Object[] locks = new Object[16];

        Snapshot(long[] times, ChunkBlocks[] blocks, byte[][] blobs, int[] sizes) {
            this.times = times;
            this.blocks = new AtomicReferenceArray<>(blocks);
            this.blobs = blobs;
            this.sizes = sizes;
            long total = 0;
            for (int i = 0; i < sizes.length; i++) {
                total += weight(i);
            }
            ints.set(total);
            for (int i = 0; i < locks.length; i++) {
                locks[i] = new Object();
            }
        }

        /** The chunk at index {@code i}, unpacked now if it isn't yet; null if it has no blocks. */
        ChunkBlocks get(int i) {
            if (times[i] == 0) {
                return null;
            }
            ChunkBlocks b = blocks.get(i);
            if (b != null) {
                return b;
            }
            synchronized (locks[decodeStripe(i)]) {
                b = blocks.get(i);
                if (b != null || blobs[i] == null) {
                    return b;
                }
                byte[] blob = blobs[i];
                int cx = (owner == null ? 0 : owner.rx << 5) + (i & 31);
                int cz = (owner == null ? 0 : owner.rz << 5) + (i >> 5);
                b = decode(blob, cx, cz, times[i]);
                blocks.set(i, b);
                blobs[i] = null;
                long change = (b == null ? 0 : b.weight()) - sizes[i];
                ints.addAndGet(change);
                return b;
            }
        }

        /** A copy to change (the same chunks, unpacked or not). */
        Snapshot copy(long[] newTimes) {
            synchronized (this) {
                ChunkBlocks[] b = new ChunkBlocks[blocks.length()];
                byte[][] p = new byte[blobs.length][];
                for (int i = 0; i < b.length; i++) {
                    synchronized (locks[decodeStripe(i)]) {
                        b[i] = blocks.get(i);
                        p[i] = blobs[i];
                    }
                }
                return new Snapshot(newTimes, b, p, sizes.clone());
            }
        }

        /** Ints in memory of chunk {@code i}: actual once unpacked, otherwise estimated. */
        private long weight(int i) {
            // Called before publication, or under the chunk lock.
            return blocks.get(i) != null ? blocks.get(i)
                .weight() : blobs[i] != null ? sizes[i] : 0;
        }

        void set(int i, byte[] blob, int size) {
            synchronized (locks[decodeStripe(i)]) {
                ints.addAndGet(size - weight(i));
                blocks.set(i, null);
                blobs[i] = blob;
                sizes[i] = size;
            }
        }
    }

    /** A region unpacked whole, shared by every builder. */
    static final class Unpacked {

        final int rx, rz;
        final boolean empty;
        volatile Snapshot data;
        /** Builders using it now; -1 once dropped (it can't be used any more). */
        final AtomicInteger users = new AtomicInteger();
        volatile long lastUsed = System.nanoTime();

        Unpacked(int rx, int rz, boolean empty, Snapshot data) {
            this.rx = rx;
            this.rz = rz;
            this.empty = empty;
            this.data = data;
            if (!empty) {
                data.owner = this;
            }
        }

        boolean pin() {
            while (true) {
                int u = users.get();
                if (u < 0) {
                    return false;
                }
                if (users.compareAndSet(u, u + 1)) {
                    lastUsed = System.nanoTime();
                    return true;
                }
            }
        }

        void unpin() {
            users.decrementAndGet();
        }
    }

    // ---------------------------------------------------------------- the chunks' columns

    /** The chunks' columns kept, the least recently used dropped past the budget. Any thread. */
    final class Columns {

        private final LinkedHashMap<Long, FreeColumns> map = new LinkedHashMap<>(1024, 0.75f, true);
        private final ReentrantLock lock = new ReentrantLock();
        private long bytes;
        /** Changes each time columns are added: tiles waiting for columns are looked at again. */
        final AtomicLong version = new AtomicLong();

        private void lock() {
            if (!lock.tryLock()) {
                long start = System.nanoTime();
                lock.lock();
                lockWaitNanos.addAndGet(System.nanoTime() - start);
            }
        }

        FreeColumns get(long key) {
            lock();
            try {
                return map.get(key);
            } finally {
                lock.unlock();
            }
        }

        void put(long key, FreeColumns c) {
            lock();
            try {
                FreeColumns old = map.put(key, c);
                if (old != null) {
                    bytes -= old.bytes();
                    if (old.time == c.time) {
                        repeatedColumns.incrementAndGet();
                    }
                }
                bytes += c.bytes();
                Iterator<FreeColumns> it = map.values()
                    .iterator();
                while (bytes > columnsBudget && it.hasNext()) {
                    bytes -= it.next()
                        .bytes();
                    it.remove();
                }
            } finally {
                lock.unlock();
            }
            version.incrementAndGet();
            changed = true;
            if (persistent) {
                cache.remember((int) (key >> 32), (int) key, c);
            }
        }

        long bytes() {
            lock();
            try {
                return bytes;
            } finally {
                lock.unlock();
            }
        }
    }

    // ---------------------------------------------------------------- state

    final BlockStore store;
    final int generation;
    private final FreeBlocks.Colors colors = FreeBlocks.colors();
    final Columns columns = new Columns();
    /** The chunks' columns on disk, for the view from afar after a restart. */
    final FreeColumnsCache cache;
    private final long columnsBudget;
    private final Runner runner;
    private volatile boolean closed;

    /** All zero times, so get() never decodes a chunk or needs an owner. */
    private final Snapshot emptySnapshot = new Snapshot(
        new long[CHUNKS * CHUNKS],
        new ChunkBlocks[0],
        new byte[0][],
        new int[0]);
    private final ConcurrentHashMap<Long, Unpacked> resident = new ConcurrentHashMap<>();
    private final AtomicInteger residentCount = new AtomicInteger();

    /** The plan as the view last gave it, and how many times it was given. */
    private volatile List<long[]> plan = new ArrayList<>();
    private final AtomicLong planVersion = new AtomicLong();
    /** Regions whose chunk lists the view asked for (it doesn't read files itself), by when asked. */
    private final Set<Long> headersWanted = ConcurrentHashMap.newKeySet();
    private final FreeRegionRetries retries = new FreeRegionRetries();
    /** Regions the view read from (picking, the game's renderers) without them being in memory. */
    private final Set<Long> softWanted = ConcurrentHashMap.newKeySet();
    /** Jobs taken or waiting for the view to take their result: none is done twice at once. */
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private volatile Batch[] ready = new Batch[0];
    private volatile int readyJobs;
    /** Jobs of the plan waiting for regions, chunk lists or columns (none ready for them yet). */
    private volatile int blockedJobs;
    /** Builders wait on it for jobs; the loader on its own for changes. */
    private final Object signal = new Object(), loaderSignal = new Object();
    private volatile boolean changed = true;

    private static final Map<File, Thread> WRITERS = new ConcurrentHashMap<>();
    private final File directory;
    private final boolean persistent;
    private Thread loader;
    private final List<Worker> workers = new ArrayList<>();

    /** A tile's columns as last looked at: which are missing, worked out again once columns are added. */
    private static final class TileWait {

        long columnsVersion = -1, planVersion = -1;
        long checked;
        int[] missing = new int[0];
        boolean headersMissing;
    }

    private final Map<Long, TileWait> tileWaits = new HashMap<>();

    FreePipeline(BlockStore store, Runner runner, long columnsBudget) {
        // Throughput benchmarks run alongside the live view: they may read its files, never publish their own.
        this(store, runner, columnsBudget, 0, false);
    }

    FreePipeline(BlockStore store, Runner runner, long columnsBudget, int generation) {
        this(store, runner, columnsBudget, generation, true);
    }

    private FreePipeline(BlockStore store, Runner runner, long columnsBudget, int generation, boolean persistent) {
        this.persistent = persistent;
        this.generation = generation;
        this.store = store;
        this.runner = runner;
        this.columnsBudget = columnsBudget;
        this.directory = new File(
            store.directory()
                .getParentFile(),
            "columns").getAbsoluteFile();
        this.cache = new FreeColumnsCache(directory);
    }

    static long key(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }

    /** Memory for unpacked regions, in bytes: the setting, or a sixth of the game's memory (256 MB to 2 GB). */
    static long regionBudget() {
        if (Config.isoRegionMemoryMb > 0) {
            return (long) Config.isoRegionMemoryMb << 20;
        }
        return Math.max(
            256L << 20,
            Math.min(
                2048L << 20,
                Runtime.getRuntime()
                    .maxMemory() / 6));
    }

    /** Regions unpacked at once at most: the setting, or as many as the budget holds of typical ones. */
    static int regionLimit() {
        return Config.isoRegionsMax > 0 ? Math.max(MIN_REGIONS, Config.isoRegionsMax) : 24;
    }

    /** Builder threads: {@code -Dwayfarmap.workers}, the setting, or all cores but two (at least one). */
    static int workerCount() {
        int forced = Integer.getInteger("wayfarmap.workers", 0);
        if (forced > 0) {
            return forced;
        }
        if (Config.isoWorkers > 0) {
            return Config.isoWorkers;
        }
        return Math.max(
            1,
            Runtime.getRuntime()
                .availableProcessors() - 2);
    }

    // ---------------------------------------------------------------- the view's side (render thread)

    void start(int workerCount) {
        synchronized (WRITERS) {
            Thread previous = persistent ? WRITERS.get(directory) : null;
            loader = new Thread(() -> loadAfter(previous), "WayFarMap 3D loader");
            loader.setDaemon(true);
            loader.setPriority(Thread.MIN_PRIORITY + 2);
            if (persistent) {
                WRITERS.put(directory, loader);
            }
            loader.start();
        }
        setWorkers(workerCount);
    }

    /** Changes the number of builders (the old ones finish their job and stop). */
    synchronized void setWorkers(int count) {
        count = Math.max(1, count);
        while (workers.size() > count) {
            Worker w = workers.remove(workers.size() - 1);
            w.stop = true;
        }
        while (workers.size() < count) {
            Worker w = new Worker(workers.size() + 1);
            workers.add(w);
            w.thread.start();
        }
        wakeWorkers();
        WayFarMap.LOG.info("Free 3D view: {} builder threads, one loader", count);
    }

    synchronized int workers() {
        return workers.size();
    }

    /** Stops every thread; what they were doing is thrown away (world left, dimension changed). */
    synchronized void close() {
        closed = true;
        for (Worker w : workers) {
            w.stop = true;
        }
        workers.clear();
        wake();
        wakeWorkers();
        resident.clear();
        residentCount.set(0);
    }

    /** The jobs wanted now, most urgent first: {kind, level, x, z, priority[, hash]}. */
    void setPlan(List<long[]> wanted) {
        // The list is ordered and immutable after publication. A visible chunk can also occur in prefetch.
        Map<Long, long[]> index = new HashMap<>(wanted.size() * 4 / 3 + 1);
        for (long[] w : wanted) {
            index.putIfAbsent(Job.id(w[0], w[1], w[2], w[3]), w);
        }
        requested = index;
        doneSincePlan.clear();
        plan = wanted;
        planVersion.incrementAndGet();
        changed = true;
        wake();
    }

    private static final long QUEUE_BYTES = 64L << 20;
    private final AtomicLong queuedBytes = new AtomicLong();
    private final ConcurrentLinkedQueue<Finished> results = new ConcurrentLinkedQueue<>();

    private static final class Finished {

        final Job job;
        final Object mesh;
        final long bytes;

        Finished(Job job, Object mesh, long bytes) {
            this.job = job;
            this.mesh = mesh;
            this.bytes = bytes;
        }
    }

    private volatile Map<Long, long[]> requested = new HashMap<>(), prefetched = new HashMap<>();

    void rememberPrefetch(List<long[]> wanted) {
        Map<Long, long[]> next = new HashMap<>();
        for (long[] w : wanted) {
            if (w[4] >= 8_000_000L && w[0] != COLUMNS) {
                next.putIfAbsent(Job.id(w[0], w[1], w[2], w[3]), w);
            }
        }
        prefetched = next;
    }

    /** Recheck a completed job against the current camera. An explicit request supersedes an older prefetch. */
    private long priority(Job job) {
        long[] request = requested.get(job.id);
        if (request == null) {
            request = prefetched.get(job.id);
        }
        return request != null && job.hash == (request.length > 5 ? request[5] : 0) ? request[4] : -1;
    }

    void finish(Job job, Object mesh, long bytes) {
        if (closed || priority(job) < 0) {
            done(job.id);
            return;
        }
        queuedBytes.addAndGet(bytes);
        results.add(new Finished(job, mesh, bytes));
    }

    /** Render thread only. Keep the original completion order so even distant jobs eventually get a turn. */
    private final List<Finished> waiting = new ArrayList<>();
    private int delivered;

    private void release(Finished f) {
        long before = queuedBytes.getAndAdd(-f.bytes);
        done(f.job.id);
        if (before >= QUEUE_BYTES && before - f.bytes < QUEUE_BYTES) {
            wake();
        }
    }

    /** Drain in completion order, but upload what is closest now. Every eighth upload takes the oldest result. */
    Object poll() {
        Finished f;
        while ((f = results.poll()) != null) {
            waiting.add(f);
        }
        int best = -1;
        long priority = Long.MAX_VALUE;
        boolean oldest = (delivered & 7) == 7;
        for (int i = 0; i < waiting.size(); i++) {
            f = waiting.get(i);
            long current = priority(f.job);
            if (current < 0) {
                waiting.remove(i--);
                release(f);
            } else if (best < 0 || !oldest && current < priority) {
                best = i;
                priority = current;
            }
        }
        if (best < 0) {
            return null;
        }
        delivered++;
        f = waiting.remove(best);
        release(f);
        return f.mesh;
    }

    int waiting() {
        return results.size() + waiting.size();
    }

    boolean hasResults() {
        return !results.isEmpty() || !waiting.isEmpty();
    }

    /** The view is done with a job's result: it may be built again. */
    void done(long jobId) {
        // Not built again for the plan made before its result was taken (a frame can take long): the next plan
        // asks for it again if it is still wanted.
        doneSincePlan.add(jobId);
        unclaim(jobId);
    }

    /** Jobs whose results the view took since the plan was made. */
    private final Set<Long> doneSincePlan = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Asks for the chunk list of a region the view wants to look at. */
    void wantHeader(int rx, int rz) {
        long k = key(rx, rz);
        if (retries.ready(k, System.nanoTime()) && headersWanted.add(k)) {
            changed = true;
            wake();
        }
    }

    int backlog() {
        return plan.size() + inFlight.size();
    }

    boolean idle() {
        return readyJobs == 0 && inFlight.isEmpty();
    }

    /** Wakes the builders (jobs handed out, stopping). */
    private void wakeWorkers() {
        synchronized (signal) {
            signal.notifyAll();
        }
    }

    /** Wakes the loader (something changed). */
    private void wake() {
        changed = true;
        synchronized (loaderSignal) {
            loaderSignal.notifyAll();
        }
    }

    // ---------------------------------------------------------------- reading the unpacked chunks

    /** Builders: the regions in memory only; a chunk elsewhere is {@link FreeAccess#NOT_LOADED}. */
    final FreeAccess.Source unpacked = new FreeAccess.Source() {

        @Override
        public ChunkBlocks chunk(int cx, int cz) {
            Unpacked u = resident.get(key(cx >> 5, cz >> 5));
            if (u == null) {
                return FreeAccess.NOT_LOADED;
            }
            Snapshot d = u.data;
            int i = (cz & 31) * CHUNKS + (cx & 31);
            return d.get(i);
        }

        @Override
        public long time(int cx, int cz) {
            Unpacked u = resident.get(key(cx >> 5, cz >> 5));
            if (u == null) {
                return -1;
            }
            return u.data.times[(cz & 31) * CHUNKS + (cx & 31)];
        }
    };

    /**
     * The render thread (picking, the game's renderers): the regions in memory, else chunks the store has unpacked;
     * never reads a file. A chunk not found is asked for and reads as nothing meanwhile.
     */
    final FreeAccess.Source inMemory = new FreeAccess.Source() {

        @Override
        public ChunkBlocks chunk(int cx, int cz) {
            ChunkBlocks blocks = unpacked.chunk(cx, cz);
            if (blocks != FreeAccess.NOT_LOADED) {
                return blocks;
            }
            long time = store.timeIfKnown(cx, cz);
            if (time == 0) {
                return null;
            }
            if (time > 0) {
                ChunkBlocks cached = store.chunkIfUnpacked(cx, cz);
                if (cached != null) {
                    return cached;
                }
            }
            if (softWanted.add(key(cx >> 5, cz >> 5))) {
                changed = true;
                wake();
            }
            return FreeAccess.NOT_LOADED;
        }

        @Override
        public long time(int cx, int cz) {
            long time = unpacked.time(cx, cz);
            return time >= 0 ? time : store.timeIfKnown(cx, cz);
        }
    };

    /** Pins the regions of the chunks around one (3x3); null if one isn't in memory (none stays pinned). */
    private Unpacked[] pinAround(int cx, int cz) {
        Unpacked[] pinned = new Unpacked[MIN_REGIONS];
        int n = 0;
        for (int rz = (cz - 1) >> 5; rz <= (cz + 1) >> 5; rz++) {
            for (int rx = (cx - 1) >> 5; rx <= (cx + 1) >> 5; rx++) {
                Unpacked u = resident.get(key(rx, rz));
                if (u == null || !u.pin()) {
                    for (int i = 0; i < n; i++) {
                        pinned[i].unpin();
                    }
                    return null;
                }
                pinned[n++] = u;
            }
        }
        return Arrays.copyOf(pinned, n);
    }

    /** A chunk's columns made from its unpacked region if it is in memory (a tile missing them); else null. */
    FreeColumns columnsNow(Worker worker, int cx, int cz) {
        Unpacked[] pins = pinAround(cx, cz);
        if (pins == null) {
            return null;
        }
        try {
            long time = worker.access.time(cx, cz);
            if (time <= 0) {
                return null;
            }
            FreeColumns c = columns.get(key(cx, cz));
            if (c != null && c.time == time) {
                return c;
            }
            worker.access.limit(48);
            ChunkBlocks blocks = worker.access.chunk(cx, cz);
            if (blocks == null) {
                return columnsAt(cx, cz, time);
            }
            c = FreeColumns.build(worker.access, blocks, cx, cz, time);
            columns.put(key(cx, cz), c);
            columnsBuilt.incrementAndGet();
            return c;
        } finally {
            for (Unpacked u : pins) {
                u.unpin();
            }
        }
    }

    // ---------------------------------------------------------------- the builders

    private static final int MAX_ATTEMPTS = 3;

    private static final class Failures {

        final long revision;
        final int count;

        Failures(long revision, int count) {
            this.revision = revision;
            this.count = count;
        }
    }

    private final Map<Long, Failures> failures = new ConcurrentHashMap<>();

    private long revision(Job job) {
        return job.kind == TILE ? job.hash : store.timeIfKnown(job.x, job.z);
    }

    boolean unavailable(int rx, int rz) {
        return retries.unavailable(key(rx, rz));
    }

    boolean exhausted(int kind, int level, int x, int z, long revision) {
        Failures f = failures.get(Job.id(kind, level, x, z));
        return f != null && f.count >= MAX_ATTEMPTS && f.revision == revision;
    }

    /** Keep retrying unavailable files, but do not hold up the current picture indefinitely. */
    boolean regionsAvailable(int level, int x, int z) {
        if (retries.hasFailures()) {
            int side = level == 0 ? 1 : FreeLod.tileChunks(level);
            // Match chunkReady/tileReady: the area and the ring of neighbouring chunks.
            for (int rz = (z * side - 1) >> 5; rz <= ((z + 1) * side) >> 5; rz++) {
                for (int rx = (x * side - 1) >> 5; rx <= ((x + 1) * side) >> 5; rx++) {
                    if (unavailable(rx, rz)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean exhausted(Job job) {
        Failures f = failures.get(job.id);
        return f != null && f.count >= MAX_ATTEMPTS && f.revision == revision(job);
    }

    final class Worker {

        FreePipeline pipeline() {
            return FreePipeline.this;
        }

        final int number;
        final Thread thread;
        volatile boolean stop;
        final FreeAccess access = new FreeAccess(store, unpacked, true);
        final FreeMesher mesher = new FreeMesher(access);
        final FreeLod lod = new FreeLod();
        final AtomicLong busyNanos = new AtomicLong(), idleNoWork = new AtomicLong(), idleWaiting = new AtomicLong();
        final AtomicLong jobs = new AtomicLong();
        /** Processor time of the thread while busy, nanos (where the JVM measures it). */
        final AtomicLong cpuNanos = new AtomicLong();

        Worker(int number) {
            this.number = number;
            thread = new Thread(() -> FreeBlocks.withColors(colors, this::work), "WayFarMap 3D builder " + number);
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY + 1);
        }

        private void work() {
            while (!stop && !closed) {
                Job job = take(this);
                if (job == null) {
                    continue;
                }
                long start = System.nanoTime();
                long cpuStart = CPU.isCurrentThreadCpuTimeSupported() ? CPU.getCurrentThreadCpuTime() : 0;
                Unpacked[] pins = null;
                boolean finished = false;
                long time = revision(job);
                try {
                    if (job.kind != TILE) {
                        pins = pinAround(job.x, job.z);
                        if (pins == null) {
                            throw new FreeAccess.NotReady(job.x, job.z);
                        }
                    }
                    access.forget();
                    runner.run(job, this);
                    failures.remove(job.id);
                    finished = true;
                    jobs.incrementAndGet();
                    built[job.kind].incrementAndGet();
                } catch (FreeAccess.NotReady e) {
                    deferred.incrementAndGet();
                    unclaim(job.id);
                    changed = true;
                    wake();
                } catch (Throwable t) {
                    Failures f = failures.compute(
                        job.id,
                        (k, old) -> new Failures(time, old == null || old.revision != time ? 1 : old.count + 1));
                    if (f.count == 1) {
                        WayFarMap.LOG
                            .warn("Free 3D view: building {} {} {} failed at {}", job.kind, job.x, job.z, time, t);
                    }
                    unclaim(job.id);
                } finally {
                    if (pins != null) {
                        for (Unpacked u : pins) {
                            u.unpin();
                        }
                    }
                    access.forget();
                    if (finished && job.kind == COLUMNS) {
                        unclaim(job.id);
                    }
                    busyNanos.addAndGet(System.nanoTime() - start);
                    if (cpuStart > 0) {
                        cpuNanos.addAndGet(CPU.getCurrentThreadCpuTime() - cpuStart);
                    }
                }
            }
        }
    }

    // A burst of far meshes can hold back an updated central chunk for seconds. Allow at most one
    // extra job for the camera's 3x3 square, counting both construction and waiting for upload.
    private final AtomicLong centralJob = new AtomicLong(-1L);

    boolean claim(Job job) {
        boolean full = job.kind != COLUMNS && queuedBytes.get() >= QUEUE_BYTES;
        if (full && (job.kind != NEAR || job.priority > 2 || centralJob.get() != -1)) {
            return false;
        }
        if (!inFlight.add(job.id)) {
            return false;
        }
        if (full && !centralJob.compareAndSet(-1, job.id)) {
            inFlight.remove(job.id);
            return false;
        }
        return true;
    }

    void unclaim(long id) {
        centralJob.compareAndSet(id, -1);
        inFlight.remove(id);
    }

    /** The next job of the most urgent region; waits (counted as idle) if there is none. Builder threads. */
    private Job take(Worker worker) {
        Batch[] batches = ready;
        for (Batch batch : batches) {
            while (true) {
                int i = batch.next.getAndIncrement();
                if (i >= batch.jobs.length) {
                    break;
                }
                Job job = batch.jobs[i];
                if (claim(job)) {
                    // A previous attempt could have failed while this batch was being published.
                    if (exhausted(job)) {
                        unclaim(job.id);
                        continue;
                    }
                    return job;
                }
            }
        }
        long start = System.nanoTime();
        boolean waiting = blockedJobs > 0;
        synchronized (signal) {
            if (ready == batches && !worker.stop && !closed) {
                try {
                    signal.wait(50);
                } catch (InterruptedException e) {
                    worker.stop = true;
                }
            }
        }
        (waiting ? worker.idleWaiting : worker.idleNoWork).addAndGet(System.nanoTime() - start);
        return null;
    }

    // ---------------------------------------------------------------- the loader

    /** Join on the new loader thread. The screen can redraw while the old loader flushes its cache. */
    private void loadAfter(Thread previous) {
        try {
            if (previous != null) {
                previous.join();
            }
            load();
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
        } finally {
            WRITERS.remove(directory, Thread.currentThread());
        }
    }

    private void load() {
        long lastLog = System.nanoTime();
        int pass = 0;
        while (!closed) {
            long start = System.nanoTime();
            try {
                if (changed) {
                    changed = false;
                    loadHeaders(start + 20_000_000L);
                    refresh(pass++ % 10 == 0);
                    List<long[]> wanted = plan;
                    List<Long> regions = new ArrayList<>();
                    Map<Long, Long> regionPriority = new HashMap<>();
                    publish(wanted, regions, regionPriority);
                    cache.write(false);
                    if (loadNext(regions, regionPriority)) {
                        // Its jobs at once; the next region is read while they are built.
                        changed = true;
                    }
                }
            } catch (Throwable t) {
                WayFarMap.LOG.warn("Free 3D view: loader failed", t);
            }
            loaderBusy.addAndGet(System.nanoTime() - start);
            if (LOG && System.nanoTime() - lastLog > 5_000_000_000L) {
                lastLog = System.nanoTime();
                WayFarMap.LOG.info("Free 3D view: {}", line());
            }
            if (!closed) {
                synchronized (loaderSignal) {
                    if (!changed && !closed) {
                        try {
                            loaderSignal.wait(100);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
                // Now and then anyway (chunks recorded meanwhile); and not more often than every few ms, so the many
                // small changes (columns made) are looked at together.
                changed = true;
                long rest = 4_000_000L - (System.nanoTime() - start);
                if (rest > 0) {
                    try {
                        Thread.sleep(rest / 1_000_000L, (int) (rest % 1_000_000L));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }
        // Left (world, dimension): what was made is kept.
        cache.write(true);
    }

    /** Reads the chunk lists asked for, until the deadline. */
    private void loadHeaders(long deadline) {
        Iterator<Long> it = headersWanted.iterator();
        while (it.hasNext() && System.nanoTime() < deadline) {
            long k = it.next();
            it.remove();
            int rx = (int) (k >> 32), rz = (int) k;
            if (!store.headerKnown(rx, rz) && retries.ready(k, System.nanoTime())) {
                long start = System.nanoTime();
                store.loadHeader(rx, rz);
                if (store.headerKnown(rx, rz)) {
                    retries.succeeded(k);
                } else {
                    retries.failed(k, System.nanoTime());
                }
                headerNanos.addAndGet(System.nanoTime() - start);
                headersRead.incrementAndGet();
            }
        }
        if (!headersWanted.isEmpty()) {
            changed = true;
        }
    }

    /** Unpacks again the chunks recorded since their region was unpacked; forgets empty regions that got blocks. */
    private void refresh(boolean empties) {
        for (Unpacked u : resident.values()) {
            long k = key(u.rx, u.rz);
            if (!retries.ready(k, System.nanoTime())) {
                continue;
            }
            if (u.empty) {
                if (empties && store.anyInRegion(u.rx, u.rz)) {
                    drop(u);
                }
                continue;
            }
            Snapshot d = u.data;
            long[] times = null;
            Snapshot fresh = null;
            int[] sizes = null;
            for (int i = 0; i < CHUNKS * CHUNKS; i++) {
                int cx = (u.rx << 5) + (i & 31), cz = (u.rz << 5) + (i >> 5);
                long now = store.timeIfKnown(cx, cz);
                if (now < 0 || now == d.times[i]) {
                    continue;
                }
                Object[] got = store.chunkBlob(cx, cz);
                if (got == null) {
                    retries.failed(k, System.nanoTime());
                    break; // Keep the old snapshot while the file is unavailable.
                }
                retries.succeeded(k);
                if (fresh == null) {
                    times = d.times.clone();
                    fresh = d.copy(times);
                    sizes = store.estimatedInts(u.rx, u.rz);
                }
                long time = (Long) got[0];
                byte[] blob = (byte[]) got[1];
                times[i] = blob == null ? 0 : time;
                fresh.set(i, blob, blob == null ? 0 : Math.max(sizes[i], blob.length / 4));
                chunksRefreshed.incrementAndGet();
            }
            if (fresh != null) {
                fresh.owner = u;
                u.data = fresh;
            }
        }
    }

    /**
     * Works out what each job of the plan needs, hands the ones that can be done to the builders (grouped by
     * region, most urgent first), and lists the regions still needed, most urgent first.
     */
    private void publish(List<long[]> wanted, List<Long> regions, Map<Long, Long> regionPriority) {
        Map<Long, List<Job>> byRegion = new LinkedHashMap<>();
        List<Batch> tiles = new ArrayList<>();
        Set<Long> seen = new java.util.HashSet<>();
        int blocked = 0;
        long now = System.nanoTime();
        long version = planVersion.get();
        Set<Long> tilesNow = new java.util.HashSet<>();
        for (long[] w : wanted) {
            Job job = new Job((int) w[0], (int) w[1], (int) w[2], (int) w[3], w[4], w.length > 5 ? w[5] : 0);
            if (!seen.add(job.id) || inFlight.contains(job.id) || doneSincePlan.contains(job.id) || exhausted(job)) {
                continue;
            }
            if (job.kind == TILE) {
                tilesNow.add(job.id);
                if (!tileReady(job, now, version, seen, byRegion, regions, regionPriority)) {
                    blocked++;
                    continue;
                }
                tiles.add(new Batch(job.priority, new Job[] { job }));
                continue;
            }
            if (job.kind == COLUMNS && (hasColumns(job.x, job.z) || inFlight.contains(Job.id(NEAR, 0, job.x, job.z)))) {
                // Made, or being made with the chunk's drawing.
                continue;
            }
            if (!chunkReady(job, byRegion, regions, regionPriority)) {
                blocked++;
            }
        }
        tileWaits.keySet()
            .retainAll(tilesNow);
        // Regions the view read from without them in memory: after all the rest.
        for (Iterator<Long> it = softWanted.iterator(); it.hasNext();) {
            long k = it.next();
            it.remove();
            if (!resident.containsKey(k) && !regionPriority.containsKey(k)) {
                regions.add(k);
                regionPriority.put(k, Long.MAX_VALUE / 2);
            }
        }
        List<Batch> batches = new ArrayList<>(tiles);
        int count = tiles.size();
        for (List<Job> jobs : byRegion.values()) {
            batches.add(new Batch(jobs.get(0).priority, jobs.toArray(new Job[0])));
            count += jobs.size();
        }
        batches.sort((a, b) -> Long.compare(a.priority, b.priority));
        blockedJobs = blocked;
        readyJobs = count;
        ready = batches.toArray(new Batch[0]);
        if (!batches.isEmpty()) {
            wakeWorkers();
        }
    }

    private boolean hasColumns(int cx, int cz) {
        long time = store.timeIfKnown(cx, cz);
        if (time <= 0) {
            return time == 0;
        }
        return columnsAt(cx, cz, time) != null;
    }

    /** Decode failures outlive the region and column LRUs, but only for the failed revision. */
    private final Map<Long, Long> failedDecodes = new ConcurrentHashMap<>();

    FreeColumns columnsAt(int cx, int cz, long time) {
        long k = key(cx, cz);
        FreeColumns c = columns.get(k);
        if (c != null && c.time == time) {
            return c;
        }
        Long failed = failedDecodes.get(k);
        if (failed == null || failed != time) {
            return null;
        }
        c = FreeColumns.empty(time);
        columns.put(k, c);
        return c;
    }

    /**
     * A job on one chunk (drawn block by block, or its columns): ready if the regions of the chunks around it are in
     * memory; else they are wanted (their chunk lists first).
     */
    private boolean chunkReady(Job job, Map<Long, List<Job>> byRegion, List<Long> regions,
        Map<Long, Long> regionPriority) {
        boolean ready = true;
        for (int rz = (job.z - 1) >> 5; rz <= (job.z + 1) >> 5; rz++) {
            for (int rx = (job.x - 1) >> 5; rx <= (job.x + 1) >> 5; rx++) {
                if (!regionThere(rx, rz, job.priority, regions, regionPriority)) {
                    ready = false;
                }
            }
        }
        if (ready) {
            byRegion.computeIfAbsent(key(job.x >> 5, job.z >> 5), k -> new ArrayList<>())
                .add(job);
        }
        return ready;
    }

    /** Whether the region is in memory (or known to have no blocks); if not, it is wanted. */
    private boolean regionThere(int rx, int rz, long priority, List<Long> regions, Map<Long, Long> regionPriority) {
        long k = key(rx, rz);
        Unpacked u = resident.get(k);
        if (u != null) {
            // Wanted still: kept before regions no job needs when room is made.
            if (!u.empty) {
                Long had = regionPriority.get(k);
                if (had == null || priority < had) {
                    regionPriority.put(k, priority);
                }
            }
            return true;
        }
        if (!store.headerKnown(rx, rz)) {
            wantHeader(rx, rz);
            return false;
        }
        if (!store.anyInRegion(rx, rz)) {
            // No blocks there: nothing to read, no memory taken.
            if (resident.size() > MAX_EMPTY + residentCount.get()) {
                resident.values()
                    .removeIf(e -> e.empty);
            }
            resident.put(k, new Unpacked(rx, rz, true, emptySnapshot));
            return true;
        }
        Long had = regionPriority.get(k);
        if (had == null) {
            regions.add(k);
            regionPriority.put(k, priority);
        } else if (priority < had) {
            regionPriority.put(k, priority);
        }
        return false;
    }

    /**
     * A tile from afar: ready once the columns of its chunks and of the ring around it are made as they are now;
     * the missing ones become jobs (as urgent as the tile). Looked at again only once columns were added.
     */
    private boolean tileReady(Job job, long now, long version, Set<Long> seen, Map<Long, List<Job>> byRegion,
        List<Long> regions, Map<Long, Long> regionPriority) {
        TileWait wait = tileWaits.computeIfAbsent(job.id, k -> new TileWait());
        long columnsVersion = columns.version.get();
        boolean recheck = wait.columnsVersion != columnsVersion
            && (now - wait.checked > 100_000_000L || wait.missing.length < 64 || wait.planVersion != version);
        if (wait.columnsVersion < 0 || recheck || wait.headersMissing) {
            wait.columnsVersion = columnsVersion;
            wait.planVersion = version;
            wait.checked = now;
            wait.headersMissing = false;
            int chunks = FreeLod.tileChunks(job.level);
            int cx0 = job.x * chunks - 1, cz0 = job.z * chunks - 1, side = chunks + 2;
            int[] missing = new int[64];
            int count = 0;
            for (int rz = cz0 >> 5; rz <= (cz0 + side - 1) >> 5; rz++) {
                for (int rx = cx0 >> 5; rx <= (cx0 + side - 1) >> 5; rx++) {
                    if (!store.headerKnown(rx, rz)) {
                        wantHeader(rx, rz);
                        wait.headersMissing = true;
                        continue;
                    }
                    if (!store.anyInRegion(rx, rz)) {
                        continue;
                    }
                    int x0 = Math.max(cx0, rx << 5), x1 = Math.min(cx0 + side - 1, (rx << 5) + 31);
                    int z0 = Math.max(cz0, rz << 5), z1 = Math.min(cz0 + side - 1, (rz << 5) + 31);
                    for (int cz = z0; cz <= z1; cz++) {
                        for (int cx = x0; cx <= x1; cx++) {
                            // The ring: only the sides of the tile are read, not its corners.
                            boolean outX = cx == cx0 || cx == cx0 + side - 1, outZ = cz == cz0 || cz == cz0 + side - 1;
                            if (outX && outZ || hasColumns(cx, cz)) {
                                continue;
                            }
                            if (count + 2 > missing.length) {
                                missing = Arrays.copyOf(missing, missing.length * 2);
                            }
                            missing[count++] = cx;
                            missing[count++] = cz;
                        }
                    }
                }
            }
            wait.missing = Arrays.copyOf(missing, count);
        }
        if (wait.headersMissing) {
            return false;
        }
        boolean all = true;
        for (int i = 0; i < wait.missing.length; i += 2) {
            int cx = wait.missing[i], cz = wait.missing[i + 1];
            if (hasColumns(cx, cz)) {
                continue;
            }
            long time = store.timeIfKnown(cx, cz);
            if (time > 0) {
                // As made in an earlier game from the chunk as it is now: no need to unpack its region.
                FreeColumns kept = cache.get(cx, cz, time);
                if (kept != null) {
                    columns.put(key(cx, cz), kept);
                    continue;
                }
            }
            all = false;
            Job columnsJob = new Job(COLUMNS, 0, cx, cz, job.priority, 0);
            if (exhausted(columnsJob)) {
                // A tile cannot complete without these columns. A new tile hash enables it again.
                failures.put(job.id, new Failures(job.hash, MAX_ATTEMPTS));
                return false;
            }
            if (seen.add(columnsJob.id) && !inFlight.contains(columnsJob.id)) {
                chunkReady(columnsJob, byRegion, regions, regionPriority);
            }
        }
        return all;
    }

    /**
     * Unpacks the most urgent region wanted, making room first (regions no job wants, then the least urgent; never
     * one in use, never below what one job needs). False if none was unpacked.
     */
    private boolean loadNext(List<Long> regions, Map<Long, Long> regionPriority) {
        // A builder may have decoded a large model since the last pass, even if no more regions are needed.
        makeRoom(regionPriority, Long.MIN_VALUE, 0, 0);
        for (long k : regions) {
            if (resident.containsKey(k) || !retries.ready(k, System.nanoTime())) {
                continue;
            }
            int rx = (int) (k >> 32), rz = (int) k;
            int[] sizes = store.estimatedInts(rx, rz);
            long estimate = 0;
            for (int size : sizes) {
                estimate += size;
            }
            if (!makeRoom(regionPriority, regionPriority.get(k), 1, estimate)) {
                return false;
            }
            if (unpack(rx, rz, sizes)) {
                retries.succeeded(k);
                return true;
            }
            retries.failed(k, System.nanoTime());
        }
        return false;
    }

    private long residentInts() {
        long total = 0;
        for (Unpacked u : resident.values()) {
            if (!u.empty) {
                total += u.data.ints.get();
            }
        }
        return total;
    }

    private boolean makeRoom(Map<Long, Long> regionPriority, long priority, int incoming, long estimate) {
        long budget = regionBudget() / 4;
        int limit = regionLimit();
        // Distant tiles can request many regions at the same priority. If no job can run with the
        // current set, replace the oldest unpinned peer so the next set of columns can be built.
        boolean replacePeer = incoming > 0 && idle();
        while (residentCount.get() + incoming > limit || residentInts() + estimate > budget) {
            Unpacked victim = null;
            long victimPriority = Long.MIN_VALUE;
            for (Unpacked u : resident.values()) {
                if (u.empty || u.users.get() != 0) {
                    continue;
                }
                Long p = regionPriority.get(key(u.rx, u.rz));
                long up = p == null ? Long.MAX_VALUE : p;
                // Keep enough requested regions to build a single job at a four-region corner.
                if (up < priority || up == priority && !replacePeer
                    || p != null && residentCount.get() + incoming <= MIN_REGIONS) {
                    continue;
                }
                if (victim == null || up > victimPriority || up == victimPriority && u.lastUsed < victim.lastUsed) {
                    victim = u;
                    victimPriority = up;
                }
            }
            if (victim == null) {
                return residentCount.get() + incoming <= MIN_REGIONS;
            }
            if (!drop(victim)) {
                return false;
            }
        }
        return true;
    }

    private boolean drop(Unpacked u) {
        if (!u.users.compareAndSet(0, -1)) {
            return false;
        }
        resident.remove(key(u.rx, u.rz), u);
        if (!u.empty) {
            residentCount.decrementAndGet();
            dropped.incrementAndGet();
        }
        return true;
    }

    /**
     * Reads a region whole and hands it to the builders; its chunks are unpacked as they are read, by the builders side
     * by side (unpacking them all here, one after the other, kept the builders waiting most of the time).
     */
    private boolean unpack(int rx, int rz, int[] sizes) {
        BlockStore.RegionBlobs got = store.regionBlobs(rx, rz);
        if (got == null) {
            // Do not publish an empty region on an I/O failure; other regions can still make progress.
            return false;
        }
        long[] times = got.times.clone();
        byte[][] blobs = new byte[CHUNKS * CHUNKS][];
        int count = 0;
        for (int i = 0; i < blobs.length; i++) {
            if (times[i] == 0) {
                continue;
            }
            blobs[i] = got.blobs[i];
            if (blobs[i] == null) {
                times[i] = 0;
                continue;
            }
            sizes[i] = Math.max(sizes[i], blobs[i].length / 4);
            count++;
        }
        Unpacked u = new Unpacked(rx, rz, false, new Snapshot(times, new ChunkBlocks[CHUNKS * CHUNKS], blobs, sizes));
        long k = key(rx, rz);
        resident.put(k, u);
        residentCount.incrementAndGet();
        regionsRead.incrementAndGet();
        readNanos.addAndGet(got.readNanos);
        bytesRead.addAndGet(got.bytes);
        long hash = Arrays.hashCode(times);
        Long before = readBefore.put(k, hash);
        if (before != null && before == hash) {
            repeatedReads.incrementAndGet();
        }
        if (readBefore.size() > 65536) {
            readBefore.clear();
        }
        IsoLog.log(
            String.format(
                "PIPELINE_UNPACK r.%d.%d chunks=%d read=%.1fms mb=%.1f (packed) resident=%d/%.0fMB",
                rx,
                rz,
                count,
                got.readNanos / 1e6,
                got.bytes / 1048576.0,
                residentCount.get(),
                residentInts() * 4 / 1048576.0));
        return true;
    }

    private final Map<Long, Long> readBefore = new HashMap<>();

    private ChunkBlocks decode(byte[] blob, int cx, int cz, long time) {
        long k = key(cx, cz);
        Long failed = failedDecodes.get(k);
        if (blob == null || failed != null && failed == time) {
            return null;
        }
        long start = System.nanoTime();
        try {
            ChunkBlocks blocks = ChunkBlocks.decode(blob);
            if (failed != null) {
                failedDecodes.remove(k, failed);
            }
            chunksDecoded.incrementAndGet();
            return blocks;
        } catch (IOException | RuntimeException e) {
            Long before = failedDecodes.put(k, time);
            if (before == null || before != time) {
                IsoLog.log("DECODE_FAILED " + cx + "," + cz + " time=" + time + " " + e);
                columns.put(k, FreeColumns.empty(time));
            }
            return null;
        } finally {
            chunkDecodeNanos.addAndGet(System.nanoTime() - start);
        }
    }

    // ---------------------------------------------------------------- measures

    private final AtomicLong loaderBusy = new AtomicLong(), readNanos = new AtomicLong(),
        regionDecodeNanos = new AtomicLong(), chunkDecodeNanos = new AtomicLong(), headerNanos = new AtomicLong(),
        bytesRead = new AtomicLong(), lockWaitNanos = new AtomicLong();
    private final AtomicLong regionsRead = new AtomicLong(), chunksDecoded = new AtomicLong(),
        chunksRefreshed = new AtomicLong(), headersRead = new AtomicLong(), deferred = new AtomicLong(),
        dropped = new AtomicLong(), repeatedReads = new AtomicLong(), repeatedColumns = new AtomicLong(),
        columnsBuilt = new AtomicLong();
    private final AtomicLong[] built = { new AtomicLong(), new AtomicLong(), new AtomicLong() };
    private long lastLine = System.nanoTime();
    private long[] lastCounts = new long[4];

    /** Totals since the start: {regions read, chunks unpacked, chunks drawn block by block, columns, tiles}. */
    long[] totals() {
        return new long[] { regionsRead.get(), chunksDecoded.get(), built[NEAR].get(),
            built[COLUMNS].get() + columnsBuilt.get(), built[TILE].get() };
    }

    /** Builder time: {busy, idle with nothing to do, idle waiting for data, processor time busy}, all builders. */
    synchronized long[] workerNanos() {
        long[] out = new long[4];
        for (Worker w : workers) {
            out[0] += w.busyNanos.get();
            out[1] += w.idleNoWork.get();
            out[2] += w.idleWaiting.get();
            out[3] += w.cpuNanos.get();
        }
        return out;
    }

    /** Nanos the JVM spent collecting garbage so far. */
    static long gcNanos() {
        long ms = 0;
        for (java.lang.management.GarbageCollectorMXBean gc : java.lang.management.ManagementFactory
            .getGarbageCollectorMXBeans()) {
            ms += Math.max(0, gc.getCollectionTime());
        }
        return ms * 1_000_000L;
    }

    /** How it goes, for the log: rates since the last line, totals, each builder's share of time busy. */
    synchronized String line() {
        long now = System.nanoTime();
        double seconds = Math.max(1e-3, (now - lastLine) / 1e9);
        long[] counts = { chunksDecoded.get(), built[COLUMNS].get() + columnsBuilt.get(), built[NEAR].get(),
            built[TILE].get() };
        StringBuilder b = new StringBuilder();
        b.append(
            String.format(
                "unpacked %.0f/s, columns %.0f/s, near %.0f/s, tiles %.0f/s | regions read %d (%.1f MB, read %.0f ms,"
                    + " unpack %.0f ms, %.2f ms/chunk), headers %d (%.0f ms), refreshed %d, dropped %d | resident %d"
                    + " regions %.0f MB, columns %.0f MB, heap %d MB | ready %d, blocked %d, in flight %d, plan %d,"
                    + " deferred %d | repeats: reads %d, columns %d | columns on disk: read %d (%d files, %.0f ms),"
                    + " written %d (%d files, %.0f ms) | loader busy %.0f ms, lock wait %.1f ms |",
                (counts[0] - lastCounts[0]) / seconds,
                (counts[1] - lastCounts[1]) / seconds,
                (counts[2] - lastCounts[2]) / seconds,
                (counts[3] - lastCounts[3]) / seconds,
                regionsRead.get(),
                bytesRead.get() / 1048576.0,
                readNanos.get() / 1e6,
                chunkDecodeNanos.get() / 1e6,
                chunksDecoded.get() == 0 ? 0 : chunkDecodeNanos.get() / 1e6 / chunksDecoded.get(),
                headersRead.get(),
                headerNanos.get() / 1e6,
                chunksRefreshed.get(),
                dropped.get(),
                residentCount.get(),
                residentInts() * 4 / 1048576.0,
                columns.bytes() / 1048576.0,
                (Runtime.getRuntime()
                    .totalMemory()
                    - Runtime.getRuntime()
                        .freeMemory())
                    >> 20,
                readyJobs,
                blockedJobs,
                inFlight.size(),
                plan.size(),
                deferred.get(),
                repeatedReads.get(),
                repeatedColumns.get(),
                cache.chunksRead,
                cache.filesRead,
                cache.readNanos / 1e6,
                cache.chunksWritten,
                cache.filesWritten,
                cache.writeNanos / 1e6,
                loaderBusy.get() / 1e6,
                lockWaitNanos.get() / 1e6));
        for (Worker w : workers) {
            long busy = w.busyNanos.get(), idle = w.idleNoWork.get(), waiting = w.idleWaiting.get();
            long all = Math.max(1, busy + idle + waiting);
            b.append(
                String.format(
                    " b%d %d%% busy (cpu %d%% of busy, idle %d%%, waiting data %d%%, %d jobs)",
                    w.number,
                    busy * 100 / all,
                    w.cpuNanos.get() * 100 / Math.max(1, busy),
                    idle * 100 / all,
                    waiting * 100 / all,
                    w.jobs.get()));
        }
        lastLine = now;
        lastCounts = counts;
        return b.toString();
    }
}
