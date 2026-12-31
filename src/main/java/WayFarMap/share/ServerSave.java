package WayFarMap.share;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import WayFarMap.WayFarMap;

/** One running write and at most one newer, complete snapshot per file. The server owns the mutable source. */
final class ServerSave {

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "WayFarMap server snapshots");
        thread.setDaemon(true);
        return thread;
    });

    private Runnable pending;
    private Future<?> writing;

    synchronized void submit(Runnable snapshot) {
        pending = snapshot;
        if (writing == null) writing = WRITER.submit(this::write);
    }

    private void write() {
        while (true) {
            Runnable snapshot;
            synchronized (this) {
                snapshot = pending;
                if (snapshot == null) {
                    writing = null;
                    return;
                }
                pending = null;
            }
            try {
                snapshot.run();
            } catch (RuntimeException e) {
                WayFarMap.LOG.warn("Server snapshot failed", e);
            }
        }
    }

    /** Only at shutdown or a world handover. Never wait for disk on a tick. */
    void await() {
        Future<?> last;
        synchronized (this) {
            last = writing;
        }
        if (last != null) await(last);
    }

    /** Keep the shutdown barrier even if the server thread has already been interrupted. */
    static void await(Future<?> last) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    last.get();
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    WayFarMap.LOG.warn("Failed to finish server save", e);
                    return;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread()
                .interrupt();
        }
    }
}
