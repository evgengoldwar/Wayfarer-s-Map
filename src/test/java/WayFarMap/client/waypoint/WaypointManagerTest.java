package WayFarMap.client.waypoint;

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

@ResourceLock("waypoints")
class WaypointManagerTest {

    @TempDir
    Path world;

    private final WaypointManager manager = WaypointManager.INSTANCE;

    @AfterEach
    void unload() {
        manager.unload();
    }

    @Test
    void anEditCannotReplaceAnUnreadableSave() throws IOException {
        Path file = Files.createDirectory(world.resolve("waypoints.json"));
        manager.load(world.toFile());
        assertFalse(manager.isLoaded());
        manager.addWaypoint(new Waypoint("Mine", 1, 2, 3, 0));
        assertTrue(Files.isDirectory(file));
        assertFalse(Files.exists(world.resolve("waypoints.json.bak")));
    }

    @Test
    void placingPresetRecreatesMissingFileAndKeepsExistingPointsAcrossBothSaves() throws IOException {
        Path file = world.resolve("waypoints.json");
        manager.load(world.toFile());
        manager.addWaypoint(new Waypoint("Home", 7, 64, 1, 0));
        Files.delete(file);
        Waypoint preset = new Waypoint("Mine", 0, 0, 0, 0);
        preset.group = "Mining";
        WaypointPresets.place(preset, -13, 14, 86, -1);

        String backup = new String(Files.readAllBytes(world.resolve("waypoints.json.bak")), StandardCharsets.UTF_8);
        assertTrue(backup.contains("Home"));
        assertTrue(backup.contains("Mining")); // The first save creates this group.
        manager.unload();
        manager.load(world.toFile());
        assertEquals(
            2,
            manager.getWaypoints()
                .size());
        assertEquals(
            "Home",
            manager.getWaypoints()
                .get(0).name);
        assertEquals(
            "Mining",
            manager.getWaypoints()
                .get(1).group);
        assertEquals(
            -1,
            manager.getWaypoints()
                .get(1).dimension);
    }
}
