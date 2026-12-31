package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldProviderSurface;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import WayFarMap.Config;
import WayFarMap.client.waypoint.WaypointManager;

class ManagedFilesTest {

    @TempDir
    Path folder;

    @Test
    void worldNamedWayfarmapDoesNotHideLinkedParent() throws Exception {
        Path root = Files.createDirectories(folder.resolve("game/wayfarmap"));
        Path other = Files.createDirectories(folder.resolve("other/wayfarmap/player-2/dim0"));
        Path image = Files.write(other.resolve("r.0.0.png"), new byte[] { 1, 2 });
        Files.createSymbolicLink(root.resolve("singleplayer"), folder.resolve("other"));
        MapCleaner.delete2d(
            root.resolve("singleplayer/wayfarmap/player-2/dim0")
                .toFile());
        assertTrue(Files.isRegularFile(image));
    }

    @Test
    void launcherMayUseALinkAboveTheManagedFolder() throws Exception {
        Path game = Files.createDirectory(folder.resolve("game"));
        Path launcher = Files.createSymbolicLink(folder.resolve("launcher"), game);
        Path dim = Files.createDirectories(launcher.resolve("wayfarmap/singleplayer/world/player-1/dim0"));
        Path image = Files.write(dim.resolve("r.0.0.png"), new byte[] { 1, 2 });
        assertEquals(2, MapCleaner.delete2d(dim.toFile()));
        assertFalse(Files.exists(image));
    }

    @Test
    void dimensionInfoDoesNotOverwriteLinkedFile() throws Exception {
        Path dim = Files.createDirectories(folder.resolve("wayfarmap/singleplayer/world/player-1/dim0"));
        Path keep = Files.write(folder.resolve("external"), new byte[] { 7 });
        Files.createSymbolicLink(dim.resolve("dimension.txt"), keep);
        Method method = MapManager.class.getDeclaredMethod("writeInfo", File.class, WorldProvider.class);
        method.setAccessible(true);
        method.invoke(null, dim.toFile(), new WorldProviderSurface());
        assertArrayEquals(new byte[] { 7 }, Files.readAllBytes(keep));
    }

    @Test
    @ResourceLock("waypoints")
    void importingWaypointsDoesNotOverwriteLinkedNotice() throws Exception {
        Path source = Files.createDirectories(folder.resolve("source/waypoints"));
        Files.write(source.resolve("home.json"), "{name:'Base',x:10,y:15,z:12}".getBytes(StandardCharsets.UTF_8));
        Path world = Files.createDirectory(folder.resolve("world"));
        Path keep = Files.write(folder.resolve("external"), new byte[] { 7 });
        Files.createSymbolicLink(world.resolve("journeymap-import-notice"), keep);
        WaypointManager manager = WaypointManager.INSTANCE;
        manager.load(world.toFile());
        try {
            JourneyMapImport.importFrom(
                source.getParent()
                    .toFile(),
                world.toFile());
            assertEquals(
                1,
                manager.getWaypoints()
                    .size());
            assertArrayEquals(new byte[] { 7 }, Files.readAllBytes(keep));
        } finally {
            manager.unload();
        }
    }

    @Test
    void logRotationHonoursTheDirectoryAndExactFilePattern() throws Exception {
        Path root = Files.createDirectory(folder.resolve("wayfarmap"));
        Path other = Files.createDirectory(folder.resolve("other"));
        Path logs = Files.createSymbolicLink(root.resolve("logs"), other);
        for (int i = 0; i < 9; i++) Files.createFile(other.resolve("2d-2000-01-02_03-04-0" + i + ".log"));
        boolean old = Config.log2d;
        Config.log2d = true;
        try {
            FlatLog.open(folder.toFile(), folder.toFile(), 0);
            FlatLog.close();
            assertEquals(
                9,
                other.toFile()
                    .list().length);
            Files.delete(logs);
            Files.createDirectory(logs);
            for (int i = 0; i < 9; i++) Files.createFile(logs.resolve("2d-private-" + i + ".log"));
            for (int i = 0; i < 9; i++) Files.createFile(logs.resolve("2d-2000-01-02_03-04-0" + i + ".log"));
            FlatLog.open(folder.toFile(), folder.toFile(), 0);
            FlatLog.close();
            for (int i = 0; i < 9; i++) assertTrue(Files.isRegularFile(logs.resolve("2d-private-" + i + ".log")));
            assertEquals(
                17,
                logs.toFile()
                    .list().length);
            assertFalse(Files.isSymbolicLink(logs));
        } finally {
            FlatLog.close();
            Config.log2d = old;
        }
    }
}
