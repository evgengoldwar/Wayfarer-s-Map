package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RegionPublicationTest {

    @TempDir
    Path folder;

    private void save(int value) throws IOException {
        MapRegion region = new MapRegion(0, 0);
        region.setPixel(1, 1, 0xFF000000 | value, value);
        region.setLight(1, 1, value);
        region.setChunkTime(0, 0, value, true);
        MapRegion.write(image(), region.snapshotForSave(), new MapRegion.IoTrace());
    }

    private File image() {
        return MapRegion.getFile(folder.toFile(), 0, 0);
    }

    private void verify(int value) throws IOException {
        MapRegion loaded = MapRegion.read(image(), 0, 0);
        assertEquals(0xFF000000 | value, loaded.getPixel(1, 1));
        assertEquals(value, loaded.getExtra(1, 1));
        assertEquals(value, loaded.getLight(1, 1));
        assertEquals(value, loaded.getChunkTime(0, 0));
    }

    @Test
    void failureWritingLastLayerDoesNotExposeHalfOfTheNewSnapshot() throws IOException {
        save(3);
        Path blocked = Files.createDirectory(folder.resolve("r.0.0.time.tmp"));
        assertThrows(IOException.class, () -> save(7));
        verify(3);
        Files.delete(blocked);
        save(7);
        verify(7);
    }

    @Test
    void replacingWithAnUnlitRegionCannotResurrectOldLayers() throws IOException {
        save(3);
        MapRegion replacement = new MapRegion(0, 0);
        replacement.setPixel(1, 1, 0xFF121212);
        MapRegion.write(image(), replacement.snapshotForSave(), new MapRegion.IoTrace());
        MapRegion read = MapRegion.read(image(), 0, 0);
        assertEquals(0, read.getLight(1, 1));
        assertEquals(0, read.getExtra(1, 1));
    }

    /** Simulate process exit after zero through four moves, with the old generation still in the other slots. */
    private Path interruptPublication(int moved) throws IOException {
        save(9);
        String[] extensions = { "png", "dat", "light", "time" };
        byte[][] data = new byte[extensions.length][];
        ByteBuffer manifest = ByteBuffer.allocate(36)
            .putInt(0x57465201);
        for (int i = 0; i < extensions.length; i++) {
            data[i] = Files.readAllBytes(folder.resolve("r.0.0." + extensions[i]));
            CRC32 crc = new CRC32();
            crc.update(data[i]);
            manifest.putLong(crc.getValue());
        }
        save(2);
        for (int i = 0; i < extensions.length; i++) {
            Files.write(folder.resolve("r.0.0." + extensions[i] + (i < moved ? "" : ".tmp")), data[i]);
        }
        return Files.write(folder.resolve("r.0.0.png.pending"), manifest.array());
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3, 4 })
    void restartsAtEveryPublicationBoundary(int moves) throws IOException {
        Path pending = interruptPublication(moves);
        verify(9);
        assertFalse(Files.exists(pending));
        verify(9);
    }

    @Test
    void damagedTransactionIsNotAdoptedOrOverwrittenAsEmpty() throws IOException {
        Path pending = interruptPublication(1);
        Files.write(folder.resolve("r.0.0.dat.tmp"), new byte[] { 1 });
        assertThrows(IOException.class, () -> MapRegion.read(image(), 0, 0));
        MapDimension dimension = new MapDimension(0, folder.toFile(), null);
        assertNull(dimension.getRegion(0, 0, true));
        assertThrows(IOException.class, () -> save(7));
        assertTrue(Files.exists(pending));
        MapRegion.deleteFiles(folder.toFile(), 0, 0);
        assertTrue(MapRegion.missing(image()));
        assertFalse(Files.exists(folder.resolve("r.0.0.dat.tmp")));
        assertFalse(Files.exists(folder.resolve("r.0.0.time.tmp")));
    }

    @Test
    void deletedOwnerCannotPublishOrLeaveUncommittedLayers() {
        MapRegion old = new MapRegion(0, 0);
        old.deleted = true;
        assertThrows(
            IOException.class,
            () -> MapRegion.write(image(), old.snapshotForSave(), new MapRegion.IoTrace(), old));
        assertEquals(
            0,
            folder.toFile()
                .list().length);
    }

    @Test
    void repeatedParallelReadsNeverCombineLayersFromDifferentSaves() throws Exception {
        save(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> writer = workers.submit(() -> {
                start.await();
                for (int i = 2; i < 12; i++) save(i);
                return null;
            });
            Future<?> reader = workers.submit(() -> {
                start.countDown();
                for (int i = 0; i < 30; i++) {
                    MapRegion r = MapRegion.read(image(), 0, 0);
                    int value = r.getExtra(1, 1);
                    assertEquals(value, r.getPixel(1, 1) & 255);
                    assertEquals(value, r.getLight(1, 1));
                    assertEquals(value, r.getChunkTime(0, 0));
                }
                return null;
            });
            writer.get(20, TimeUnit.SECONDS);
            reader.get(20, TimeUnit.SECONDS);
            verify(11);
        } finally {
            workers.shutdownNow();
        }
    }
}
