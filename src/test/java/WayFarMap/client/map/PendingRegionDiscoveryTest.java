package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
class PendingRegionDiscoveryTest {

    @TempDir
    Path world;

    private void upload() {
        new TeamMapClient.Backfill(world.toFile(), "test", Collections.emptyList(), true, 456).run();
    }

    @Test
    void incompletePublicationCannotAdvanceTheUploadCursor() throws Exception {
        Path directory = Files.createDirectory(world.resolve("dim0"));
        Files.write(directory.resolve("r.-1.2.png.pending"), new byte[] { 1, 2 });
        upload();
        assertFalse(Files.exists(world.resolve("team-test.v3.dat")));
    }

    @Test
    void recoversBeforeSkippingAnOldImageAndItsBiomeLayer() throws Exception {
        Path directory = Files.createDirectory(world.resolve("dim0"));
        Path biomes = Files.createDirectory(directory.resolve("biomes"));
        for (Path layer : new Path[] { directory, biomes }) {
            FlatExportTest.write(layer, 0xFFAABBCC);
            FlatExportTest.stage(layer);
        }
        Path image = directory.resolve("r.-1.2.png");
        Files.write(image, new byte[] { 1 });
        Files.setLastModifiedTime(image, FileTime.fromMillis(10));
        Files.write(world.resolve("team-test.v3.dat"), Collections.singletonList("dim0.surface=200"));
        upload();
        for (Path layer : new Path[] { directory, biomes }) {
            assertFalse(Files.exists(layer.resolve("r.-1.2.png.pending")));
            assertEquals(
                0xFFAABBCC,
                MapRegion.read(
                    layer.resolve("r.-1.2.png")
                        .toFile(),
                    -1,
                    2)
                    .getPixel(0, 0));
        }
    }

    @Test
    void savedDimensionsIncludeUnpublishedRegionsButDoNotFollowLinkedDirectories() throws Exception {
        Path directory = Files.createDirectory(world.resolve("dim0"));
        Path other = Files.createDirectory(world.resolve("another"));
        FlatExportTest.write(other, 0xFFAABBCC);
        Files.createSymbolicLink(directory.resolve("link"), other);
        assertFalse(MapManager.hasMapData(directory.toFile()));
        FlatExportTest.stage(other);
        assertTrue(MapManager.hasMapData(other.toFile()));
    }
}
