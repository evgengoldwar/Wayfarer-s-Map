package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.share.ShareNetwork;

class BackfillTest {

    @TempDir
    File world;

    @Test
    void failedSaveLeavesCursorUntouched() throws IOException {
        Files.createDirectory(new File(world, "dim0").toPath());
        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IOException("save failed"));
        new TeamMapClient.Backfill(world, "test", Collections.singletonList(failed), true, 123).run();
        assertFalse(new File(world, "team-test.v3.dat").exists());
    }

    @Test
    void damagedRegionDoesNotRepeatLayerButTemporaryErrorsDo() throws IOException {
        File dimension = new File(world, "dim0");
        File region = new File(dimension, "r.0.0.png");
        Files.createDirectories(region.toPath());
        File cursor = new File(world, "team-test.v3.dat");
        new TeamMapClient.Backfill(world, "test", Collections.emptyList(), true, 123).run();
        assertFalse(cursor.exists());

        Files.delete(region.toPath());
        Files.write(region.toPath(), new byte[32]);
        new TeamMapClient.Backfill(world, "test", Collections.emptyList(), true, 456).run();
        Properties progress = new Properties();
        try (InputStream input = Files.newInputStream(cursor.toPath())) {
            progress.load(input);
        }
        assertEquals("456", progress.getProperty("dim0.surface"));
    }

    @Test
    @Timeout(10)
    void damagedBiomeStillSendsTerrainAndWaitsForItsReceipt() throws Exception {
        File dimension = new File(world, "dim0");
        writeChunk(dimension);
        File biomes = new File(dimension, "biomes");
        Files.createDirectories(biomes.toPath());
        Files.write(
            MapRegion.getFile(biomes, 0, 0)
                .toPath(),
            new byte[32]);

        TeamMapClient.Backfill upload = new TeamMapClient.Backfill(world, "test", Collections.emptyList(), true, 456);
        FutureTask<Void> task = new FutureTask<>(upload, null);
        Thread worker = new Thread(task);
        worker.start();
        try {
            ShareNetwork.Chunks packet = nextPacket(upload, task, 1000);
            assertEquals(0xFF123456, packet.records.get(0).colors[6 * 16 + 4]);
            assertNull(packet.records.get(0).biomes);
            File cursor = new File(world, "team-test.v3.dat");
            assertFalse(cursor.exists());
            upload.confirm(packet.receipt);
            task.get();
            assertTrue(cursor.isFile());
        } finally {
            task.cancel(true);
            worker.join();
        }
    }

    @Test
    @Timeout(10)
    void unansweredLayerIsLeftForLaterAndNextLayerCanComplete() throws Exception {
        File dimension = new File(world, "dim0");
        writeChunk(dimension);
        writeChunk(new File(dimension, "caves/3"));
        TeamMapClient.Backfill upload = new TeamMapClient.Backfill(world, "test", Collections.emptyList(), true, 456);
        FutureTask<Void> task = new FutureTask<>(upload, null);
        Thread worker = new Thread(task);
        worker.start();
        try {
            ShareNetwork.Chunks surface = nextPacket(upload, task, 0);
            assertEquals(-1, surface.records.get(0).layer);
            assertEquals(surface.receipt, nextPacket(upload, task, UploadWindow.RETRY_MS).receipt);
            ShareNetwork.Chunks cave = nextPacket(upload, task, 2 * UploadWindow.RETRY_MS);
            assertEquals(3, cave.records.get(0).layer);
            upload.confirm(cave.receipt);
            task.get();
            Properties progress = new Properties();
            try (InputStream input = Files.newInputStream(new File(world, "team-test.v3.dat").toPath())) {
                progress.load(input);
            }
            assertNull(progress.getProperty("dim0.surface"));
            assertEquals("456", progress.getProperty("dim0.cave3"));
        } finally {
            task.cancel(true);
            worker.join();
        }
    }

    private static void writeChunk(File directory) throws IOException {
        MapRegion region = new MapRegion(0, 0);
        region.setPixel(4, 6, 0xFF123456);
        region.setChunkTime(0, 0, 123);
        MapRegion.write(MapRegion.getFile(directory, 0, 0), region.snapshotForSave(), new MapRegion.IoTrace());
    }

    private static ShareNetwork.Chunks nextPacket(TeamMapClient.Backfill upload, FutureTask<Void> task, long now)
        throws InterruptedException {
        List<ShareNetwork.Chunks> sent = new ArrayList<>();
        while (sent.isEmpty() && !task.isDone()) {
            upload.sendSome(8, now, sent::add);
            Thread.sleep(5);
        }
        assertEquals(1, sent.size());
        return sent.get(0);
    }
}
