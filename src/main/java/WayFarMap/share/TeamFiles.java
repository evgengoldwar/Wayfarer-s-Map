package WayFarMap.share;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UTFDataFormatException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import WayFarMap.io.SafeFile;

/** On-disk team data. Only return a writable store if the whole file was read or its path is free. */
final class TeamFiles {

    private static final Logger LOG = Logger.getLogger(TeamFiles.class.getName());
    static final int REGION_SHIFT = 5;
    private static final int REGION_MAGIC = 0x57464D54, REGION_VERSION = 2;
    private static final int WAYPOINT_MAGIC = 0x57465750, WAYPOINT_VERSION = 1;

    private TeamFiles() {}

    /** A null result must not be cached. A subsequent request will try to open the file again. */
    static <T> T load(File file, SafeFile.Reader<T> reader, Supplier<T> empty) {
        SafeFile.Result<T> result = SafeFile.read(file, reader);
        if (result.state == SafeFile.State.OK) {
            return result.value;
        }
        if (result.state == SafeFile.State.MISSING) {
            return empty.get();
        }
        if (result.state == SafeFile.State.DAMAGED && SafeFile.setAside(file)) {
            LOG.log(Level.WARNING, "Set aside damaged team file " + file, result.error);
            return empty.get();
        }
        LOG.log(Level.WARNING, "Leaving unreadable team file untouched: " + file, result.error);
        return null;
    }

    /**
     * NBT can throw plain IOException or a wrapped runtime exception for invalid data. Mark only parser errors
     * as corruption; a failed disk read must leave players.dat in place and retryable.
     */
    static <T> T players(InputStream source, SafeFile.Reader<T> decode) throws IOException {
        class TrackedInput extends FilterInputStream {

            IOException failed;

            TrackedInput(InputStream input) {
                super(input);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                try {
                    return super.read(b, off, len);
                } catch (IOException e) {
                    failed = e;
                    throw e;
                }
            }
        }
        TrackedInput raw = new TrackedInput(source);
        // Buffering funnels even one-byte reads through TrackedInput.read(byte[], int, int).
        BufferedInputStream in = new BufferedInputStream(raw);
        in.mark(1);
        if (in.read() != 10) throw new SafeFile.Damaged("Expected a root compound in players.dat");
        in.reset();
        try {
            return decode.read(in);
        } catch (IOException | RuntimeException e) {
            if (raw.failed != null) throw raw.failed;
            throw new SafeFile.Damaged("Malformed NBT in players.dat", e);
        }
    }

    private static int version(DataInputStream in, int magic, int latest) throws IOException {
        if (in.readInt() != magic) {
            throw new SafeFile.Damaged("Wrong team file magic");
        }
        int version = in.readInt();
        if (version < 1) {
            throw new SafeFile.Damaged("Invalid team file version " + version);
        }
        if (version > latest) {
            throw new IOException("Newer team file version " + version);
        }
        return version;
    }

    /** Reading to the end also checks the gzip trailer, which close() alone does not do. */
    private static void end(DataInputStream in) throws IOException {
        if (in.read() != -1) {
            throw new SafeFile.Damaged("Unexpected data after team records");
        }
    }

    static final class StoredChunk {

        final ChunkRecord record;
        final UUID author;
        /** When the server got it, independent of when the author mapped it. */
        final long received;

        StoredChunk(ChunkRecord record, UUID author, long received) {
            this.record = record;
            this.author = author;
            this.received = received;
        }
    }

    static final class StoredRegion {

        final Map<Integer, StoredChunk> chunks = new HashMap<>();
        long newest;
        boolean dirty;
        long lastUse;
    }

    static int index(ChunkRecord record) {
        return (record.chunkX & 31) | (record.chunkZ & 31) << REGION_SHIFT;
    }

    static StoredRegion readRegion(File file) {
        return load(file, TeamFiles::decodeRegion, StoredRegion::new);
    }

    static StoredRegion decodeRegion(InputStream stream) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream), 8192))) {
            int version = version(in, REGION_MAGIC, REGION_VERSION);
            StoredRegion region = new StoredRegion();
            region.newest = in.readLong();
            int count = in.readInt();
            if (count < 0 || count > 32 * 32) {
                throw new SafeFile.Damaged("Invalid team region size " + count);
            }
            for (int i = 0; i < count; i++) {
                UUID author = new UUID(in.readLong(), in.readLong());
                long received = version >= 2 ? in.readLong() : 0;
                ChunkRecord record = ChunkRecord.read(in);
                StoredChunk chunk = new StoredChunk(record, author, version >= 2 ? received : record.time);
                if (region.chunks.put(index(record), chunk) != null) {
                    throw new SafeFile.Damaged("Duplicate chunk in team region");
                }
            }
            end(in);
            return region;
        }
    }

    static long readNewest(File file) throws IOException {
        try (InputStream stream = new FileInputStream(file);
            DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream), 8192))) {
            version(in, REGION_MAGIC, REGION_VERSION);
            return in.readLong();
        }
    }

    static void writeRegion(File file, long newest, Collection<StoredChunk> chunks) throws IOException {
        SafeFile.replace(file, stream -> {
            try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(stream), 8192))) {
                out.writeInt(REGION_MAGIC);
                out.writeInt(REGION_VERSION);
                out.writeLong(newest);
                out.writeInt(chunks.size());
                for (StoredChunk chunk : chunks) {
                    out.writeLong(chunk.author.getMostSignificantBits());
                    out.writeLong(chunk.author.getLeastSignificantBits());
                    out.writeLong(chunk.received);
                    chunk.record.write(out);
                }
            }
        });
    }

    static Map<UUID, SharedWaypoint> readWaypoints(File file) {
        return load(file, stream -> {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream), 8192))) {
                version(in, WAYPOINT_MAGIC, WAYPOINT_VERSION);
                int count = in.readInt();
                if (count < 0) {
                    throw new SafeFile.Damaged("Invalid team waypoint count " + count);
                }
                Map<UUID, SharedWaypoint> waypoints = new LinkedHashMap<>();
                for (int i = 0; i < count; i++) {
                    SharedWaypoint waypoint = SharedWaypoint.read(in);
                    if (waypoint.owner == null || waypoints.put(waypoint.id, waypoint) != null) {
                        throw new SafeFile.Damaged("Invalid team waypoint owner or duplicate ID");
                    }
                }
                end(in);
                return waypoints;
            } catch (UTFDataFormatException e) {
                throw new SafeFile.Damaged("Invalid team waypoint text", e);
            }
        }, LinkedHashMap::new);
    }

    static void writeWaypoints(File file, Collection<SharedWaypoint> waypoints) throws IOException {
        SafeFile.replace(file, stream -> {
            try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(stream), 8192))) {
                out.writeInt(WAYPOINT_MAGIC);
                out.writeInt(WAYPOINT_VERSION);
                out.writeInt(waypoints.size());
                for (SharedWaypoint waypoint : waypoints) {
                    waypoint.write(out);
                }
            }
        });
    }
}
