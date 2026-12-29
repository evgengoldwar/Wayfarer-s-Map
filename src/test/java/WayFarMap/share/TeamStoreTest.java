package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.share.TeamFiles.StoredRegion;
import WayFarMap.share.TeamMapServer.RegionKey;
import WayFarMap.share.TeamMapServer.TeamStore;

class TeamStoreTest {

    private final UUID player = UUID.randomUUID();
    private final UUID installation = UUID.randomUUID();
    private final RegionKey key = new RegionKey(0, -1, 0, 0);

    @TempDir
    File root;

    @Test
    void failedWriteAndRepeatedPacketWaitForDurableReceipt() throws IOException {
        TeamStore store = new TeamStore(root);
        File file = store.file(key);
        List<Boolean> replies = new ArrayList<>();
        List<ChunkRecord> accepted = new ArrayList<>();
        ChunkRecord chunk = new ChunkRecord();
        chunk.layer = -1;
        chunk.time = 123;
        StoredRegion region = store.put(key, chunk, player, accepted);
        store.awaitSave(Collections.singleton(region), replies::add);
        assertTrue(replies.isEmpty());

        Files.createDirectories(file.toPath());
        store.flushUploads();
        assertEquals(Collections.singletonList(false), replies);
        assertTrue(region.dirty);
        Files.delete(file.toPath());

        StoredRegion repeated = store.put(key, chunk, player, accepted);
        store.awaitSave(Collections.singleton(repeated), replies::add);
        assertEquals(1, accepted.size());
        assertEquals(1, replies.size());
        store.flushUploads();
        assertEquals(Arrays.asList(false, true), replies);
        assertEquals(123, TeamFiles.readRegion(file).chunks.get(0).record.time);
        assertFalse(region.dirty);
    }

    @Test
    void secondLoginReceivesOwnNewerChunksFromAnotherInstallation() {
        TeamStore store = new TeamStore(root);
        store.setLastSync(player, installation, 0, 100);
        ChunkRecord chunk = new ChunkRecord();
        chunk.layer = -1;
        chunk.time = 101;
        StoredRegion region = store.put(key, chunk, player, new ArrayList<>());
        long since = store.lastSync(player, installation, 0);
        assertEquals(100, since);
        assertEquals(Collections.singletonList(chunk), store.changes(key, player, installation, since));
        assertTrue(
            store.changes(key, player, null, since)
                .isEmpty());
        assertTrue(
            store.changes(key, player, installation, region.newest)
                .isEmpty());
    }

    @Test
    void zeroFilledPlayersFileIsPreservedOnceAndReplaced() throws IOException {
        File file = new File(root, "players.dat");
        byte[] zeros = new byte[4096];
        Files.write(file.toPath(), zeros);
        TeamStore store = new TeamStore(root);
        assertEquals(0, store.lastSync(player, installation, 0));
        store.setLastSync(player, installation, 0, 456);
        store.save();
        assertEquals(456, store.lastSync(player, installation, 0));
        assertTrue(file.isFile());
        File[] copies = root.listFiles((dir, name) -> name.startsWith("players.dat.bad-"));
        assertEquals(1, copies.length);
        assertArrayEquals(zeros, Files.readAllBytes(copies[0].toPath()));
    }

    @Test
    void unavailablePlayersFileBlocksWritesUntilItCanBeRead() throws IOException {
        File file = new File(root, "players.dat");
        Files.createDirectory(file.toPath());
        TeamStore store = new TeamStore(root);
        assertNull(store.lastSyncs());
        store.setLastSync(player, installation, 0, 456);
        store.save();
        assertTrue(file.isDirectory());
        Files.delete(file.toPath());
        store.setLastSync(player, installation, 0, 789);
        store.save();
        assertEquals(789, store.lastSync(player, installation, 0));
        assertTrue(file.isFile());
    }
}
