package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapCleanerTest {

    @TempDir
    Path folder;

    @Test
    void cleanDoesNotFollowLinksToUnrelatedDirectories() throws IOException {
        Path world = Files.createDirectory(folder.resolve("world"));
        Path dimension = Files.createDirectory(world.resolve("dim0"));
        Path external = Files.createDirectory(folder.resolve("external"));
        Path keep = Files.write(external.resolve("keep"), new byte[7]);
        Files.createSymbolicLink(dimension.resolve("biomes"), external);
        Files.createSymbolicLink(dimension.resolve("blocks"), external);
        Path linkedDimension = Files.createSymbolicLink(world.resolve("dim1"), external);
        Path logs = Files.createSymbolicLink(world.resolve("logs"), external);

        assertEquals(0, MapCleaner.size(dimension.toFile()));
        assertEquals(0, MapCleaner.size2d(linkedDimension.toFile()));
        assertEquals(0, MapCleaner.deleteAll(world.toFile(), false));
        assertEquals(0, MapCleaner.deleteAll(world.toFile(), true));
        assertEquals(0, MapCleaner.delete2d(linkedDimension.toFile()));
        assertEquals(0, MapCleaner.clearLogs(logs.toFile()));
        assertTrue(Files.isRegularFile(keep));
        assertTrue(Files.isSymbolicLink(linkedDimension));
    }

    @Test
    void onlyRecognisedFilesCountAndColumnsBelongToThreeDimensions() throws IOException {
        Path dimension = Files.createDirectory(folder.resolve("dim0"));
        Path text = Files.write(dimension.resolve("notes.txt"), new byte[11]);
        Path pictures = Files.createDirectories(dimension.resolve("caves/photos"));
        Path unrelated = Files.write(pictures.resolve("r.1.1.png"), new byte[7]);
        Path cave = Files.createDirectories(dimension.resolve("caves/3/bare"));
        Files.write(cave.resolve("r.-1.4.png"), new byte[1]);
        Files.write(cave.resolve("r.-1.4.png.pending"), new byte[2]);
        Files.write(cave.resolve("r.-1.4.time.tmp"), new byte[3]);
        Path cache = Files.write(
            Files.createDirectory(dimension.resolve("columns"))
                .resolve("c.0.0.wfc"),
            new byte[8]);
        Path blocks = Files.createDirectory(dimension.resolve("blocks"));
        Path photo = Files.write(blocks.resolve("photo.png"), new byte[4]);
        Files.write(blocks.resolve("r.0.-2.wfb"), new byte[9]);
        assertEquals(6, MapCleaner.size2d(dimension.toFile()));
        assertEquals(17, MapCleaner.size3d(dimension.toFile()));
        assertEquals(6, MapCleaner.delete2d(dimension.toFile()));
        assertTrue(Files.exists(cache));
        assertEquals(17, MapCleaner.delete3d(dimension.toFile()));
        assertTrue(Files.exists(photo));
        assertTrue(Files.exists(text));
        assertTrue(Files.exists(unrelated));
    }

    @Test
    void logCleanupPreservesUnrelatedFiles() throws IOException {
        Path logs = Files.createDirectory(folder.resolve("logs"));
        Path text = Files.write(logs.resolve("personal.log"), new byte[2]);
        Files.write(logs.resolve("3d-2026-12-30_12-03-53.log"), new byte[3]);
        assertEquals(3, MapCleaner.clearLogs(logs.toFile()));
        assertTrue(Files.exists(text));
    }
}
