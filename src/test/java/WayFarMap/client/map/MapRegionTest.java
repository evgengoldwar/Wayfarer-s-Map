package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MapRegionTest {

    @TempDir
    Path folder;

    private Path part(String extension) {
        return folder.resolve("r.-1.2." + extension);
    }

    private void write() throws IOException {
        MapRegion region = new MapRegion(-1, 2);
        region.setPixel(4, 6, 0xFF123456, 64);
        region.setLight(4, 6, 7);
        region.setChunkTime(0, 0, 1234L, true);
        MapRegion.write(part("png").toFile(), region.snapshotForSave(), new MapRegion.IoTrace());
    }

    private MapDimension map() {
        return new MapDimension(0, folder.toFile(), null);
    }

    @Test
    void readsAllPartsAndLegacyTimeFiles() throws IOException {
        write();
        MapRegion region = map().getRegion(-1, 2, false);
        assertEquals(0xFF123456, region.getPixel(4, 6));
        assertEquals(64, region.getExtra(4, 6));
        assertEquals(7, region.getLight(4, 6));
        assertEquals(1234L, region.getChunkTime(0, 0));
        assertTrue(region.isFromTeammate(0, 0));
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(part("time"))))) {
            for (int i = 0; i < MapRegion.CHUNKS * MapRegion.CHUNKS; i++) {
                out.writeLong(25L);
            }
        }
        region = map().getRegion(-1, 2, false);
        assertEquals(25L, region.getChunkTime(0, 0));
        assertFalse(region.isFromTeammate(0, 0));
        Files.delete(part("time"));
        Files.delete(part("light"));
        Files.delete(part("dat"));
        assertEquals(
            0xFF123456,
            map().getRegion(-1, 2, false)
                .getPixel(4, 6));
    }

    @ParameterizedTest
    @ValueSource(strings = { "png", "dat", "time", "light", "magic", "width", "length", "orphan" })
    void damagedRegionPreservesEveryPart(String damage) throws IOException {
        write();
        if (damage.equals("magic") || damage.equals("width")) {
            byte[] data = Files.readAllBytes(part("png"));
            data[damage.equals("width") ? 16 : 0] = 127;
            Files.write(part("png"), data);
        } else if (damage.equals("length")) {
            try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(part("light")))) {
                out.write(new byte[MapRegion.SIZE * MapRegion.SIZE + 1]);
            }
        } else if (damage.equals("orphan")) {
            Files.delete(part("png"));
        } else {
            byte[] data = Files.readAllBytes(part(damage));
            Files.write(part(damage), Arrays.copyOf(data, data.length - 1));
        }
        Map<String, byte[]> originals = new HashMap<>();
        for (File file : folder.toFile()
            .listFiles()) {
            originals.put(file.getName(), Files.readAllBytes(file.toPath()));
        }
        MapDimension dimension = map();
        assertNull(dimension.peekRegion(-1, 2));
        assertFalse(dimension.isKnownMissing(-1, 2));
        assertEquals(
            0,
            dimension.getRegion(-1, 2, true)
                .getPixel(4, 6));
        for (File file : folder.toFile()
            .listFiles()) {
            int split = file.getName()
                .indexOf(".bad-");
            assertTrue(split > 0);
            assertArrayEquals(
                originals.remove(
                    file.getName()
                        .substring(0, split)),
                Files.readAllBytes(file.toPath()));
        }
        assertTrue(originals.isEmpty());
    }

    @Test
    void unavailableSidecarPreventsCreateAndRetries() throws Exception {
        write();
        byte[] image = Files.readAllBytes(part("png"));
        Path saved = Files.move(part("dat"), part("unmounted"));
        Files.createDirectory(part("dat"));
        ExecutorService loader = Executors.newSingleThreadExecutor();
        try {
            MapDimension dimension = new MapDimension(0, folder.toFile(), loader);
            assertNull(dimension.requestLod(-1, 2));
            loader.submit(() -> {})
                .get();
            assertNull(dimension.requestLod(-1, 2));
            assertFalse(dimension.isKnownMissing(-1, 2));
            MapDimension full = new MapDimension(0, folder.toFile(), loader);
            assertFalse(full.prepareRegion(-1, 2));
            loader.submit(() -> {})
                .get();
            assertFalse(full.prepareRegion(-1, 2));
            assertNull(full.getRegion(-1, 2, true));
            assertFalse(full.isKnownMissing(-1, 2));
            assertArrayEquals(image, Files.readAllBytes(part("png")));
            Files.delete(part("dat"));
            Files.move(saved, part("dat"));
            assertEquals(
                64,
                full.getRegion(-1, 2, true)
                    .getExtra(4, 6));
            assertNotNull(dimension.getRegion(-1, 2, false));
        } finally {
            loader.shutdownNow();
        }
    }

    @Test
    void failedSaveCannotEvictAndRetriesWithoutNewEdits() throws Exception {
        write();
        MapDimension dimension = map();
        MapRegion region = dimension.getRegion(-1, 2, true);
        byte[] original = Files.readAllBytes(part("png"));
        region.setPixel(4, 6, 0xFFABCDEF);
        Path blocked = Files.createDirectory(part("png.tmp"));
        Path child = Files.createFile(blocked.resolve("in-use")); // ImageIO can remove an empty directory.
        ExecutorService writer = Executors.newSingleThreadExecutor();
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                dimension.save(writer)
                    .get(0)
                    .get();
                assertArrayEquals(original, Files.readAllBytes(part("png")));
                assertFalse(region.isSaving());
                assertTrue(region.isSaveDirty());
                dimension.retain((x, z) -> false);
                assertTrue(dimension.isInMemory(-1, 2));
            }
            assertTrue(
                dimension.save(writer)
                    .isEmpty());
            Files.delete(child);
            Files.delete(blocked);
            dimension.save(writer, true)
                .get(0)
                .get();
            assertFalse(region.isSaveDirty());
            dimension.retain((x, z) -> false);
            assertFalse(dimension.isInMemory(-1, 2));
            assertEquals(
                0xFFABCDEF,
                map().getRegion(-1, 2, false)
                    .getPixel(4, 6));
        } finally {
            writer.shutdownNow();
        }
    }

    @Test
    void firstCompletionDoesNotReleaseASecondSnapshot() {
        MapDimension dimension = map();
        MapRegion region = dimension.getRegion(3, 5, true);
        region.setPixel(1, 2, 0xFF770000);
        region.snapshotForSave();
        region.setPixel(1, 2, 0xFF007700);
        region.snapshotForSave();
        region.onSaved(true);
        assertTrue(region.isSaving());
        dimension.retain((x, z) -> false);
        assertTrue(dimension.isInMemory(3, 5));
        region.onSaved(true);
        assertFalse(region.isSaving());
        dimension.retain((x, z) -> false);
        assertFalse(dimension.isInMemory(3, 5));
    }

    @Test
    void displayMissCannotAuthorizeOverwritingARestoredFile() throws IOException {
        MapDimension dimension = map();
        assertNull(dimension.getRegion(-1, 2, false));
        assertTrue(dimension.isKnownMissing(-1, 2));
        write();
        assertEquals(
            0xFF123456,
            dimension.getRegion(-1, 2, true)
                .getPixel(4, 6));
        assertFalse(dimension.isKnownMissing(-1, 2));
    }

    @Test
    void cannotCreateWhenOneDamagedPartCannotBeMoved() throws IOException {
        write();
        Files.write(part("png"), new byte[] { 1, 2 });
        Path light = Files.move(part("light"), part("unmounted"));
        Files.createDirectory(part("light"));
        MapDimension dimension = map();
        assertNull(dimension.getRegion(-1, 2, true));
        assertFalse(dimension.isKnownMissing(-1, 2));
        assertArrayEquals(new byte[] { 1, 2 }, Files.readAllBytes(part("png")));
        Files.delete(part("light"));
        Files.move(light, part("light"));
        assertNotNull(dimension.getRegion(-1, 2, true));
        assertEquals(
            4,
            folder.toFile()
                .list((dir, name) -> name.contains(".bad-")).length);
    }
}
