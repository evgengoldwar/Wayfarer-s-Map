package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RegionPathSafetyTest {

    @TempDir
    Path folder;

    private static void set(MapManager manager, String name, Object value) throws Exception {
        Field field = MapManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(manager, value);
    }

    private static MapManager manager(Path world) throws Exception {
        Constructor<MapManager> constructor = MapManager.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        MapManager manager = constructor.newInstance();
        File dim = world.resolve("dim0")
            .toFile();
        set(manager, "worldDirectory", world.toFile());
        set(manager, "dimensionDirectory", dim);
        set(manager, "surface", new MapDimension(0, dim, null).withPlantless());
        set(manager, "biomes", new MapDimension(0, new File(dim, "biomes"), null));
        return manager;
    }

    private static Path image(Path layer) throws Exception {
        return Files.createFile(
            Files.createDirectories(layer)
                .resolve("r.-1.2.png"));
    }

    @Test
    void deleteFlatRegionOnlyAffectsRealLayersOfItsWorld() throws Exception {
        Path world = Files.createDirectory(folder.resolve("world"));
        Path dim = world.resolve("dim0");
        Path surface = image(dim);
        Path bare = image(dim.resolve("bare"));
        Path cave = image(dim.resolve("caves/3"));
        Path external = image(folder.resolve("other"));
        Path foreign = image(dim.resolve("caves/photos"));
        Files.createSymbolicLink(dim.resolve("biomes"), external.getParent());
        Files.createSymbolicLink(dim.resolve("caves/3/bare"), external.getParent());
        Files.createSymbolicLink(dim.resolve("caves/4"), external.getParent());
        manager(world).deleteFlatRegion(0, -1, 2);
        assertTrue(Files.isRegularFile(external));
        assertTrue(Files.isRegularFile(foreign));
        assertFalse(Files.exists(surface));
        assertFalse(Files.exists(bare));
        assertFalse(Files.exists(cave));
    }

    @Test
    void linkedSidecarDoesNotAuthorizeAnUploadCursor() throws Exception {
        Path world = Files.createDirectory(folder.resolve("world"));
        Path layer = Files.createDirectory(world.resolve("dim0"));
        MapRegion region = new MapRegion(0, 0);
        region.setPixel(0, 0, 0xFFAABBCC);
        MapRegion.write(MapRegion.getFile(layer.toFile(), 0, 0), region.snapshotForSave(), new MapRegion.IoTrace());
        Path times = layer.resolve("r.0.0.time");
        Files.createSymbolicLink(times, Files.move(times, folder.resolve("other.time")));
        new TeamMapClient.Backfill(world.toFile(), "test", Collections.emptyList(), true, 456).run();
        assertFalse(Files.exists(world.resolve("team-test.v3.dat")));
    }

    @Test
    void outOfRangeDimensionDoesNotStopTheRestOfTheUpload() throws Exception {
        Files.createDirectory(folder.resolve("dim9999999999999999999"));
        Files.createDirectory(folder.resolve("dim0"));
        new TeamMapClient.Backfill(folder.toFile(), "test", Collections.emptyList(), true, 456).run();
        assertTrue(Files.isRegularFile(folder.resolve("team-test.v3.dat")));
    }

    @Test
    void backfillDoesNotDiscoverLinkedWorldData() throws Exception {
        Path world = Files.createDirectory(folder.resolve("world"));
        Files.createSymbolicLink(world.resolve("dim0"), Files.createDirectory(folder.resolve("other")));
        new TeamMapClient.Backfill(world.toFile(), "test", Collections.emptyList(), true, 456).run();
        assertFalse(Files.exists(world.resolve("team-test.v3.dat")));
    }

    @Test
    void accountLinkCannotDeleteOrBackfillAnotherPlayersMap() throws Exception {
        Path other = Files.createDirectory(folder.resolve("player-2"));
        Path region = image(other.resolve("dim0"));
        Path account = Files.createSymbolicLink(folder.resolve("player-1"), other);
        manager(account).deleteFlatRegion(0, -1, 2);
        assertTrue(Files.isRegularFile(region));
        Files.delete(region);
        new TeamMapClient.Backfill(account.toFile(), "test", Collections.emptyList(), true, 456).run();
        assertFalse(Files.exists(other.resolve("team-test.v3.dat")));
        assertFalse(MapFolders.ensureSeed(account.toFile(), "73"));
        assertFalse(Files.exists(other.resolve("world.txt")));
    }

    @Test
    void autosaveDoesNotCrossAnIntermediateLink() throws Exception {
        Path external = Files.createDirectory(folder.resolve("external"));
        Path dimension = Files.createDirectory(folder.resolve("dim0"));
        Path layer = Files.createSymbolicLink(dimension.resolve("caves"), external)
            .resolve("0");
        MapDimension map = new MapDimension(0, layer.toFile(), null);
        org.junit.jupiter.api.Assertions.assertNull(map.getRegion(0, 0, true));
        MapRegion region = new MapRegion(0, 0);
        region.setPixel(0, 0, 0xff123456);
        org.junit.jupiter.api.Assertions.assertThrows(
            java.io.IOException.class,
            () -> MapRegion
                .write(MapRegion.getFile(layer.toFile(), 0, 0), region.snapshotForSave(), new MapRegion.IoTrace()));
        assertFalse(Files.exists(external.resolve("0/r.0.0.png")));
    }
}
