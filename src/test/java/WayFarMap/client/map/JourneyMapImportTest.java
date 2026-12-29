package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import WayFarMap.client.waypoint.WaypointManager;

@ResourceLock("waypoints")
class JourneyMapImportTest {

    @TempDir
    Path folder;

    @AfterEach
    void unload() {
        WaypointManager.INSTANCE.unload();
    }

    @Test
    void malformedFilesDoNotPreventCompletionOrHideValidNeighbours() throws IOException {
        Path source = folder.resolve("source");
        Path target = folder.resolve("target");
        Path day = Files.createDirectories(source.resolve("DIM0/day"));
        Files.write(day.resolve("0,0.png"), new byte[] { 1, 2 });
        Files.write(day.resolve("99999999999,0.png"), new byte[0]);
        BufferedImage image = new BufferedImage(MapRegion.SIZE, MapRegion.SIZE, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 2, 0xFF123456);
        ImageIO.write(
            image,
            "png",
            day.resolve("1,1.png")
                .toFile());

        Path waypoints = Files.createDirectories(source.resolve("waypoints"));
        Files.write(waypoints.resolve("broken.json"), "{".getBytes(StandardCharsets.UTF_8));
        Files
            .write(waypoints.resolve("invalid.json"), "{x:0,y:1,z:0,dimensions:[{}]}".getBytes(StandardCharsets.UTF_8));
        Files.write(
            waypoints.resolve("valid.json"),
            "{name:'Home',x:-9,y:64,z:17,dimensions:[-1,0]}".getBytes(StandardCharsets.UTF_8));
        WaypointManager manager = WaypointManager.INSTANCE;
        manager.load(target.toFile());
        JourneyMapImport.importFrom(source.toFile(), target.toFile());

        assertTrue(Files.isRegularFile(target.resolve("journeymap-imported")));
        assertEquals(
            2,
            manager.getWaypoints()
                .size());
        assertEquals(
            -2,
            manager.getWaypoints()
                .get(0).x);
        assertEquals(
            -9,
            manager.getWaypoints()
                .get(1).x);
        assertEquals(
            0xFF123456,
            MapRegion.read(
                target.resolve("dim0/r.1.1.png")
                    .toFile(),
                1,
                1)
                .getPixel(1, 2));
    }

    @ParameterizedTest
    @ValueSource(strings = { "DIM0/day/0,0.png", "waypoints/one.json" })
    void inaccessibleFileStillNeedsRetry(String relative) throws IOException {
        Path source = folder.resolve("source");
        Path target = folder.resolve("target");
        Path marker = target.resolve("journeymap-imported");
        Path blocked = Files.createDirectories(source.resolve(relative));
        JourneyMapImport.importFrom(source.toFile(), target.toFile());
        assertFalse(Files.exists(marker));
        Files.delete(blocked);
        JourneyMapImport.importFrom(source.toFile(), target.toFile());
        assertTrue(Files.isRegularFile(marker));
    }
}
