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
 * GregTech pollution on the maps: each chunk tinted from yellow through orange to red as it gets more polluted, as
 * squares or a smooth cloud ({@link PollutionPicture}). Only the server knows it: a server with the mod and GregTech
 * says so with an empty pollution list, and while the layer is on
 * the client asks every few seconds ({@link Config#pollutionRefresh}) for the loaded chunks around the player. What
 * was told is kept for the session, so places visited before stay on the map with the value last seen.
 */
public final class PollutionLayer {

    public static final PollutionLayer INSTANCE = new PollutionLayer();

    /** Chunks around the player asked about; the server tells only those it has loaded. */
    private static final int ASK_RADIUS = 32;
    /** Below this a chunk is drawn clear: a few machines' worth. */
    private static final int MIN_SHOWN = PollutionPicture.MIN;

    private final Queue<Object> inbox = new ConcurrentLinkedQueue<>();
    /** The server answers about pollution (it said so). */
    private boolean serverAnswers;
    private boolean inWorld;
    private long lastAsk;
    /** Per dimension, per chunk ({@link #key}): {pollution, when told (seconds of the clock)}. */
    private final Map<Integer, Map<Long, int[]>> chunks = new HashMap<>();
    /** Counts the changes of {@link #chunks}: the smooth look is made again when it moves. */
    private int version;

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
                version++;
                inbox.clear();
            }
            return;
        }
        inWorld = true;
        Object message;
        while ((message = inbox.poll()) != null) {
            if (message instanceof ShareNetwork.MachineList) {
                serverAnswers = true;
                readLimits();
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
        version++;
        for (int i = 0; i < data.values.length; i++) {
            long key = key(data.chunkX + data.dx[i], data.chunkZ + data.dz[i]);
            if (data.values[i] < MIN_SHOWN) {
                dimension.remove(key);
            } else {
                dimension.put(key, new int[] { data.values[i], now });
            }
        }
    }

    private static boolean limitsRead;

    /**
     * GregTech's limits of smog, poison, dying plants and sour rain from its config ({@code PollutionConfig}, or the
     * proxy's fields in older versions), once; the defaults stay if they can't be read. In single player they are the
     * server's own; on a server they are this client's copy of the config, usually the pack's same values.
     */
    private static void readLimits() {
        if (limitsRead) {
            return;
        }
        limitsRead = true;
        int[] limits = readInts(
            "gregtech.common.pollution.PollutionConfig",
            null,
            "pollutionSmogLimit",
            "pollutionPoisonLimit",
            "pollutionVegetationLimit",
            "pollutionSourRainLimit");
        if (limits == null) {
            limits = readInts(
                "gregtech.GTMod",
                "proxy",
                "mPollutionSmogLimit",
                "mPollutionPoisonLimit",
                "mPollutionVegetationLimit",
                "mPollutionSourRainLimit");
        }
        if (limits != null) {
            PollutionPicture.setLimits(limits[0], limits[1], limits[2], limits[3]);
        }
    }

    /** Static int fields of the class, or of the object in its static field {@code holder}; null if any is missing. */
    private static int[] readInts(String className, String holder, String... fields) {
        try {
            Class<?> type = Class.forName(className);
            Object owner = null;
            if (holder != null) {
                owner = type.getField(holder)
                    .get(null);
                type = owner.getClass();
            }
            int[] values = new int[fields.length];
            for (int i = 0; i < fields.length; i++) {
                values[i] = type.getField(fields[i])
                    .getInt(owner);
            }
            return values;
        } catch (Throwable t) {
            return null;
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
        int cx0 = (int) Math.floor(left / 16), cz0 = (int) Math.floor(top / 16);
        int cx1 = (int) Math.floor((left + width / scale) / 16), cz1 = (int) Math.floor((top + height / scale) / 16);
        if (Config.pollutionStyle == Config.POLLUTION_SMOOTH
            && drawSmooth(dimension, shown, cx0, cz0, cx1, cz1, left, top, scale, x, y, width, height)) {
            return;
        }
        double cell = 16 * scale;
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
            int argb = PollutionPicture.chunkArgb(entry.getValue()[0]);
            double sx = x + (chunkX * 16 - left) * scale, sy = y + (chunkZ * 16 - top) * scale;
            rect(tessellator, sx, sy, cell, argb & 0xFFFFFF, argb >>> 24, x, y, width, height);
        }
        tessellator.draw();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    /** Most chunks a side of the cloud: farther out the squares are drawn instead. */
    private static final int MAX_SMOOTH_SIDE = 160;
    private static int smoothTexture = -1;
    private static IntBuffer smoothBuffer;
    /** What the cloud's texture holds: dimension, data version, and its chunks {minX, minZ, maxX, maxZ}. */
    private static int smoothDimension = Integer.MIN_VALUE, smoothVersion = -1;
    private static int[] smoothBox;

    /**
     * The cloud ({@link PollutionPicture#smooth}): the polluted chunks near the view, with a margin to fade out into,
     * in a texture of a few texels a chunk stretched over the map. Made again only when new values came or the view
     * left the chunks it holds. Returns false if the area is too big for it.
     */
    private static boolean drawSmooth(int dimension, Map<Long, int[]> shown, int cx0, int cz0, int cx1, int cz1,
        double left, double top, double scale, int x, int y, int width, int height) {
        int pad = PollutionPicture.PAD;
        int[] box = smoothBox;
        boolean fresh = box != null && smoothDimension == dimension
            && smoothVersion == INSTANCE.version
            && box[0] <= cx0 - pad
            && box[1] <= cz0 - pad
            && box[2] >= cx1 + pad
            && box[3] >= cz1 + pad;
        if (!fresh) {
            // The chunks in view and a little around, so a pan doesn't make it again at once.
            int margin = Math.max(8, (cx1 - cx0) / 2);
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (long key : shown.keySet()) {
                int chunkX = (int) (key >> 32), chunkZ = (int) key;
                if (chunkX >= cx0 - margin && chunkX <= cx1 + margin
                    && chunkZ >= cz0 - margin
                    && chunkZ <= cz1 + margin) {
                    minX = Math.min(minX, chunkX);
                    minZ = Math.min(minZ, chunkZ);
                    maxX = Math.max(maxX, chunkX);
                    maxZ = Math.max(maxZ, chunkZ);
                }
            }
            if (minX > maxX) {
                return true;
            }
            box = new int[] { minX - pad, minZ - pad, maxX + pad, maxZ + pad };
            int w = box[2] - box[0] + 1, h = box[3] - box[1] + 1;
            if (w > MAX_SMOOTH_SIDE || h > MAX_SMOOTH_SIDE) {
                return false;
            }
            int[] pollution = new int[w * h];
            for (int z = 0; z < h; z++) {
                for (int cx = 0; cx < w; cx++) {
                    int[] chunk = shown.get(key(box[0] + cx, box[1] + z));
                    pollution[z * w + cx] = chunk == null ? 0 : chunk[0];
                }
            }
            int[] texels = PollutionPicture.smooth(pollution, w, h);
            upload(texels, w * PollutionPicture.FACTOR, h * PollutionPicture.FACTOR);
            smoothBox = box;
            smoothDimension = dimension;
            smoothVersion = INSTANCE.version;
        }
        // The texture spans its chunks' blocks.
        double bx0 = box[0] * 16.0, bz0 = box[1] * 16.0, bx1 = (box[2] + 1) * 16.0, bz1 = (box[3] + 1) * 16.0;
        double ox0 = x + (bx0 - left) * scale, oy0 = y + (bz0 - top) * scale;
        double ox1 = x + (bx1 - left) * scale, oy1 = y + (bz1 - top) * scale;
        // Cut to the map rectangle, the texture coordinates alike.
        double sx0 = Math.max(ox0, x), sy0 = Math.max(oy0, y);
        double sx1 = Math.min(ox1, x + width), sy1 = Math.min(oy1, y + height);
        if (sx1 <= sx0 || sy1 <= sy0) {
            return true;
        }
        double u0 = (sx0 - ox0) / (ox1 - ox0), u1 = (sx1 - ox0) / (ox1 - ox0);
        double v0 = (sy0 - oy0) / (oy1 - oy0), v1 = (sy1 - oy0) / (oy1 - oy0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, smoothTexture);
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

    /** Puts the cloud's texels into its texture, made the first time. */
    private static void upload(int[] texels, int w, int h) {
        if (smoothBuffer == null || smoothBuffer.capacity() < texels.length) {
            smoothBuffer = BufferUtils.createIntBuffer(texels.length);
        }
        smoothBuffer.clear();
        smoothBuffer.put(texels);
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
        // What it does there, as GregTech does it at that amount.
        int step = PollutionPicture.step(chunk[0]);
        String[] colors = { "§7", "§e", "§6", "§c", "§4", "§5" };
        lines.add(colors[step] + Lang.format("wayfarmap.pollution.step" + step));
        if (step < PollutionPicture.SOUR_RAIN) {
            String next = NumberFormat.getIntegerInstance(Locale.getDefault())
                .format(PollutionPicture.limit(step + 1));
            lines.add("§8" + Lang.format("wayfarmap.pollution.next", next));
        }
        if (step >= PollutionPicture.SMOG) {
            lines.add("§8" + Lang.format("wayfarmap.pollution.hazmat"));
        }
        long age = System.currentTimeMillis() / 1000 - chunk[1];
        if (age >= 60) {
            lines.add("§8" + Lang.format("wayfarmap.pollution.age", age / 60));
        }
        return lines;
    }
}
