package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapFoldersTest {

    @TempDir
    Path root;

    @Test
    void failedMoveDoesNotAuthorizeAccessToAnotherWorldAndCanRetry() throws IOException {
        Path account = Files.createDirectory(root.resolve("player-X"));
        assertTrue(MapFolders.ensureSeed(account.toFile(), "101"));
        Files.write(account.resolve("waypoints.json"), new byte[] { 42 });
        File blocked = new File(account.toString()) {

            private static final long serialVersionUID = 1L;

            @Override
            public boolean renameTo(File destination) {
                return false;
            }
        };
        assertFalse(MapFolders.ensureSeed(blocked, "-2"));
        assertArrayEquals("101".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(account.resolve("world.txt")));
        assertTrue(MapFolders.ensureSeed(account.toFile(), "-2"));
        assertFalse(Files.exists(account.resolve("waypoints.json")));
        File[] old = root.toFile()
            .listFiles(
                file -> file.getName()
                    .startsWith("player-X-seed101-"));
        assertEquals(1, old.length);
        assertArrayEquals(
            new byte[] { 42 },
            Files.readAllBytes(
                old[0].toPath()
                    .resolve("waypoints.json")));
        assertTrue(MapFolders.ensureSeed(account.toFile(), "-2"));
        assertEquals(
            2,
            root.toFile()
                .list().length);
    }

    @Test
    void missingLegacyMarkerIsAllowedButAnUnreadableMarkerIsNot() throws IOException {
        Path path = root.resolve("world.txt");
        Files.createDirectory(path);
        assertFalse(MapFolders.ensureSeed(root.toFile(), "18"));
        Files.delete(path);
        Files.createFile(path);
        assertFalse(MapFolders.ensureSeed(root.toFile(), "18"));
        Files.delete(path);
        Files.createFile(root.resolve("waypoints.json"));
        assertTrue(MapFolders.ensureSeed(root.toFile(), "18"));
        assertTrue(Files.exists(root.resolve("waypoints.json")));
        assertEquals("Мир 1", MapFolders.worldFolderName("Мир 1"));
        assertEquals("Мир_1", MapFolders.worldFolderName("Мир_1"));
        assertEquals("_", MapFolders.worldFolderName(".."));
    }
}
