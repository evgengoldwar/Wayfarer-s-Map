package WayFarMap.client;

import java.io.File;
import java.io.IOException;

import net.minecraft.client.Minecraft;

import WayFarMap.WayFarMap;
import WayFarMap.io.JsonFile;
import WayFarMap.io.SafeFile;

/** Reports damaged player files on the client thread. Retries transient read failures at most once in five seconds. */
public final class ClientJson {

    private final JsonFile store;
    private long retryAt;

    public ClientJson(File file) {
        store = new JsonFile(file);
    }

    public boolean targets(File file) {
        return store.file.equals(file);
    }

    public boolean writable() {
        return store.writable();
    }

    public boolean shouldRead() {
        return !writable() && System.currentTimeMillis() >= retryAt;
    }

    public <T> T load(Class<T> type) {
        SafeFile.Result<T> result = store.load(type);
        if (result.state == SafeFile.State.UNAVAILABLE) {
            WayFarMap.LOG.warn("Could not read " + store.file, result.error);
            retryAt = System.currentTimeMillis() + 5000;
        } else if (result.state == SafeFile.State.DAMAGED) {
            WayFarMap.LOG.warn("Preserved damaged " + store.file, result.error);
            Minecraft mc = Minecraft.getMinecraft();
            mc.ingameGUI.getChatGUI()
                .printChatMessage(Lang.chat("wayfarmap.save.damaged", store.file.getName()));
        }
        return result.value;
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
