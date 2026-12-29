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
}
