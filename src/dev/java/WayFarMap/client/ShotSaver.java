package WayFarMap.client;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.nio.IntBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * Screenshots of the test: the pixels read on the client thread at once, the picture made and written to its file
 * on threads of its own, so a shot holds the game up for the read alone. {@link #flush()} waits for the files.
 */
final class ShotSaver {

    private ShotSaver() {}

    private static IntBuffer buffer;
    private static ExecutorService pool;

    /** Takes what the framebuffer holds now and writes it to {@code dir/screenshots/name} later. */
    static void save(File dir, String name, int width, int height, Framebuffer fb) {
        boolean fbo = OpenGlHelper.isFramebufferEnabled();
        int tw = fbo ? fb.framebufferTextureWidth : width, th = fbo ? fb.framebufferTextureHeight : height;
        int w = fbo ? fb.framebufferWidth : width, h = fbo ? fb.framebufferHeight : height;
        int n = tw * th;
        if (buffer == null || buffer.capacity() < n) {
            buffer = BufferUtils.createIntBuffer(n);
        }
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        buffer.clear();
        if (fbo) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, fb.framebufferTexture);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
        } else {
            GL11.glReadPixels(0, 0, tw, th, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
        }
        int[] px = new int[n];
        buffer.get(px);
        File folder = new File(dir, "screenshots");
        folder.mkdirs();
        File to = new File(folder, name);
        pool().execute(() -> write(px, tw, th, w, h, to));
    }

    /** GL rows go bottom up: the picture is the top {@code h} rows of the texture, turned over. */
    private static void write(int[] px, int tw, int th, int w, int h, File to) {
        try {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int[] out = ((DataBufferInt) img.getRaster()
                .getDataBuffer()).getData();
            for (int y = 0; y < h; y++) {
                System.arraycopy(px, (h - 1 - y) * tw, out, y * w, w);
            }
            ImageIO.write(img, "png", to);
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] screenshot " + to.getName() + " failed: " + t);
        }
    }

    private static synchronized ExecutorService pool() {
        if (pool == null) {
            int threads = Math.max(
                1,
                Math.min(
                    4,
                    Runtime.getRuntime()
                        .availableProcessors() / 2));
            pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "wayfarmap-shots");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
        }
        return pool;
    }

    /** Waits for every shot taken so far to be in its file. */
    static synchronized void flush() {
        if (pool == null) {
            return;
        }
        pool.shutdown();
        try {
            pool.awaitTermination(5, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread()
                .interrupt();
        }
        pool = null;
    }
}
