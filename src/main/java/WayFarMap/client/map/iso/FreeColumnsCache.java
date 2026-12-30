package WayFarMap.client.map.iso;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import net.minecraft.client.Minecraft;

import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/**
 * The chunks' columns ({@link FreeColumns}) kept on disk, a file a region ({@code c.X.Z.wfc} by the regions of the
 * blocks): after a restart the view from afar is made from these at once, without unpacking whole regions of blocks
 * first. A chunk's columns are taken only if they were made from the chunk as it is recorded now (same time); others
 * are made again from the blocks and kept anew. The files are kept only for the same mods and resource packs (the
 * blocks' numbers and looks).
 * <p>
 * Read and written by the free view's loader thread; {@link #remember} from any thread.
 */
final class FreeColumnsCache {

    private static final int MAGIC = 0x57464331; // "WFC1"
    private static final int CHUNKS = 32;
    /** Regions read kept in memory (their chunks' columns compressed, a few hundred kilobytes each). */
    private static final int REGIONS_KEPT = 48;
    /** Columns made are written after this long without more of their region (ms). */
    private static final long WRITE_AFTER_MS = 3000;

    private static final class Region {

        final long[] times = new long[CHUNKS * CHUNKS];
        final byte[][] blobs = new byte[CHUNKS * CHUNKS][];
    }

    private static final class Pending {

        final Map<Integer, Object[]> chunks = new HashMap<>();
        long lastChange;
    }

    private final File directory;
    private final int signature;
    private final LinkedHashMap<Long, Region> regions = new LinkedHashMap<>(64, 0.75f, true);
    /** Columns made and not written yet, by region: {time, compressed bytes}. */
    private final Map<Long, Pending> pending = new HashMap<>();
    private final Inflater inflater = new Inflater();
    private final ThreadLocal<Deflater> deflaters = ThreadLocal.withInitial(() -> new Deflater(1));
    private volatile boolean failed;

    long chunksRead, chunksWritten, filesRead, filesWritten, readNanos, writeNanos;

    FreeColumnsCache(File directory) {
        this.directory = directory;
        this.signature = signature();
    }

    /** The mods and resource packs: files made with others are not used. */
    private static int signature() {
        int hash = 1;
        try {
            for (ModContainer mod : Loader.instance()
                .getActiveModList()) {
                hash = hash * 31 + (mod.getModId() + "@" + mod.getVersion()).hashCode();
            }
            for (Object pack : Minecraft.getMinecraft().gameSettings.resourcePacks) {
                hash = hash * 31 + String.valueOf(pack)
                    .hashCode();
            }
        } catch (Throwable t) {
            hash = hash * 31 + 7;
        }
        return hash;
    }

    private File file(int rx, int rz) {
        return new File(directory, "c." + rx + "." + rz + ".wfc");
    }

    /**
     * The chunk's columns from disk if they were made from the chunk recorded at {@code time}; else null. Loader
     * thread (reads the region's file the first time).
     */
    FreeColumns get(int cx, int cz, long time) {
        int rx = cx >> 5, rz = cz >> 5, i = (cz & 31) << 5 | (cx & 31);
        long k = FreePipeline.key(rx, rz);
        byte[] blob;
        synchronized (this) {
            Pending p = pending.get(k);
            Object[] made = p == null ? null : p.chunks.get(i);
            if (made != null) {
                // Made in this game and not written yet: it is in memory as well, unless dropped since.
                return (Long) made[0] == time ? unpack((byte[]) made[1], time) : null;
            }
        }
        Region region = region(rx, rz);
        if (region == null || region.times[i] != time || region.blobs[i] == null) {
            return null;
        }
        blob = region.blobs[i];
        FreeColumns c = unpack(blob, time);
        if (c != null) {
            chunksRead++;
        } else {
            // A bad derived record is a miss. Let the loader rebuild just this chunk from its blocks.
            region.blobs[i] = null;
        }
        return c;
    }

    private Region region(int rx, int rz) {
        long k = FreePipeline.key(rx, rz);
        Region region = regions.get(k);
        if (region == null) {
            region = read(rx, rz);
            regions.put(k, region);
            Iterator<Region> it = regions.values()
                .iterator();
            while (regions.size() > REGIONS_KEPT && it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        return region;
    }

    /** The region's file; an empty region if there is none or it can't be used. */
    private Region read(int rx, int rz) {
        Region region = new Region();
        File f = file(rx, rz);
        if (!f.isFile() || !SafeFile.unlinked(f)) {
            return region;
        }
        long start = System.nanoTime();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 65536))) {
            if (in.readInt() != MAGIC || in.readInt() != signature) {
                return region;
            }
            int count = in.readInt();
            if (count < 0 || count > region.blobs.length) {
                return region;
            }
            for (int n = 0; n < count; n++) {
                int i = in.readShort() & 0xFFFF;
                long time = in.readLong();
                int length = in.readInt();
                if (i >= region.blobs.length || region.blobs[i] != null || length < 0 || length > 1 << 22) {
                    return new Region();
                }
                byte[] blob = new byte[length];
                in.readFully(blob);
                region.times[i] = time;
                region.blobs[i] = blob;
            }
            filesRead++;
        } catch (IOException e) {
            WayFarMap.LOG.warn("Free 3D view: can't read {}: {}", f, e.toString());
            return new Region();
        } finally {
            readNanos += System.nanoTime() - start;
        }
        return region;
    }

    private FreeColumns unpack(byte[] blob, long time) {
        if (blob.length < 4) {
            return null;
        }
        try {
            inflater.reset();
            inflater.setInput(blob, 4, blob.length - 4);
            int size = (blob[0] & 255) << 24 | (blob[1] & 255) << 16 | (blob[2] & 255) << 8 | blob[3] & 255;
            if (size < FreeColumns.HEADER_BYTES || size > FreeColumns.MAX_BYTES) {
                return null;
            }
            byte[] data = new byte[size];
            int got = 0;
            while (got < size && !inflater.finished()) {
                int n = inflater.inflate(data, got, size - got);
                if (n == 0) {
                    return null;
                }
                got += n;
            }
            return got == size && inflater.finished() && inflater.getRemaining() == 0 ? FreeColumns.unpack(data, time)
                : null;
        } catch (DataFormatException e) {
            return null;
        }
    }

    /** Columns just made from a chunk's blocks: to be written. Any thread. */
    void remember(int cx, int cz, FreeColumns c) {
        if (!c.toSave || failed) {
            return;
        }
        byte[] data = c.pack();
        Deflater deflater = deflaters.get();
        deflater.reset();
        deflater.setInput(data);
        deflater.finish();
        byte[] out = new byte[data.length / 2 + 64];
        int length = 4;
        while (!deflater.finished()) {
            if (length == out.length) {
                out = java.util.Arrays.copyOf(out, out.length * 2);
            }
            length += deflater.deflate(out, length, out.length - length);
        }
        out[0] = (byte) (data.length >>> 24);
        out[1] = (byte) (data.length >>> 16);
        out[2] = (byte) (data.length >>> 8);
        out[3] = (byte) data.length;
        byte[] blob = java.util.Arrays.copyOf(out, length);
        long k = FreePipeline.key(cx >> 5, cz >> 5);
        synchronized (this) {
            if (failed) {
                return;
            }
            Pending p = pending.computeIfAbsent(k, x -> new Pending());
            p.chunks.put((cz & 31) << 5 | (cx & 31), new Object[] { c.time, blob });
            p.lastChange = System.currentTimeMillis();
        }
    }

    /** Writes the regions with columns made a while ago (all if {@code all}). Loader thread, or once closed. */
    void write(boolean all) {
        if (failed) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Long> due = new ArrayList<>();
        synchronized (this) {
            for (Map.Entry<Long, Pending> e : pending.entrySet()) {
                if (all || now - e.getValue().lastChange > WRITE_AFTER_MS) {
                    due.add(e.getKey());
                }
            }
        }
        for (long k : due) {
            int rx = (int) (k >> 32), rz = (int) k;
            Pending p;
            synchronized (this) {
                p = pending.remove(k);
            }
            if (p == null) {
                continue;
            }
            Region region = region(rx, rz);
            for (Map.Entry<Integer, Object[]> e : p.chunks.entrySet()) {
                region.times[e.getKey()] = (Long) e.getValue()[0];
                region.blobs[e.getKey()] = (byte[]) e.getValue()[1];
                chunksWritten++;
            }
            writeFile(rx, rz, region);
            if (failed) {
                return;
            }
        }
    }

    private void writeFile(int rx, int rz, Region region) {
        long start = System.nanoTime();
        File f = file(rx, rz);
        try {
            SafeFile.replace(f, stream -> {
                int count = 0;
                for (byte[] blob : region.blobs) {
                    if (blob != null) {
                        count++;
                    }
                }
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream, 65536))) {
                    out.writeInt(MAGIC);
                    out.writeInt(signature);
                    out.writeInt(count);
                    for (int i = 0; i < CHUNKS * CHUNKS; i++) {
                        byte[] blob = region.blobs[i];
                        if (blob != null) {
                            out.writeShort(i);
                            out.writeLong(region.times[i]);
                            out.writeInt(blob.length);
                            out.write(blob);
                        }
                    }
                }
            });
            filesWritten++;
        } catch (IOException e) {
            // Not kept then (a full disk, a read-only folder): the view works as without.
            WayFarMap.LOG.warn("Free 3D view: can't write {}: {}; columns are not kept on disk", f, e.toString());
            synchronized (this) {
                failed = true;
                pending.clear();
            }
        } finally {
            writeNanos += System.nanoTime() - start;
        }
    }
}
