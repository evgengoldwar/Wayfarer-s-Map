package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.io.SafeFile;

class BlockStoreTest {

    @TempDir
    Path folder;

    private BlockStore store() {
        return new BlockStore(0, folder.toFile(), (s, x, z, top, box, added) -> {});
    }

    private Path region() throws IOException {
        return Files.createDirectories(folder.resolve("blocks"))
            .resolve("r.0.0.wfb");
    }

    private void assertPreserved(byte[] original) throws IOException {
        Path file = region();
        try (Stream<Path> files = Files.list(file.getParent())) {
            Path saved = files.filter(
                p -> p.getFileName()
                    .toString()
                    .startsWith(file.getFileName() + ".bad-"))
                .findFirst()
                .get();
            assertArrayEquals(original, Files.readAllBytes(saved));
        }
    }

    private static boolean put(BlockStore store, int x) {
        ChunkBlocks chunk = new ChunkBlocks(0, 0, new int[256], new int[256], new int[256], new int[256]);
        return store.put(x, 0, chunk, new long[7], null);
    }

    @Test
    void roundTrip() throws IOException {
        BlockStore store = store();
        assertTrue(put(store, 0));
        store.save();
        byte[] original = Files.readAllBytes(region());
        BlockStore reopened = store();
        assertEquals(0, reopened.top(0, 0));
        assertNotNull(reopened.chunk(0, 0));
        reopened.save();
        assertArrayEquals(original, Files.readAllBytes(region()));
    }

    @Test
    void cutHeader() throws IOException {
        byte[] original = { 'W', 'F', 'B', '1', 42 };
        Files.write(region(), original);
        BlockStore store = store();
        store.loadHeader(0, 0);
        assertTrue(put(store, 0));
        store.save();
        assertPreserved(original);
    }

    @Test
    void wrongMagic() throws IOException {
        byte[] original = { 'O', 'O', 'P', 'S' };
        Files.write(region(), original);
        BlockStore store = store();
        assertTrue(put(store, 0));
        store.save();
        assertPreserved(original);
    }

    @Test
    void newerFormatIsNotOverwritten() throws IOException {
        byte[] original = { 'W', 'F', 'B', '2' };
        Files.write(region(), original);
        BlockStore store = store();
        store.loadHeader(0, 0);
        assertFalse(store.headerKnown(0, 0));
        assertFalse(put(store, 0));
        store.save();
        assertArrayEquals(original, Files.readAllBytes(region()));
    }

    @Test
    void unavailableHeaderIsRetried() throws IOException {
        BlockStore first = store();
        assertTrue(put(first, 0));
        first.save();
        Path file = region();
        byte[] original = Files.readAllBytes(file);
        // A directory in the way reliably causes an I/O error even when run as root.
        Path saved = Files.move(file, folder.resolve("unmounted"));
        Files.createDirectory(file);
        BlockStore reopened = store();
        reopened.loadHeader(0, 0);
        assertFalse(reopened.headerKnown(0, 0));
        assertFalse(put(reopened, 1));
        reopened.save();
        Files.delete(file);
        Files.move(saved, file);
        assertArrayEquals(original, Files.readAllBytes(file));
        assertTrue(put(reopened, 1));
        reopened.save();
        assertNotNull(store().chunk(0, 0));
        assertNotNull(store().chunk(1, 0));
    }

    private byte[] twoChunks() throws IOException {
        BlockStore store = store();
        assertTrue(put(store, 0));
        assertTrue(put(store, 1));
        store.save();
        return Files.readAllBytes(region());
    }

    private void assertSalvaged(byte[] damaged) throws IOException {
        Files.write(region(), damaged);
        BlockStore store = store();
        assertNotNull(store.chunk(0, 0));
        assertNull(store.chunk(1, 0));
        assertEquals(0, store.time(1, 0));
        assertEquals(-1, store.top(1, 0));
        store.save();
        assertPreserved(damaged);
        BlockStore reopened = store();
        assertNotNull(reopened.chunk(0, 0));
        assertNull(reopened.chunk(1, 0));
    }

    @Test
    void cutBodyKeepsOnlyCompleteChunks() throws IOException {
        byte[] bytes = twoChunks();
        assertSalvaged(Arrays.copyOf(bytes, bytes.length - 1));
    }

    @Test
    void impossibleLengthIsRejectedBeforeAllocation() throws IOException {
        byte[] bytes = twoChunks();
        // Magic, one 16-byte entry, and 12 bytes before the length in the second entry.
        ByteBuffer.wrap(bytes)
            .putInt(4 + 16 + 12, Integer.MAX_VALUE);
        assertSalvaged(bytes);
    }

    @Test
    void negativeLengthIsRejected() throws IOException {
        byte[] bytes = twoChunks();
        ByteBuffer.wrap(bytes)
            .putInt(4 + 16 + 12, -1);
        assertSalvaged(bytes);
    }

    @Test
    void legacyZeroLengthEntryDoesNotHideFollowingChunks() throws IOException {
        // A genuine old file contains a timestamp but no bytes for the missing chunk.
        BlockStore initial = store();
        assertTrue(put(initial, 0));
        assertTrue(put(initial, 2));
        initial.save();
        byte[] bytes = Files.readAllBytes(region());
        ByteBuffer.wrap(bytes)
            .putLong(4 + 16, 123L)
            .putShort(4 + 16 + 10, (short) 63);
        Files.write(region(), bytes);

        BlockStore loaded = store();
        loaded.loadHeader(0, 0);
        assertEquals(0, loaded.time(1, 0));
        assertEquals(-1, loaded.top(1, 0));
        assertNotNull(loaded.chunk(0, 0));
        assertNull(loaded.chunk(1, 0));
        assertNotNull(loaded.chunk(2, 0));
        assertArrayEquals(bytes, Files.readAllBytes(region()));
        assertTrue(put(loaded, 3));
        loaded.save();
        BlockStore reopened = store();
        assertNotNull(reopened.chunk(2, 0));
        assertNotNull(reopened.chunk(3, 0));
        assertNull(reopened.chunk(1, 0));
    }

    @Test
    void zeroLengthWithUnaccountedPayloadStillPreservesOriginal() throws IOException {
        byte[] bytes = twoChunks();
        ByteBuffer.wrap(bytes)
            .putInt(4 + 16 + 12, 0);
        assertSalvaged(bytes);
    }

    @Test
    void unaccountedBytesArePreserved() throws IOException {
        byte[] bytes = twoChunks();
        byte[] damaged = Arrays.copyOf(bytes, bytes.length + 1);
        Files.write(region(), damaged);
        BlockStore store = store();
        assertNotNull(store.chunk(0, 0));
        assertNotNull(store.chunk(1, 0));
        store.save();
        assertPreserved(damaged);
        assertArrayEquals(bytes, Files.readAllBytes(region()));
    }

    @Test
    void unavailableBodyCannotBeEditedAndIsRetried() throws IOException {
        byte[] original = twoChunks();
        Path file = region();
        BlockStore store = store();
        store.loadHeader(0, 0);
        Path saved = Files.move(file, folder.resolve("unmounted"));
        Files.createDirectory(file);
        assertNull(store.chunk(0, 0));
        assertNull(store.regionBlobs(0, 0));
        assertNull(store.chunkBlob(0, 0));
        assertFalse(put(store, 2));
        assertFalse(store.remove(0, 0));
        store.save();
        Files.delete(file);
        Files.move(saved, file);
        store.save();
        assertArrayEquals(original, Files.readAllBytes(file));
        assertTrue(put(store, 2));
        store.save();
        BlockStore reopened = store();
        assertNotNull(reopened.chunk(0, 0));
        assertNotNull(reopened.chunk(1, 0));
        assertNotNull(reopened.chunk(2, 0));
    }

    @Test
    void uncheckedWriteFailureIsRetriedWithoutAnotherEdit() throws IOException {
        byte[] original = twoChunks();
        BlockStore store = store();
        assertTrue(put(store, 2));
        boolean[] attempted = { false };
        store.save((file, contents) -> SafeFile.replace(file, out -> {
            contents.write(out);
            attempted[0] = true;
            throw new IllegalStateException("Injected failure after serialization");
        }));
        assertTrue(attempted[0]);
        assertArrayEquals(original, Files.readAllBytes(region()));
        store.save();
        assertNotNull(store().chunk(2, 0));
    }

    @Test
    void failedSaveIsRetriedWithoutAnotherEdit() throws IOException {
        byte[] original = twoChunks();
        Path file = region();
        BlockStore store = store();
        assertTrue(put(store, 2));
        Path blocks = file.getParent();
        Path saved = Files.move(blocks, folder.resolve("unmounted"));
        Files.createFile(blocks);
        store.save();
        Files.delete(blocks);
        Files.move(saved, blocks);
        assertArrayEquals(original, Files.readAllBytes(file));
        store.save();
        BlockStore reopened = store();
        assertNotNull(reopened.chunk(0, 0));
        assertNotNull(reopened.chunk(1, 0));
        assertNotNull(reopened.chunk(2, 0));
    }
}
