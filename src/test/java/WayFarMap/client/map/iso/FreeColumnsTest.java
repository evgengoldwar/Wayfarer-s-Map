package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeColumnsTest {

    private static final long TIME = 1234;
    private static final int RUNS = 8 + 257 * 2 + 2 + 2 * 4;

    @TempDir
    Path directory;

    private static byte[] kinds(String name) throws ReflectiveOperationException {
        Field field = FreeBlocks.class.getDeclaredField(name);
        field.setAccessible(true);
        return (byte[]) field.get(null);
    }

    /** Two opaque kinds without bootstrapping Minecraft's block registry or texture atlas. */
    private static FreeColumns columns(int runs) throws Exception {
        byte[] draw = kinds("FAST_DRAW"), look = kinds("FAST_LOOK");
        byte draw1 = draw[16], draw2 = draw[32], look1 = look[16], look2 = look[32];
        try {
            draw[16] = draw[32] = 1 + FreeBlocks.DRAW_CUBE;
            look[16] = look[32] = FreeBlocks.LOOK_OPAQUE;
            int height = Math.max(1, (runs + 255) / 256);
            ChunkBlocks blocks = new ChunkBlocks(0, height - 1, new int[height * 256], null, null, null);
            for (int i = 0; i < runs; i++) {
                blocks.cells[i] = 1 + (i >> 8 & 1);
            }
            FreeColumns built = FreeColumns.build(null, blocks, 0, 0, TIME);
            FreeLod.Result mesh = new FreeLod().build(1, 0, 0, (x, z) -> x == 0 && z == 0 ? built : null, TIME);
            assertEquals(runs > 0, mesh.opaque.length > 0);
            return built;
        } finally {
            draw[16] = draw1;
            draw[32] = draw2;
            look[16] = look1;
            look[32] = look2;
        }
    }

    private static void roundTrip(int count) throws Exception {
        FreeColumns c = columns(count);
        assertEquals(count, c.start[256]);
        assertEquals(count, c.runs.length);
        byte[] packed = c.pack();
        FreeColumns decoded = FreeColumns.unpack(packed, TIME);
        assertNotNull(decoded);
        assertArrayEquals(packed, decoded.pack());
        assertArrayEquals(c.runs, decoded.runs);
        assertArrayEquals(c.tints, decoded.tints);
        for (int column = 0; column < 256; column++) {
            int height = (count + 255 - column) / 256;
            assertEquals(height - 1, decoded.highest(column));
            assertEquals(-1, decoded.at(column, height));
            assertEquals(height, decoded.start[column + 1] - decoded.start[column]);
            if (height > 0) {
                assertEquals(decoded.start[column + 1] - 1, decoded.at(column, 0));
            }
        }
    }

    @Test
    void emptySingleAndLastSignedIndex() throws Exception {
        roundTrip(0);
        roundTrip(1);
        roundTrip(32767);
    }

    @Test
    void firstUnsignedIndex() throws Exception {
        roundTrip(32768);
    }

    @Test
    void negativeColumnStartWouldBreakMesh() throws Exception {
        roundTrip(33024);
        roundTrip(65535);
    }

    @Test
    void fullHeightAndEndBeyondUnsignedShort() throws Exception {
        roundTrip(65536);
    }

    @Test
    void rejectsInvalidHeightsOffsetsPaletteAndRuns() throws Exception {
        byte[] valid = columns(512).pack();
        for (int[] mutation : new int[][] { { 0, -1 }, { 0, 2 }, { 2, 256 }, { 8, 1 }, { 10, 513 }, { 12, 1 },
            { 520, 511 }, { 522, 65535 }, { RUNS, 1 }, { RUNS, 512 }, { RUNS + 2, 2 }, { RUNS + 6, 257 } }) {
            byte[] data = valid.clone();
            ByteBuffer.wrap(data)
                .putShort(mutation[0], (short) mutation[1]);
            assertNull(FreeColumns.unpack(data, TIME), Arrays.toString(mutation));
        }
        assertNull(FreeColumns.unpack(Arrays.copyOf(valid, valid.length + 1), TIME));
        assertNull(FreeColumns.unpack(Arrays.copyOf(valid, valid.length - 1), TIME));
    }

    private Path file() {
        return directory.resolve("c.0.0.wfc");
    }

    private byte[] sample() throws Exception {
        FreeColumnsCache sample = new FreeColumnsCache(directory.toFile());
        sample.remember(0, 0, columns(0));
        sample.write(true);
        return Files.readAllBytes(file());
    }

    @Test
    void shortAndTruncatedRecordsMissWithoutLosingTheirNeighbour() throws Exception {
        byte[] good = sample();
        byte[] blob = Arrays.copyOfRange(good, 26, good.length);
        byte[][] bad = { {}, { 0 }, { 1, 2 }, { 1, 2, 3 }, { 0, 0, 0, 0 }, { 127, -1, -1, -1 },
            Arrays.copyOf(blob, blob.length - 1), Arrays.copyOf(blob, blob.length + 1), blob.clone() };
        bad[bad.length - 1][blob.length - 1] ^= 1;
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file()))) {
            out.write(good, 0, 8);
            out.writeInt(bad.length + 1);
            for (int i = 0; i < bad.length; i++) {
                out.writeShort(i + 1);
                out.writeLong(TIME);
                out.writeInt(bad[i].length);
                out.write(bad[i]);
            }
            out.write(good, 12, good.length - 12);
        }
        FreeColumnsCache cache = new FreeColumnsCache(directory.toFile());
        for (int i = 1; i <= bad.length; i++) {
            assertNull(cache.get(i, 0, TIME), "chunk " + i);
            assertNull(cache.get(i, 0, TIME));
        }
        assertNotNull(cache.get(0, 0, TIME));
        assertNull(cache.get(0, 0, TIME + 1));
        cache.remember(1, 0, columns(65536));
        cache.write(true);
        FreeColumnsCache reopened = new FreeColumnsCache(directory.toFile());
        assertEquals(65536, reopened.get(1, 0, TIME).runs.length);
        assertNotNull(reopened.get(0, 0, TIME));
    }

    @Test
    void failedWriteReleasesOtherPendingRegions() throws Exception {
        Path blocked = Files.createFile(directory.resolve("blocked"));
        FreeColumnsCache cache = new FreeColumnsCache(blocked.toFile());
        FreeColumns first = columns(1);
        cache.remember(0, 0, first);
        cache.remember(32, 0, first);
        cache.write(true);
        Field pending = FreeColumnsCache.class.getDeclaredField("pending");
        pending.setAccessible(true);
        cache.remember(64, 0, first);
        assertEquals(0, ((java.util.Map<?, ?>) pending.get(cache)).size());
    }

    @Test
    void invalidRegionHeaderOrDuplicateIndexCannotPublishColumns() throws Exception {
        byte[] good = sample();
        assertEquals(
            0x57464331,
            ByteBuffer.wrap(good)
                .getInt());
        for (int[] mutation : new int[][] { { 0, 0x57464332 }, { 4, -1 }, { 8, -1 }, { 8, 1025 }, { 12, -1 },
            { 22, -1 }, { 22, Integer.MAX_VALUE } }) {
            byte[] data = good.clone();
            ByteBuffer.wrap(data)
                .putInt(mutation[0], mutation[1]);
            Files.write(file(), data);
            assertNull(new FreeColumnsCache(directory.toFile()).get(0, 0, TIME));
        }
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file()))) {
            out.write(good, 0, 8);
            out.writeInt(2);
            out.write(good, 12, good.length - 12);
            out.write(good, 12, good.length - 12);
        }
        assertNull(new FreeColumnsCache(directory.toFile()).get(0, 0, TIME));
    }

    @Test
    void oversizedRecordsAreSkippedBeforeAllocationAndValidNeighboursSurvive() throws Exception {
        byte[] good = sample();
        try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(file().toFile(), "rw")) {
            out.write(good, 0, 8);
            out.writeInt(26);
            for (int i = 1; i <= 25; i++) {
                out.writeShort(i);
                out.writeLong(TIME);
                out.writeInt(4 << 20);
                out.seek(out.getFilePointer() + (4 << 20));
            }
            out.write(good, 12, good.length - 12);
        }
        FreeColumnsCache cache = new FreeColumnsCache(directory.toFile());
        assertNull(cache.get(1, 0, TIME));
        assertNotNull(cache.get(0, 0, TIME));
    }

    @Test
    void byteBudgetAlsoBoundsValidLookingRecordsAndPendingWrites() throws Exception {
        byte[] good = sample();
        int bytes = good.length - 26;
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file()))) {
            out.write(good, 0, 8);
            out.writeInt(2);
            out.write(good, 12, good.length - 12);
            out.writeShort(1);
            out.write(good, 14, good.length - 14);
        }
        FreeColumnsCache cache = new FreeColumnsCache(directory.toFile(), bytes);
        assertNotNull(cache.get(0, 0, TIME));
        assertNull(cache.get(1, 0, TIME));
        byte[] previous = Files.readAllBytes(file());
        cache.remember(2, 0, columns(0));
        cache.write(true);
        assertArrayEquals(previous, Files.readAllBytes(file()));
        cache.remember(32, 0, columns(0));
        cache.remember(32, 0, columns(0));
        cache.remember(64, 0, columns(0));
        assertNotNull(cache.get(32, 0, TIME));
        assertNull(cache.get(64, 0, TIME));
        cache.write(true);
        cache.remember(64, 0, columns(0));
        cache.write(true);
        assertNotNull(cache.get(32, 0, TIME));
        assertNotNull(cache.get(64, 0, TIME));
    }
}
