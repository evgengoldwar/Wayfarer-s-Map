package WayFarMap.client;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.io.IOException;
import java.nio.IntBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import WayFarMap.io.SafeFile;

/**
 * Screenshots of the test: the pixels read on the client thread at once, the picture made and written to its file
 * on threads of its own, so a shot holds the game up for the read alone. {@link #flush()} waits for the files.
 */
final class ShotSaver {

    private ShotSaver() {}

    private static IntBuffer buffer;
    private static ExecutorService pool;
    private static final AtomicReference<Throwable> FAILURE = new AtomicReference<>();

    /** Takes what the framebuffer holds now and writes it to {@code dir/screenshots/name} later. */
    static void save(File dir, String name, int width, int height, Framebuffer fb) {
        boolean fbo = OpenGlHelper.isFramebufferEnabled();
        int tw = fbo ? fb.framebufferTextureWidth : width, th = fbo ? fb.framebufferTextureHeight : height;
        int w = fbo ? fb.framebufferWidth : width, h = fbo ? fb.framebufferHeight : height;
        int n = tw * th;
        if (buffer == null || buffer.capacity() < n) {
            buffer = BufferUtils.createIntBuffer(n);
        }
        int texture = fbo ? GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D) : 0;
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        try {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, 0);
            buffer.clear();
            if (fbo) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, fb.framebufferTexture);
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
            } else {
                GL11.glReadPixels(0, 0, tw, th, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
            }
        } finally {
            if (fbo) GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glPopClientAttrib();
        }
        int[] px = new int[n];
        buffer.get(px);
        File folder = new File(dir, "screenshots");
        folder.mkdirs();
        File to = new File(folder, name);
        submit(() -> write(px, tw, w, h, to));
    }

    /** GL rows go bottom up: the picture is the top {@code h} rows of the texture, turned over. */
    static void write(int[] px, int tw, int w, int h, File to) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] out = ((DataBufferInt) img.getRaster()
            .getDataBuffer()).getData();
        for (int y = 0; y < h; y++) {
            System.arraycopy(px, (h - 1 - y) * tw, out, y * w, w);
        }
        SafeFile.replace(
            to,
            outStream -> {
                if (!ImageIO.write(img, "png", outStream)) throw new IOException("No PNG writer for " + to);
            });
    }

    interface Work {

        void run() throws IOException;
    }

    static synchronized void submit(Work work) {
        ExecutorService executor = pool();
        if (executor.isShutdown()) throw new IllegalStateException("Still draining the previous run's screenshots");
        executor.execute(() -> {
            try {
                work.run();
            } catch (Throwable t) {
                FAILURE.compareAndSet(null, t);
                t.printStackTrace();
            }
        });
    }

    private static synchronized ExecutorService pool() {
        if (pool == null) {
            int threads = Math.max(
                1,
                Math.min(
                    4,
                    Runtime.getRuntime()
                        .availableProcessors() / 2));
            // Bound queued full-resolution arrays. A slow disk puts backpressure on this development run.
            pool = new ThreadPoolExecutor(
                threads,
                threads,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(threads),
                r -> {
                    Thread t = new Thread(r, "wayfarmap-shots");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
        }
        return pool;
    }

    /** Waits for every shot taken so far to be in its file. */
    static void flush() throws IOException {
        flush(5, TimeUnit.MINUTES);
    }

    static synchronized void flush(long timeout, TimeUnit unit) throws IOException {
        if (pool == null) return;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(timeout, unit)) throw new IOException("Timed out saving screenshots");
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
            throw new IOException("Interrupted saving screenshots", e);
        }
        pool = null;
        buffer = null;
        Throwable failure = FAILURE.getAndSet(null);
        if (failure != null) throw new IOException("Could not save all screenshots", failure);
    }
}
