package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.client.map.export.TilePyramid;

class FlatExportTest {

    @TempDir
    Path folder;

    private static void write(Path directory, int pixel) throws IOException {
        MapRegion region = new MapRegion(-1, 2);
        region.setPixel(0, 0, pixel);
        MapRegion
            .write(MapRegion.getFile(directory.toFile(), -1, 2), region.snapshotForSave(), new MapRegion.IoTrace());
    }

    /** Simulate the first save being interrupted after the ready marker and before the first move. */
    private static void stage(Path directory) throws IOException {
        try (DataOutputStream journal = new DataOutputStream(
            Files.newOutputStream(directory.resolve("r.-1.2.png.pending")))) {
            journal.writeInt(0x57465201);
            for (String extension : new String[] { "png", "dat", "light", "time" }) {
                Path file = directory.resolve("r.-1.2." + extension);
                if (Files.exists(file)) {
                    CRC32 crc = new CRC32();
                    crc.update(Files.readAllBytes(file));
                    journal.writeLong(crc.getValue());
                    Files.move(file, directory.resolve(file.getFileName() + ".tmp"));
                } else {
                    journal.writeLong(-1L);
                }
            }
        }
    }

    @Test
    void enumeratesFirstSaveEvenBeforeTheImageWasPublished() throws IOException {
        write(folder, 0xFFAABBCC);
        stage(folder);
        FlatExport source = new FlatExport(new MapDimension(0, folder.toFile(), null), 1);
        assertTrue(
            source.tiles()
                .contains(TilePyramid.key(-1, 2)));
        assertEquals(0xFFAABBCC, source.render(-1, 2)[0]);
        assertFalse(Files.exists(folder.resolve("r.-1.2.png.pending")));
    }

    @Test
    void recoversPrimaryBeforeUsingFallbackAndFailsClosedOnUnreadableJournal() throws IOException {
        Path bare = Files.createDirectory(folder.resolve("bare"));
        write(folder, 0xFF112233);
        write(bare, 0xFFABCDEF);
        stage(bare);
        MapDimension dimension = new MapDimension(0, bare.toFile(), null, folder.toFile());
        assertEquals(0xFFABCDEF, new FlatExport(dimension, 1).render(-1, 2)[0]);
        stage(bare);
        Files.write(bare.resolve("r.-1.2.png.pending"), new byte[] { 1, 2 });
        assertThrows(IOException.class, () -> new FlatExport(dimension, 1).render(-1, 2));
    }
}
