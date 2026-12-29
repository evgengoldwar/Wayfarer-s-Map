package WayFarMap.client.map.iso;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;

import net.minecraft.client.Minecraft;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * Pictures of the 3D map drawn by the 3D map itself ({@link FreeView}), as it shows on the screen: the export's tiles
 * ({@link IsoExport}) are asked for from its threads and drawn here on the render thread, a block of
 * {@link #BLOCK} by {@link #BLOCK} tiles at a time into a framebuffer of its own, frame after frame until everything
 * in it is built, then read back and handed out tile by tile.
 * <p>
 * While pictures are made the view works for them: not for what is around the player, and the 3D map on the screen
 * shows only what is built meanwhile, so the two don't take each other's chunks away.
 */
public final class FreeShots {

    /** Tiles per side of a block drawn at once. */
    static final int BLOCK = 4;
    /** Blocks drawn kept, for their tiles still to be asked for (tiles come along a Z curve, near each other). */
    private static final int KEPT = 12;
    /** The longest a block waits for all of it to be built (ms). */
    private static final long MAX_WAIT_MS = 60_000;
    /** Frames a block must be drawn settled before it is read (a frame's uploads show the next one). */
    private static final int SETTLED_FRAMES = 3;

    /** What is drawn: one picture's settings. */
    static final class Look {

        private static final java.util.concurrent.atomic.AtomicInteger IDS = new java.util.concurrent.atomic.AtomicInteger();
        final int id = IDS.incrementAndGet();
        final int dimension;
        final IsoProjection projection;
        final double pixelsPerBlock;
        final int tileSize;
        final boolean night;

        Look(int dimension, IsoProjection projection, double pixelsPerBlock, int tileSize, boolean night) {
            this.dimension = dimension;
            this.projection = projection;
            this.pixelsPerBlock = pixelsPerBlock;
            this.tileSize = tileSize;
            this.night = night;
        }
    }

    private static final class Block {

        final Look look;
        final int bu, bv;
        /** Per tile (row by row): its pixels, null if empty; set once drawn. */
        int[][] tiles;
        String failed;
        long started;
        int settledFrames, frames;

        Block(Look look, int bu, int bv) {
            this.look = look;
            this.bu = bu;
            this.bv = bv;
        }
    }

    private static final FreeShots INSTANCE = new FreeShots();
    private static boolean registered;

    private final Object lock = new Object();
    /** Blocks by look and place, the least recently asked for dropped past {@link #KEPT}. */
    private final LinkedHashMap<String, Block> blocks = new LinkedHashMap<>(32, 0.75f, true);
    private final ArrayDeque<Block> queue = new ArrayDeque<>();
    /** Threads waiting for a tile: while any, the view works for pictures. */
    private int waiting;
    private Block current;
    private OwnFramebuffer framebuffer;
    private ByteBuffer read;

    private FreeShots() {}

    /** Listens for the frames (once, client side). */
    public static synchronized void register() {
        if (!registered) {
            registered = true;
            FMLCommonHandler.instance()
                .bus()
                .register(INSTANCE);
        }
    }

    /** Whether pictures are being made: the view works for them. Any thread. */
    static boolean busy() {
        synchronized (INSTANCE.lock) {
            return INSTANCE.waiting > 0 || INSTANCE.current != null || !INSTANCE.queue.isEmpty();
        }
    }

    /** A screen in a different dimension must not tear down the export's builders. */
    static boolean drawingOtherDimension(int dimension) {
        synchronized (INSTANCE.lock) {
            Block block = INSTANCE.current != null ? INSTANCE.current : INSTANCE.queue.peek();
            return block != null && block.look.dimension != dimension;
        }
    }

    /**
     * A tile of the picture (ARGB, row by row), null if it shows nothing. Called from the export's threads; waits
     * until it is drawn.
     *
     * @throws IOException if it couldn't be drawn, or the wait was interrupted (cancelled)
     */
    static int[] tile(Look look, int tu, int tv) throws IOException {
        return INSTANCE.get(look, tu, tv);
    }

    private int[] get(Look look, int tu, int tv) throws IOException {
        int bu = Math.floorDiv(tu, BLOCK), bv = Math.floorDiv(tv, BLOCK);
        String key = look.id + ":" + bu + ":" + bv;
        synchronized (lock) {
            Block block = blocks.get(key);
            if (block == null) {
                block = new Block(look, bu, bv);
                blocks.put(key, block);
                queue.add(block);
                trim();
            }
            waiting++;
            try {
                // Blocks not drawn yet are never dropped (trim), so it is drawn in time.
                while (block.tiles == null && block.failed == null) {
                    lock.wait(1000);
                }
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                throw new IOException("cancelled");
            } finally {
                waiting--;
            }
            if (block.failed != null) {
                throw new IOException(block.failed);
            }
            int i = Math.floorMod(tv, BLOCK) * BLOCK + Math.floorMod(tu, BLOCK);
            return block.tiles[i];
        }
    }

    /** Drops the least recently asked for blocks past the limit, never one drawn now or not drawn yet. */
    private void trim() {
        Iterator<Block> it = blocks.values()
            .iterator();
        while (blocks.size() > KEPT && it.hasNext()) {
            Block b = it.next();
            if (b.tiles != null || b.failed != null) {
                it.remove();
            }
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Block block;
        synchronized (lock) {
            if (current == null) {
                current = queue.poll();
            }
            block = current;
        }
        if (block == null) {
            synchronized (lock) {
                if (waiting != 0 || current != null || !queue.isEmpty()) {
                    return;
                }
                blocks.clear();
            }
            if (framebuffer != null) {
                framebuffer.release();
                framebuffer = null;
                read = null;
            }
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) {
            finish(block, null, "left the world");
            return;
        }
        try {
            step(block);
        } catch (Throwable t) {
            WayFarMap.LOG.warn("3D map pictures: drawing failed", t);
            finish(block, null, String.valueOf(t));
        }
    }

    /** Draws the block once more; reads it only once everything in it is built. */
    private void step(Block block) {
        Look look = block.look;
        int side = look.tileSize * BLOCK;
        if (framebuffer == null || framebuffer.width != side) {
            if (framebuffer != null) {
                framebuffer.release();
            }
            if (!OwnFramebuffer.supported()) {
                finish(block, null, "the graphics card has no framebuffers");
                return;
            }
            framebuffer = new OwnFramebuffer(side, side, true);
            read = BufferUtils.createByteBuffer(side * side * 4);
        }
        if (block.started == 0) {
            block.started = System.currentTimeMillis();
        }
        // The middle of the block on the projection plane, and the ground point there.
        double tileBlocks = look.tileSize / look.pixelsPerBlock;
        double u = (block.bu * BLOCK + BLOCK / 2.0) * tileBlocks, v = (block.bv * BLOCK + BLOCK / 2.0) * tileBlocks;
        double[] ground = look.projection.unproject(u, v, IsoProjection.REFERENCE_Y);

        int previous = GL11.glGetInteger(OwnFramebuffer.BINDING);
        GL11.glPushAttrib(GL11.GL_VIEWPORT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        // As the game's GUI: top left at 0, 0, depth a thousand either way of -2000.
        GL11.glOrtho(0, side, side, 0, 1000, 3000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, 0, -2000);
        try {
            framebuffer.bind();
            GL11.glClearColor(0, 0, 0, 0);
            GL11.glClearDepth(1);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            FreeView view = FreeView.INSTANCE;
            view.drawOffscreen(
                look.dimension,
                look.projection,
                ground[0],
                ground[1],
                look.pixelsPerBlock,
                side,
                side,
                look.night);
            block.frames++;
            block.settledFrames = view.settled() ? block.settledFrames + 1 : 0;
            boolean late = System.currentTimeMillis() - block.started > MAX_WAIT_MS;
            if (late || !view.hasDepth()) {
                finish(block, null, "3D block " + block.bu + "," + block.bv + (late ? " timed out" : " not drawn"));
            } else if (block.settledFrames >= SETTLED_FRAMES) {
                read.clear();
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glReadPixels(0, 0, side, side, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, read);
                int[][] tiles = split(read, look.tileSize);
                finish(block, tiles, tiles == null ? "Empty 3D block " + block.bu + "," + block.bv : null);
            }
        } finally {
            OwnFramebuffer.bind(previous);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    /**
     * The block's pixels as its tiles (ARGB, rows from the top; the framebuffer's rows are from the bottom). What
     * is drawn is opaque: see-through blocks over nothing come out at their own color.
     */
    private static int[][] split(ByteBuffer pixels, int size) {
        int side = size * BLOCK;
        int[][] tiles = new int[BLOCK * BLOCK][];
        boolean[] any = new boolean[BLOCK * BLOCK];
        for (int i = 0; i < tiles.length; i++) {
            tiles[i] = new int[size * size];
        }
        for (int y = 0; y < side; y++) {
            int row = side - 1 - y;
            for (int x = 0; x < side; x++) {
                int at = (row * side + x) * 4;
                int a = pixels.get(at + 3) & 255;
                if (a == 0) {
                    continue;
                }
                int r = pixels.get(at) & 255, g = pixels.get(at + 1) & 255, b = pixels.get(at + 2) & 255;
                int t = (y / size) * BLOCK + x / size;
                tiles[t][(y % size) * size + x % size] = 0xFF000000 | r << 16 | g << 8 | b;
                any[t] = true;
            }
        }
        boolean empty = true;
        for (int i = 0; i < tiles.length; i++) {
            if (any[i]) {
                empty = false;
            } else {
                tiles[i] = null;
            }
        }
        return empty ? null : tiles;
    }

    private void finish(Block block, int[][] tiles, String failed) {
        synchronized (lock) {
            if (tiles != null) {
                block.tiles = tiles;
            } else {
                block.failed = failed;
            }
            if (current == block) {
                current = null;
            }
            trim();
            lock.notifyAll();
        }
    }
}
