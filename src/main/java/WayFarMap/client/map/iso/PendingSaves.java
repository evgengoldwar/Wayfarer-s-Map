package WayFarMap.client.map.iso;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import WayFarMap.WayFarMap;

/** The render thread can leave a slow saver running, but must wait before reusing its folder. */
final class PendingSaves {

    private final Map<File, ExecutorService> saving = new HashMap<>();

    void finish(File directory, ExecutorService saver) {
        saver.shutdown();
        try {
            if (saver.awaitTermination(30, TimeUnit.SECONDS)) {
                return;
            }
            WayFarMap.LOG.warn("Still saving the 3D map in {}", directory);
        } catch (InterruptedException e) {
            WayFarMap.LOG.warn("Interrupted waiting for the 3D map in " + directory, e);
            Thread.currentThread()
                .interrupt();
        }
        saving.put(directory.getAbsoluteFile(), saver);
    }

    void await(File directory) {
        saving.values()
            .removeIf(ExecutorService::isTerminated);
        if (directory != null) {
            ExecutorService old = saving.remove(directory.getAbsoluteFile());
            if (old != null) {
                awaitTermination(old);
            }
        }
    }

    /** A writer still changing the store must finish before the final save; a saver before the next open. */
    static void awaitTermination(ExecutorService executor) {
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try {
                if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                    WayFarMap.LOG.warn("Still waiting for the 3D map to finish saving");
                }
            } catch (InterruptedException e) {
                WayFarMap.LOG.warn("Interrupted while waiting for the 3D map to finish saving", e);
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread()
                .interrupt();
        }
    }
}
