package WayFarMap.client.integration;

import java.nio.IntBuffer;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import WayFarMap.Config;
import WayFarMap.client.GlTextures;
import WayFarMap.client.Lang;
import WayFarMap.share.ShareNetwork;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * GregTech pollution on the maps: each chunk tinted from pale yellow to dark red as it gets more polluted. Only the
 * server knows it: a server with the mod and GregTech says so with an empty pollution list, and while the layer is on
 * the client asks every few seconds ({@link Config#pollutionRefresh}) for the loaded chunks around the player. What
 * was told is kept for the session, so places visited before stay on the map with the value last seen.
 */
public final class PollutionLayer {

    public static final PollutionLayer INSTANCE = new PollutionLayer();

    /** Chunks around the player asked about; the server tells only those it has loaded. */
    private static final int ASK_RADIUS = 32;
    /** Below this a chunk is drawn clear: a few machines' worth. */
    private static final int MIN_SHOWN = 1_000;
    /** Points of the color scale: pollution, color, alpha. */
    private static final int[] LEVELS = { 1_000, 50_000, 250_000, 500_000, 1_000_000, 2_500_000 };
    private static final int[] COLORS = { 0xFFF59D, 0xFFD54F, 0xFF8F00, 0xE64A19, 0xB71C1C, 0x4A0E0E };
    private static final int[] ALPHAS = { 40, 70, 100, 125, 150, 175 };

    private final Queue<Object> inbox = new ConcurrentLinkedQueue<>();
    /** The server answers about pollution (it said so). */
    private boolean serverAnswers;
    private boolean inWorld;
    private long lastAsk;
    /** Per dimension, per chunk ({@link #key}): {pollution, when told (seconds of the clock)}. */
    private final Map<Integer, Map<Long, int[]>> chunks = new HashMap<>();

    private PollutionLayer() {}

    /** Whether the server can tell pollution (a server with the mod and GregTech pollution on). */
    public boolean isServerAnswering() {
        return serverAnswers;
    }

    /** From the network thread: the server's sign that it answers, or the pollution around the player. */
    public void receive(Object message) {
        inbox.add(message);
    }

    private static long key(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) {
            if (inWorld) {
                inWorld = false;
                serverAnswers = false;
                chunks.clear();
                inbox.clear();
            }
            return;
        }
        inWorld = true;
        Object message;
        while ((message = inbox.poll()) != null) {
            if (message instanceof ShareNetwork.MachineList) {
                serverAnswers = true;
                lastAsk = 0;
            } else if (message instanceof ShareNetwork.PollutionData) {
                apply((ShareNetwork.PollutionData) message);
            }
        }
        if (!serverAnswers || !Config.pollution(false) && !Config.pollution(true)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastAsk >= Math.max(2, Config.pollutionRefresh) * 1000L) {
            lastAsk = now;
            List<int[]> ask = Collections
                .singletonList(new int[] { mc.theWorld.provider.dimensionId, ASK_RADIUS, 0, 0 });
            ShareNetwork.sendToServer(new ShareNetwork.MachineAsk(ShareNetwork.MachineList.POLLUTION, ask));
        }
    }

    private void apply(ShareNetwork.PollutionData data) {
        Map<Long, int[]> dimension = chunks.computeIfAbsent(data.dimension, d -> new HashMap<>());
        int now = (int) (System.currentTimeMillis() / 1000);
        for (int i = 0; i < data.values.length; i++) {
            long key = key(data.chunkX + data.dx[i], data.chunkZ + data.dz[i]);
            if (data.values[i] < MIN_SHOWN) {
                dimension.remove(key);
            } else {
                dimension.put(key, new int[] { data.values[i], now });
            }
        }
    }

    // ---------------------------------------------------------------- drawing

    /** Tints the polluted chunks of the dimension in the map rectangle, as squares or as a smooth cloud. */
    public static void draw(int dimension, double centerX, double centerZ, double scale, int x, int y, int width,
        int height) {
        Map<Long, int[]> shown = INSTANCE.chunks.get(dimension);
        if (shown == null || shown.isEmpty()) {
            return;
        }
        double left = centerX - width / 2.0 / scale;
        double top = centerZ - height / 2.0 / scale;
        double cell = 16 * scale;
        int cx0 = (int) Math.floor(left / 16), cz0 = (int) Math.floor(top / 16);
        int cx1 = (int) Math.floor((left + width / scale) / 16), cz1 = (int) Math.floor((top + height / scale) / 16);
        if (Config.pollutionStyle == Config.POLLUTION_SMOOTH
            && drawSmooth(shown, cx0, cz0, cx1, cz1, left, top, scale, x, y, width, height)) {
            return;
        }
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        Tessellator tessellator = Tessellator.instance;
        tessellator.startDrawingQuads();
        for (Map.Entry<Long, int[]> entry : shown.entrySet()) {
            int chunkX = (int) (entry.getKey() >> 32), chunkZ = (int) (long) entry.getKey();
            if (chunkX < cx0 || chunkX > cx1 || chunkZ < cz0 || chunkZ > cz1) {
                continue;
            }
            int level = level(entry.getValue()[0]);
            double sx = x + (chunkX * 16 - left) * scale, sy = y + (chunkZ * 16 - top) * scale;
            rect(tessellator, sx, sy, cell, color(entry.getValue()[0], level), ALPHAS[level], x, y, width, height);
        }
        tessellator.draw();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    /** Most chunks a side of the cloud's texture: farther out the squares are drawn instead. */
    private static final int MAX_SMOOTH_SIDE = 256;
    private static int smoothTexture = -1;
    private static IntBuffer smoothBuffer;

    /**
     * The cloud: a texture with one texel a chunk, from one chunk before the first polluted one in view to one after
     * the last, stretched over the map with linear filtering, so each chunk's color blends into its neighbours' and
     * fades out at the edge. Chunks with no pollution are see-through in the color of the lowest step (black there
     * would darken the edge). Returns false if the area is too big for it.
     */
    private static boolean drawSmooth(Map<Long, int[]> shown, int cx0, int cz0, int cx1, int cz1, double left,
        double top, double scale, int x, int y, int width, int height) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : shown.keySet()) {
            int chunkX = (int) (key >> 32), chunkZ = (int) key;
            if (chunkX >= cx0 - 1 && chunkX <= cx1 + 1 && chunkZ >= cz0 - 1 && chunkZ <= cz1 + 1) {
                minX = Math.min(minX, chunkX);
                minZ = Math.min(minZ, chunkZ);
                maxX = Math.max(maxX, chunkX);
                maxZ = Math.max(maxZ, chunkZ);
            }
        }
        if (minX > maxX) {
            return true;
        }
        // A see-through chunk around, to fade out into.
        minX--;
        minZ--;
        maxX++;
        maxZ++;
        int w = maxX - minX + 1, h = maxZ - minZ + 1;
        if (w > MAX_SMOOTH_SIDE || h > MAX_SMOOTH_SIDE) {
            return false;
        }
        if (smoothBuffer == null) {
            smoothBuffer = BufferUtils.createIntBuffer(MAX_SMOOTH_SIDE * MAX_SMOOTH_SIDE);
        }
        smoothBuffer.clear();
        int clear = COLORS[0];
        for (int tz = 0; tz < h; tz++) {
            for (int tx = 0; tx < w; tx++) {
                int[] chunk = shown.get(key(minX + tx, minZ + tz));
                if (chunk == null) {
                    smoothBuffer.put(clear);
                } else {
                    int level = level(chunk[0]);
                    smoothBuffer.put(ALPHAS[level] << 24 | color(chunk[0], level));
                }
            }
        }
        smoothBuffer.flip();
        if (smoothTexture == -1) {
            smoothTexture = GlTextures.create();
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        } else {
            GlTextures.bindForUpload(smoothTexture);
        }
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glTexImage2D(
            GL11.GL_TEXTURE_2D,
            0,
            GL11.GL_RGBA,
            w,
            h,
            0,
            GL12.GL_BGRA,
            GL12.GL_UNSIGNED_INT_8_8_8_8_REV,
            smoothBuffer);
        // Texel centers on the chunks' centers: the quad spans the chunks' blocks.
        double bx0 = minX * 16, bz0 = minZ * 16, bx1 = (maxX + 1) * 16.0, bz1 = (maxZ + 1) * 16.0;
        double sx0 = x + (bx0 - left) * scale, sy0 = y + (bz0 - top) * scale;
        double sx1 = x + (bx1 - left) * scale, sy1 = y + (bz1 - top) * scale;
        // Cut to the map rectangle, with the texture coordinates cut alike.
        double u0 = 0, v0 = 0, u1 = 1, v1 = 1;
        if (sx0 < x) {
            u0 = (x - sx0) / (sx1 - sx0);
            sx0 = x;
        }
        if (sy0 < y) {
            v0 = (y - sy0) / (sy1 - sy0);
            sy0 = y;
        }
        double ox1 = x + (bx1 - left) * scale, oy1 = y + (bz1 - top) * scale;
        double ox0 = x + (bx0 - left) * scale, oy0 = y + (bz0 - top) * scale;
        if (sx1 > x + width) {
            u1 = (x + width - ox0) / (ox1 - ox0);
            sx1 = x + width;
        }
        if (sy1 > y + height) {
            v1 = (y + height - oy0) / (oy1 - oy0);
            sy1 = y + height;
        }
        if (sx1 <= sx0 || sy1 <= sy0) {
            return true;
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        Tessellator tessellator = Tessellator.instance;
        tessellator.startDrawingQuads();
        tessellator.addVertexWithUV(sx0, sy1, 0, u0, v1);
        tessellator.addVertexWithUV(sx1, sy1, 0, u1, v1);
        tessellator.addVertexWithUV(sx1, sy0, 0, u1, v0);
        tessellator.addVertexWithUV(sx0, sy0, 0, u0, v0);
        tessellator.draw();
        return true;
    }

    /** The step of the scale the pollution is at. */
    private static int level(int pollution) {
        int level = 0;
        while (level + 1 < LEVELS.length && pollution >= LEVELS[level + 1]) {
            level++;
        }
        return level;
    }

    /** The color, blended toward the next step of the scale. */
    private static int color(int pollution, int level) {
        if (level + 1 >= LEVELS.length) {
            return COLORS[level];
        }
        double t = (pollution - LEVELS[level]) / (double) (LEVELS[level + 1] - LEVELS[level]);
        t = Math.max(0, Math.min(1, t));
        int from = COLORS[level], to = COLORS[level + 1], color = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = from >> shift & 0xFF, b = to >> shift & 0xFF;
            color |= (int) Math.round(a + (b - a) * t) << shift;
        }
        return color;
    }

    private static void rect(Tessellator tessellator, double rx, double ry, double size, int rgb, int alpha, int x,
        int y, int width, int height) {
        double x0 = Math.max(rx, x), y0 = Math.max(ry, y);
        double x1 = Math.min(rx + size, x + width), y1 = Math.min(ry + size, y + height);
        if (x1 <= x0 || y1 <= y0) {
            return;
        }
        tessellator.setColorRGBA_I(rgb, alpha);
        tessellator.addVertex(x0, y1, 0);
        tessellator.addVertex(x1, y1, 0);
        tessellator.addVertex(x1, y0, 0);
        tessellator.addVertex(x0, y0, 0);
    }

    // ---------------------------------------------------------------- world map

    /** The chunk's pollution for its tooltip on the world map, or null if none is known. */
    public static List<String> tooltip(int dimension, int chunkX, int chunkZ) {
        Map<Long, int[]> shown = INSTANCE.chunks.get(dimension);
        int[] chunk = shown == null ? null : shown.get(key(chunkX, chunkZ));
        if (chunk == null) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        String value = NumberFormat.getIntegerInstance(Locale.getDefault())
            .format(chunk[0]);
        lines.add("§6" + Lang.format("wayfarmap.pollution.value", value));
        long age = System.currentTimeMillis() / 1000 - chunk[1];
        if (age >= 60) {
            lines.add("§8" + Lang.format("wayfarmap.pollution.age", age / 60));
        }
        return lines;
    }
}
