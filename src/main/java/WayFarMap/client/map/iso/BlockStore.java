package WayFarMap.client.map.iso;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;
import WayFarMap.share.DevStress;

/**
 * The blocks of the explored chunks of one dimension, for the 3D map: {@code dim<id>/blocks/r.X.Z.wfb}, one file per
 * 32x32 chunks (the regions of the flat map). Chunks are kept compressed; the ones being drawn are unpacked into a
 * small cache. Written by the writer and saver threads of {@link IsoMap}, read by the tile renderers.
 */
public final class BlockStore {

    private static final int MAGIC = 0x57464231; // "WFB1"
    private static final int CHUNKS = 32;
    private static final int HEADER_BYTES = 4 + CHUNKS * CHUNKS * (8 + 2 + 2 + 4);
    /**
     * Compressed chunks kept in memory before regions that weren't used lately are dropped: a 32nd of the game's
     * memory, 96 to 384 MB. Too little and flying back and forth reads the same region files again and again.
     */
    private static final long BLOB_BUDGET = Math.max(
        96L << 20,
        Math.min(
            384L << 20,
            Runtime.getRuntime()
                .maxMemory() / 32));
    /**
     * Unpacked chunks kept in memory, in ints: a 16th of the game's memory, 12M to 48M ints. Zoomed out, a tile passes
     * over thousands of chunks; too few kept and each tile unpacks them all again.
     */
    private static final long DECODED_BUDGET = Math.max(
        12L << 20,
        Math.min(
            48L << 20,
            Runtime.getRuntime()
                .maxMemory() / 64));

    public interface Listener {

        /**
         * A chunk's blocks changed; {@code top} is the highest block it had before or has now, {@code box} the
         * blocks that changed ({@link ChunkBlocks#changedBox}), null for all of them; {@code added} if it had no
         * blocks before (tiles drawn before show a hole there).
         */
        void chunkChanged(BlockStore store, int chunkX, int chunkZ, int top, int[] box, boolean added);
    }

    public final int dimension;
    private final File directory;
    private final Listener listener;
    private final Map<Long, Region> regions = new ConcurrentHashMap<>();
    private long blobBytes;
    private final LinkedHashMap<Long, ChunkBlocks> decoded = new LinkedHashMap<>(256, 0.75f, true);
    private long decodedWeight;

    BlockStore(int dimension, File dimensionDirectory, Listener listener) {
        this.dimension = dimension;
        this.directory = new File(dimensionDirectory, "blocks");
        this.listener = listener;
    }

    private static final class Region {

        final int rx, rz;
        final long[] times = new long[CHUNKS * CHUNKS];
        final short[] yMin = new short[CHUNKS * CHUNKS];
        /** Highest block per chunk, -1 for chunks without blocks. */
        final short[] yMax = new short[CHUNKS * CHUNKS];
        final int[] lengths = new int[CHUNKS * CHUNKS];
        /** Compressed chunks; null until read from the file. */
        byte[][] blobs;
        boolean fileExists;
        boolean dirty;
        /**
         * Being written to its file (by the saver, while the writer keeps storing chunks): its chunks stay in memory,
         * the file may not have them yet.
         */
        boolean saving;
        volatile long lastUsed;

        Region(int rx, int rz) {
            this.rx = rx;
            this.rz = rz;
            Arrays.fill(yMax, (short) -1);
        }

        long bytes() {
            long sum = 0;
            for (int length : lengths) {
                sum += length;
            }
            return sum;
        }
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    /** Where the regions' files are. */
    File directory() {
        return directory;
    }

    private File file(int rx, int rz) {
        return new File(directory, "r." + rx + "." + rz + ".wfb");
    }

    /** Regions found to have no file (and none made since), so looking at them again keeps nothing. */
    private final Set<Long> noFile = ConcurrentHashMap.newKeySet();
    /** Suppress duplicate warnings only while this particular region remains unreadable. */
    private final Set<Long> readFailures = ConcurrentHashMap.newKeySet();

    private void warnRead(int rx, int rz, File file, String part, Exception error) {
        if (readFailures.add(key(rx, rz))) {
            WayFarMap.LOG.warn("Could not read 3D map " + part + " " + file, error);
        }
    }

    private static final int MAX_NO_FILE = 100_000;
    /** Stands for every region without blocks when only read: never written to. */
    private static final Region EMPTY = new Region(0, 0);

    /** A failed read is empty for display only. Do not remember it: the next access must try again. */
    private Region readRegion(int rx, int rz) {
        Region region = region(rx, rz, false);
        return region == null ? EMPTY : region;
    }

    /** Serialize the first read and any quarantine with the first write to this same region. */
    private Region region(int rx, int rz, boolean write) {
        long key = key(rx, rz);
        Region cached = regions.get(key);
        if (cached != null || !write && noFile.contains(key)) {
            return cached;
        }
        return regions.computeIfAbsent(key, k -> {
            Region read = readHeader(rx, rz);
            if (read == null) {
                return null;
            }
            readFailures.remove(k);
            if (!write && !read.fileExists) {
                if (noFile.size() >= MAX_NO_FILE) {
                    noFile.clear();
                }
                noFile.add(k);
                return null;
            }
            noFile.remove(k);
            return read;
        });
    }

    /** Null means an existing region cannot be safely replaced. */
    private Region readHeader(int rx, int rz) {
        File file = file(rx, rz);
        long start = System.nanoTime();
        SafeFile.Result<Region> result = SafeFile.read(file, input -> {
            Region region = new Region(rx, rz);
            readHeader(new DataInputStream(new BufferedInputStream(input, 1 << 16)), region);
            region.fileExists = true;
            return region;
        });
        if (result.state == SafeFile.State.OK) {
            IsoLog.regionRead(dimension, rx, rz, "header", System.nanoTime() - start, file.length());
            return result.value;
        }
        if (result.state != SafeFile.State.MISSING) {
            warnRead(rx, rz, file, "header", result.error);
            if (result.state != SafeFile.State.DAMAGED || !SafeFile.setAside(file)) {
                return null;
            }
        }
        IsoLog.regionRead(dimension, rx, rz, "header (no file)", System.nanoTime() - start, 0);
        return new Region(rx, rz);
    }

    private static void readHeader(DataInputStream in, Region region) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC) {
            if (magic > MAGIC && magic <= 0x57464239) {
                throw new IOException("Newer 3D map region format WFB" + (char) (magic & 255));
            }
            throw new SafeFile.Damaged("Not a 3D map region");
        }
        for (int i = 0; i < CHUNKS * CHUNKS; i++) {
            region.times[i] = in.readLong();
            region.yMin[i] = in.readShort();
            region.yMax[i] = in.readShort();
            region.lengths[i] = in.readInt();
            // Older writers could retain the timestamp of a lost chunk without writing its payload.
            // There are no bytes to skip. Every following chunk still starts at the correct offset.
            if (region.lengths[i] == 0) {
                region.times[i] = 0;
                region.yMin[i] = 0;
                region.yMax[i] = -1;
            }
        }
    }

    /**
     * Reads the compressed chunks of the region if they aren't in memory. Call holding the region's lock, and
     * {@link #trimBlobs} after letting it go if this returns true. If blobs is still null, retry later.
     */
    private boolean loadBlobs(Region region) {
        region.lastUsed = System.nanoTime();
        if (region.blobs != null) {
            return false;
        }
        byte[][] blobs = new byte[CHUNKS * CHUNKS][];
        long start = System.nanoTime();
        if (region.fileExists) {
            File file = file(region.rx, region.rz);
            Region check = new Region(region.rx, region.rz);
            try (FileInputStream input = new FileInputStream(file);
                DataInputStream in = new DataInputStream(new BufferedInputStream(input, 1 << 16))) {
                long remaining = input.getChannel()
                    .size() - HEADER_BYTES;
                readHeader(in, check);
                for (int i = 0; i < blobs.length; i++) {
                    int length = check.lengths[i];
                    if (length < 0 || length > remaining || (length == 0) != (check.times[i] == 0)) {
                        throw new SafeFile.Damaged("Bad 3D chunk length " + length + " at " + i);
                    }
                    if (length > 0) {
                        byte[] blob = new byte[length];
                        in.readFully(blob);
                        blobs[i] = blob;
                        remaining -= length;
                    }
                }
                if (remaining != 0) {
                    throw new SafeFile.Damaged("Unexpected trailing 3D chunk data");
                }
            } catch (IOException e) {
                warnRead(region.rx, region.rz, file, "data", e);
                if (SafeFile.failure(e) != SafeFile.State.DAMAGED || !SafeFile.setAside(file)) {
                    return false;
                }
                // Only complete chunks can be salvaged. Keep them resident until a replacement is saved.
                region.fileExists = false;
                region.dirty = true;
            } catch (SecurityException e) {
                warnRead(region.rx, region.rz, file, "data", e);
                return false;
            }
            for (int i = 0; i < blobs.length; i++) {
                byte[] blob = blobs[i];
                region.times[i] = blob == null ? 0 : check.times[i];
                region.yMin[i] = blob == null ? 0 : check.yMin[i];
                region.yMax[i] = blob == null ? -1 : check.yMax[i];
                region.lengths[i] = blob == null ? 0 : blob.length;
            }
        }
        readFailures.remove(key(region.rx, region.rz));
        region.blobs = blobs;
        synchronized (this) {
            blobBytes += region.bytes();
        }
        if (region.fileExists) {
            IsoLog.regionRead(dimension, region.rx, region.rz, "blobs", System.nanoTime() - start, region.bytes());
        }
        return true;
    }

    /** Drops the compressed chunks of regions not used lately (and saved) while over the memory budget. */
    private void trimBlobs(Region keep) {
        List<TrimCandidate> loaded = new ArrayList<>();
        long before;
        synchronized (this) {
            if (blobBytes <= BLOB_BUDGET) {
                return;
            }
            before = blobBytes;
        }
        long start = System.nanoTime();
        int dropped = 0;
        try {
            dropped = trimBlobs(keep, loaded);
        } finally {
            long after;
            synchronized (this) {
                after = blobBytes;
            }
            IsoLog.regionTrimmed(dimension, dropped, before, after, System.nanoTime() - start);
        }
    }

    private static final class TrimCandidate {

        final Region region;
        final long lastUsed;

        TrimCandidate(Region region) {
            this.region = region;
            this.lastUsed = region.lastUsed;
        }
    }

    private int trimBlobs(Region keep, List<TrimCandidate> loaded) {
        int dropped = 0;
        for (Region region : regions.values()) {
            if (region != keep && region.blobs != null && !region.dirty && !region.saving) {
                loaded.add(new TrimCandidate(region));
            }
        }
        loaded.sort((a, b) -> Long.compare(a.lastUsed, b.lastUsed));
        for (TrimCandidate candidate : loaded) {
            Region region = candidate.region;
            synchronized (this) {
                if (blobBytes <= BLOB_BUDGET * 3 / 4) {
                    return dropped;
                }
            }
            synchronized (region) {
                if (region.blobs != null && !region.dirty && !region.saving) {
                    region.blobs = null;
                    dropped++;
                    synchronized (this) {
                        blobBytes -= region.bytes();
                    }
                }
            }
        }
        return dropped;
    }

    // ---------------------------------------------------------------- reading without waiting on the disk

    /**
     * Whether the region's chunk list is in memory, or the region is known to have no file: the reads below
     * ({@link #time}, {@link #top}, {@link #anyInRegion}) then touch no file. Any thread.
     */
    public boolean headerKnown(int rx, int rz) {
        long key = key(rx, rz);
        return regions.containsKey(key) || noFile.contains(key);
    }

    /** When the chunk's blocks last changed (0 if none), or -1 if its region's chunk list isn't read yet. */
    public long timeIfKnown(int chunkX, int chunkZ) {
        long key = key(chunkX >> 5, chunkZ >> 5);
        Region region = regions.get(key);
        if (region == null) {
            return noFile.contains(key) ? 0 : -1;
        }
        return region.times[(chunkZ & 31) * CHUNKS + (chunkX & 31)];
    }

    /** Reads the region's chunk list if it isn't known yet (the 3D map's loader thread). */
    void loadHeader(int rx, int rz) {
        readRegion(rx, rz);
    }

    /** The chunks of a region as they are now, compressed: one version of each, read together. */
    static final class RegionBlobs {

        final long[] times;
        final byte[][] blobs;
        /** Nanos spent reading the file, 0 if it was in memory; its bytes. */
        final long readNanos, bytes;

        RegionBlobs(long[] times, byte[][] blobs, long readNanos, long bytes) {
            this.times = times;
            this.blobs = blobs;
            this.readNanos = readNanos;
            this.bytes = bytes;
        }
    }

    /**
     * Every chunk of a region, its file read whole if its chunks aren't in memory (the 3D map's loader thread, the
     * only one reading regions for it). Chunks without blocks have time 0 and no blob. Null if unavailable.
     */
    RegionBlobs regionBlobs(int rx, int rz) {
        Region region = readRegion(rx, rz);
        if (region == EMPTY) {
            if (!headerKnown(rx, rz)) {
                return null;
            }
            return new RegionBlobs(new long[CHUNKS * CHUNKS], new byte[CHUNKS * CHUNKS][], 0, 0);
        }
        long start = System.nanoTime();
        long[] times;
        byte[][] blobs;
        boolean loaded;
        synchronized (region) {
            loaded = loadBlobs(region);
            if (region.blobs == null) {
                return null;
            }
            times = region.times.clone();
            blobs = region.blobs.clone();
        }
        long read = loaded ? System.nanoTime() - start : 0;
        if (loaded) {
            trimBlobs(region);
        }
        long bytes = 0;
        for (int i = 0; i < blobs.length; i++) {
            if (times[i] == 0) {
                blobs[i] = null;
            } else if (blobs[i] != null) {
                bytes += blobs[i].length;
            }
        }
        return new RegionBlobs(times, blobs, read, bytes);
    }

    /** One chunk as it is now, compressed: {time, blob} for a chunk recorded again. Null if unavailable. */
    Object[] chunkBlob(int chunkX, int chunkZ) {
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        if (region == EMPTY) {
            return headerKnown(chunkX >> 5, chunkZ >> 5) ? new Object[] { 0L, null } : null;
        }
        int index = (chunkZ & 31) * CHUNKS + (chunkX & 31);
        boolean loaded;
        Object[] out;
        synchronized (region) {
            loaded = loadBlobs(region);
            if (region.blobs == null) {
                return null;
            }
            out = new Object[] { region.times[index], region.times[index] == 0 ? null : region.blobs[index] };
        }
        if (loaded) {
            trimBlobs(region);
        }
        return out;
    }

    /** The chunk's blocks if they are unpacked in memory now, else null: never reads or unpacks. */
    ChunkBlocks chunkIfUnpacked(int chunkX, int chunkZ) {
        synchronized (decoded) {
            return decoded.get(key(chunkX, chunkZ));
        }
    }

    // ---------------------------------------------------------------- reading (tile renderers)

    /** Unpacked cells and four column arrays, estimated from the header before reading the region. */
    int[] estimatedInts(int rx, int rz) {
        Region region = readRegion(rx, rz);
        int[] sizes = new int[CHUNKS * CHUNKS];
        synchronized (region) {
            for (int i = 0; i < sizes.length; i++) {
                if (region.times[i] != 0) {
                    sizes[i] = 256 * (4 + Math.max(0, region.yMax[i] - region.yMin[i] + 1));
                }
            }
        }
        return sizes;
    }

    /** Highest block of the chunk, or -1 if there are no blocks for it. */
    public int top(int chunkX, int chunkZ) {
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        return region.yMax[(chunkZ & 31) * CHUNKS + (chunkX & 31)];
    }

    /** Lowest height kept of the chunk (0 for a chunk kept whole), meaningless if there are no blocks for it. */
    public int bottom(int chunkX, int chunkZ) {
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        return region.yMin[(chunkZ & 31) * CHUNKS + (chunkX & 31)];
    }

    /** Whether any chunk of the region has blocks (its header is read from the file on first use). */
    public boolean anyInRegion(int rx, int rz) {
        for (short top : readRegion(rx, rz).yMax) {
            if (top >= 0) {
                return true;
            }
        }
        return false;
    }

    /** When the chunk's blocks last changed, 0 if there are none. */
    public long time(int chunkX, int chunkZ) {
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        return region.times[(chunkZ & 31) * CHUNKS + (chunkX & 31)];
    }

    /** The chunk's blocks, or null if there are none (or they can't be read). May read from disk. */
    public ChunkBlocks chunk(int chunkX, int chunkZ) {
        long key = key(chunkX, chunkZ);
        synchronized (decoded) {
            ChunkBlocks cached = decoded.get(key);
            if (cached != null) {
                IsoLog.decodedHits.incrementAndGet();
                return cached;
            }
        }
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        int index = (chunkZ & 31) * CHUNKS + (chunkX & 31);
        byte[] blob;
        boolean loaded;
        synchronized (region) {
            if (region.yMax[index] < 0) {
                return null;
            }
            loaded = loadBlobs(region);
            if (region.blobs == null) {
                return null;
            }
            blob = region.blobs[index];
        }
        if (loaded) {
            trimBlobs(region);
        }
        if (blob == null) {
            return null;
        }
        ChunkBlocks blocks;
        long decodeStart = System.nanoTime();
        try {
            blocks = ChunkBlocks.decode(blob);
        } catch (IOException e) {
            IsoLog.log("DECODE_FAILED " + chunkX + "," + chunkZ + " " + e);
            return null;
        }
        IsoLog.decodedMisses.incrementAndGet();
        IsoLog.decodeNanos.addAndGet(System.nanoTime() - decodeStart);
        IsoLog.tileDecoded(System.nanoTime() - decodeStart);
        synchronized (decoded) {
            // A newer version may have been put meanwhile; it replaced the key, so only fill an empty slot.
            if (!decoded.containsKey(key) && blobIsCurrent(region, index, blob)) {
                decoded.put(key, blocks);
                decodedWeight += blocks.weight();
                Iterator<ChunkBlocks> it = decoded.values()
                    .iterator();
                while (decodedWeight > DECODED_BUDGET && it.hasNext()) {
                    decodedWeight -= it.next()
                        .weight();
                    it.remove();
                }
            }
        }
        return blocks;
    }

    private static boolean blobIsCurrent(Region region, int index, byte[] blob) {
        synchronized (region) {
            return region.blobs != null && region.blobs[index] == blob;
        }
    }

    // ---------------------------------------------------------------- writing (writer and saver threads of IsoMap)

    /**
     * Stores the chunk's blocks; nothing happens (not even the time changes) if they are the same as before.
     *
     * @param timing for the log, filled in: nanos reading the region header, reading its chunks, encoding, trimming;
     *               bytes; 1 if changed; nanos waiting for the region's lock
     * @param box    the blocks that changed against the copy stored, null if not known (see
     *               {@link ChunkBlocks#changedBox})
     * @return false if the region could not be read, so this copy must be retried
     */
    boolean put(int chunkX, int chunkZ, ChunkBlocks blocks, long[] timing, int[] box) {
        DevStress.step(
            "stored",
            chunkX,
            chunkZ,
            "(" + blocks.modelCells.length + " models, " + blocks.shapes() + " shapes)");
        long t0 = System.nanoTime();
        byte[] blob = blocks.encode();
        long t1 = System.nanoTime();
        Region region = region(chunkX >> 5, chunkZ >> 5, true);
        if (region == null) {
            return false;
        }
        long t2 = System.nanoTime();
        timing[2] = t1 - t0;
        timing[0] = t2 - t1;
        timing[4] = blob.length;
        int index = (chunkZ & 31) * CHUNKS + (chunkX & 31);
        int oldTop = -1;
        boolean loaded, changed = false;
        synchronized (region) {
            long t3 = System.nanoTime();
            timing[6] = t3 - t2;
            loaded = loadBlobs(region);
            if (region.blobs == null) {
                return false;
            }
            timing[1] = System.nanoTime() - t3;
            byte[] old = region.blobs[index];
            if (old == null || !Arrays.equals(old, blob)) {
                changed = true;
                oldTop = region.yMax[index];
                region.blobs[index] = blob;
                region.yMin[index] = (short) blocks.yMin;
                region.yMax[index] = (short) blocks.yMax;
                int oldLength = region.lengths[index];
                region.lengths[index] = blob.length;
                region.times[index] = System.currentTimeMillis();
                region.dirty = true;
                synchronized (this) {
                    blobBytes += blob.length - oldLength;
                }
            }
        }
        if (loaded) {
            long t4 = System.nanoTime();
            trimBlobs(region);
            timing[3] = System.nanoTime() - t4;
        }
        timing[5] = changed ? 1 : 0;
        if (!changed) {
            return true;
        }
        synchronized (decoded) {
            ChunkBlocks old = decoded.remove(key(chunkX, chunkZ));
            if (old != null) {
                decodedWeight -= old.weight();
            }
        }
        listener.chunkChanged(this, chunkX, chunkZ, Math.max(oldTop, blocks.yMax), box, oldTop < 0);
        return true;
    }

    /**
     * Forgets the chunk's blocks (writer thread of IsoMap): the 3D map shows it empty, as a chunk never recorded.
     *
     * @return whether there were blocks of it
     */
    boolean remove(int chunkX, int chunkZ) {
        Region region = readRegion(chunkX >> 5, chunkZ >> 5);
        int index = (chunkZ & 31) * CHUNKS + (chunkX & 31);
        int oldTop;
        boolean loaded;
        synchronized (region) {
            oldTop = region.yMax[index];
            if (oldTop < 0) {
                return false;
            }
            loaded = loadBlobs(region);
            if (region.blobs == null) {
                return false;
            }
            int oldLength = region.lengths[index];
            region.blobs[index] = null;
            region.yMin[index] = 0;
            region.yMax[index] = -1;
            region.lengths[index] = 0;
            region.times[index] = 0;
            region.dirty = true;
            synchronized (this) {
                blobBytes -= oldLength;
            }
        }
        if (loaded) {
            trimBlobs(region);
        }
        synchronized (decoded) {
            ChunkBlocks old = decoded.remove(key(chunkX, chunkZ));
            if (old != null) {
                decodedWeight -= old.weight();
            }
        }
        listener.chunkChanged(this, chunkX, chunkZ, oldTop, null, false);
        return true;
    }

    /** Writes every changed region (saver thread of IsoMap, while its writer keeps storing chunks). */
    void save() {
        saveChecked();
    }

    boolean saveChecked() {
        return saveChecked(SafeFile::replace);
    }

    @FunctionalInterface
    interface RegionSink {

        void replace(File file, SafeFile.Writer contents) throws IOException;
    }

    void save(RegionSink sink) {
        saveChecked(sink);
    }

    private boolean saveChecked(RegionSink sink) {
        boolean complete = true;
        for (Region region : regions.values()) {
            long[] times;
            short[] yMin, yMax;
            byte[][] blobs;
            File file;
            long bytes;
            long copyStart = System.nanoTime();
            synchronized (region) {
                if (!region.dirty || region.saving) {
                    continue;
                }
                file = file(region.rx, region.rz);
                bytes = region.bytes();
                times = region.times.clone();
                yMin = region.yMin.clone();
                yMax = region.yMax.clone();
                blobs = region.blobs.clone();
                region.dirty = false;
                region.saving = true;
            }
            long writeStart = System.nanoTime();
            boolean saved = false;
            try {
                write(sink, file, times, yMin, yMax, blobs);
                saved = true;
            } catch (IOException | RuntimeException e) {
                complete = false;
                WayFarMap.LOG.warn("Could not save 3D map data " + file, e);
            } finally {
                synchronized (region) {
                    region.saving = false;
                    if (saved) {
                        // A newer change while the write ran must stay dirty.
                        region.fileExists = true;
                    } else {
                        region.dirty = true;
                    }
                }
                IsoLog.regionSaved(
                    dimension,
                    region.rx,
                    region.rz,
                    bytes,
                    writeStart - copyStart,
                    System.nanoTime() - writeStart,
                    saved);
            }
        }
        trimBlobs(null);
        return complete;
    }

    private static void write(RegionSink sink, File file, long[] times, short[] yMin, short[] yMax, byte[][] blobs)
        throws IOException {
        sink.replace(file, output -> {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(output, 1 << 16))) {
                out.writeInt(MAGIC);
                for (int i = 0; i < times.length; i++) {
                    out.writeLong(times[i]);
                    out.writeShort(yMin[i]);
                    out.writeShort(yMax[i]);
                    out.writeInt(blobs[i] == null ? 0 : blobs[i].length);
                }
                for (byte[] blob : blobs) {
                    if (blob != null) {
                        out.write(blob);
                    }
                }
            }
        });
    }
}
