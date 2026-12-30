package WayFarMap.client;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import net.minecraft.client.Minecraft;

import WayFarMap.WayFarMap;
import WayFarMap.io.JsonFile;
import WayFarMap.io.SafeFile;

/** Reports damaged player files on the client thread. Retries transient read failures at most once in five seconds. */
public final class ClientJson {

    /** A quick reconnect must not read the previous session's file while its last snapshots are queued. */
    private static final ConcurrentHashMap<Path, Integer> WRITING = new ConcurrentHashMap<>();

    private final JsonFile store;
    private final Path path;
    private long retryAt;
    private volatile boolean writeFailed;

    public ClientJson(File file) {
        store = new JsonFile(file);
        path = file.toPath()
            .toAbsolutePath()
            .normalize();
    }

    public boolean targets(File file) {
        return store.file.equals(file);
    }

    public boolean writable() {
        return store.writable();
    }

    public boolean awaitingWrite() {
        return !writable() && WRITING.containsKey(path);
    }

    public boolean shouldRead() {
        return !writable() && System.currentTimeMillis() >= retryAt && !awaitingWrite();
    }

    public <T> T load(Class<T> type) {
        SafeFile.Result<T> result = store.load(type);
        if (result.state == SafeFile.State.UNAVAILABLE) {
            WayFarMap.LOG.warn("Could not read " + store.file, result.error);
            retryAt = System.currentTimeMillis() + 5000;
        } else if (result.state == SafeFile.State.DAMAGED) {
            WayFarMap.LOG.warn("Preserved damaged " + store.file, result.error);
            String message = result.value == null ? "wayfarmap.save.damaged" : "wayfarmap.save.restored";
            Minecraft mc = Minecraft.getMinecraft();
            mc.ingameGUI.getChatGUI()
                .printChatMessage(Lang.chat(message, store.file.getName()));
        }
        return result.value;
    }

    /** The next layer tick schedules another snapshot after the normal save delay. */
    public boolean writeFailed() {
        return writeFailed;
    }

    /** Only the completed JSON snapshot crosses to the layer's writer. An old world cannot dirty a new one. */
    public void saveAsync(Executor writer, String content) {
        if (!writable()) return;
        writeFailed = false;
        WRITING.merge(path, 1, Integer::sum);
        try {
            writer.execute(() -> {
                try {
                    SafeFile.replace(store.file, out -> out.write(content.getBytes(StandardCharsets.UTF_8)));
                    writeFailed = false;
                } catch (IOException | RuntimeException e) {
                    writeFailed = true;
                    WayFarMap.LOG.warn("Could not save " + store.file, e);
                } finally {
                    writeFinished();
                }
            });
        } catch (RuntimeException rejected) {
            writeFinished();
            writeFailed = true;
            WayFarMap.LOG.warn("Could not queue save of " + store.file, rejected);
        }
    }

    private void writeFinished() {
        WRITING.computeIfPresent(path, (key, count) -> count == 1 ? null : count - 1);
    }

    public boolean saveWithBackup(Object value) {
        if (!writable()) {
            return false;
        }
        try {
            store.saveWithBackup(value);
            return true;
        } catch (IOException | RuntimeException e) {
            WayFarMap.LOG.warn("Could not save " + store.file, e);
            return false;
        }
    }
}
