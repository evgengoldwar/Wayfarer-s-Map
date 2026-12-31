package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import WayFarMap.client.waypoint.WaypointManager;

@ResourceLock("waypoints")
class JourneyMapPersistenceTest {

    @TempDir
    Path folder;

    private final WaypointManager manager = WaypointManager.INSTANCE;

    @AfterEach
    void unload() {
        manager.unload();
    }

    private Path source() throws IOException {
        Path source = folder.resolve("source");
        Path waypoints = Files.createDirectories(source.resolve("waypoints"));
        byte[] home = "{name:'Base',x:1,y:2,z:3,dimensions:[0,0]}".getBytes(StandardCharsets.UTF_8);
        Files.write(waypoints.resolve("home.json"), home);
        Files.write(waypoints.resolve("duplicate.json"), home);
        return source;
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void failedSaveMustRetryEvenWhenWaypointsAreAlreadyInMemory(boolean restart) throws IOException {
        Path source = source();
        Path world = Files.createDirectory(folder.resolve("world"));
        Path marker = world.resolve("journeymap-imported");
        Path notice = world.resolve("journeymap-import-notice");
        Path file = world.resolve("waypoints.json");
        manager.load(world.toFile());
        Files.createDirectory(file);
        Path obstacle = Files.createFile(file.resolve("keep"));
        for (int attempt = 0; attempt < 2; attempt++) {
            JourneyMapImport.importFrom(source.toFile(), world.toFile());
            assertFalse(Files.exists(marker));
            assertFalse(Files.exists(notice));
            assertEquals(
                1,
                manager.getWaypoints()
                    .size());
            assertTrue(Files.exists(obstacle));
        }
        if (restart) manager.unload();
        Files.delete(obstacle);
        Files.delete(file);
        if (restart) manager.load(world.toFile());
        JourneyMapImport.importFrom(source.toFile(), world.toFile());
        assertTrue(Files.isRegularFile(marker));
        assertTrue(Files.isRegularFile(file));
        assertTrue(Files.isRegularFile(source.resolve("waypoints/home.json")));
        manager.unload();
        manager.load(world.toFile());
        assertEquals(
            1,
            manager.getWaypoints()
                .size());
        assertEquals(
            1,
            manager.getGroups()
                .size());
        assertEquals(
            "Base",
            manager.getWaypoints()
                .get(0).name);
        assertEquals(
            JourneyMapImport.GROUP,
            manager.getWaypoints()
                .get(0).group);
    }

    @Test
    void neverPublishCompletionInAnotherWorld() throws IOException {
        Path world = Files.createDirectory(folder.resolve("world"));
        Path other = Files.createDirectory(folder.resolve("other"));
        manager.load(other.toFile());
        JourneyMapImport.importFrom(source().toFile(), world.toFile());
        assertFalse(Files.exists(world.resolve("journeymap-imported")));
        assertFalse(Files.exists(other.resolve("waypoints.json")));
        assertTrue(
            manager.getWaypoints()
                .isEmpty());
    }
}
