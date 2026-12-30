package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientJsonTest {

    @TempDir
    Path folder;

    @Test
    void layerQueuesNoSnapshotWhenUnreadableAndRetriesFailedWrites() throws IOException {
        Path path = Files.createDirectory(folder.resolve("chargers.json"));
        ClientJson store = new ClientJson(path.toFile());
        Queue<Runnable> writes = new ArrayDeque<>();
        store.load(Object.class);
        store.saveAsync(writes::add, "{}");
        assertTrue(writes.isEmpty());
        assertTrue(Files.isDirectory(path));

        Files.delete(path);
        String snapshot = "{\"chargers\":[{\"dimension\":-1,\"x\":7}]}";
        Files.write(path, snapshot.getBytes(StandardCharsets.UTF_8));
        store.load(Object.class);
        store.saveAsync(writes::add, "{}");
        assertEquals(snapshot, new String(Files.readAllBytes(path), StandardCharsets.UTF_8));

        Path original = Files.move(path, folder.resolve("original"));
        Files.createDirectory(path);
        writes.remove()
            .run();
        assertTrue(store.writeFailed());
        Files.delete(path);
        Files.move(original, path);
        String replacement = "{\"chargers\":[]}";
        store.saveAsync(writes::add, replacement);
        writes.remove()
            .run();
        assertFalse(store.writeFailed());
        assertEquals(replacement, new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
        assertFalse(Files.exists(folder.resolve("chargers.json.bak")));
    }

    @Test
    void returningToWorldWaitsForAllQueuedLayerWritesWithoutBlockingOtherWorlds() throws IOException {
        Path path = folder.resolve("chargers.json");
        Files.write(path, "[1]".getBytes(StandardCharsets.UTF_8));
        ClientJson oldSession = new ClientJson(path.toFile());
        assertEquals(1, oldSession.load(int[].class)[0]);
        Queue<Runnable> writes = new ArrayDeque<>();
        oldSession.saveAsync(writes::add, "[2]");
        oldSession.saveAsync(writes::add, "[3]");

        ClientJson reopened = new ClientJson(
            folder.resolve("./chargers.json")
                .toFile());
        assertTrue(
            new ClientJson(
                folder.resolve("other/chargers.json")
                    .toFile()).shouldRead());
        assertFalse(reopened.shouldRead());
        writes.remove()
            .run();
        assertFalse(reopened.shouldRead());
        writes.remove()
            .run();
        assertTrue(reopened.shouldRead());
        assertEquals(3, reopened.load(int[].class)[0]);
    }

    @Test
    void failedOrRejectedWriteReleasesTheReopenBarrier() throws IOException {
        Path path = folder.resolve("drones.json");
        ClientJson store = new ClientJson(path.toFile());
        store.load(Object.class);
        store.saveAsync(job -> { throw new RejectedExecutionException(); }, "{}");
        assertTrue(store.writeFailed());
        assertTrue(new ClientJson(path.toFile()).shouldRead());

        Files.createDirectory(path);
        store.saveAsync(Runnable::run, "{}");
        assertTrue(store.writeFailed());
        assertTrue(new ClientJson(path.toFile()).shouldRead());
    }
}
