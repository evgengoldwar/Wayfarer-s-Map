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
}
