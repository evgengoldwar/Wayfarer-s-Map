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
import WayFarMap.client.map.export.TilePyramid;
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
    /** The longest a block waits for all of it to be built (ns). */
    private static final long MAX_WAIT_NS = 60_000_000_000L;
    /** Frames a block must be drawn settled before it is read (a frame's uploads show the next one). */
    private static final int SETTLED_FRAMES = 3;

    /** What is drawn: one picture's settings. */
    static final class Look {

        /** Identity only: a reconnect may load another world with the very same dimension ID. */
        final Object world;
        final int dimension;
        final IsoProjection projection;
        final double pixelsPerBlock;
        final int tileSize;
        final boolean night;
        // Protected by lock. A world change can end the session while tiles() is still enumerating regions.
        private boolean cancelled;

        Look(Object world, int dimension, IsoProjection projection, double pixelsPerBlock, int tileSize,
            boolean night) {
            this.world = world;
            this.dimension = dimension;
            this.projection = projection;
            this.pixelsPerBlock = pixelsPerBlock;
            this.tileSize = tileSize;
            this.night = night;
        }
    }

    static final class Block {

        final Look look;
        final int bu, bv;
        /** Per tile (row by row): its pixels, null if empty; set once drawn. */
        int[][] tiles;
        long started;
        int settledFrames;

        Block(Look look, int bu, int bv) {
            this.look = look;
            this.bu = bu;
            this.bv = bv;
        }

        boolean ready(boolean settled, long now) {
            settledFrames = settled ? settledFrames + 1 : 0;
            return settledFrames >= SETTLED_FRAMES || now - started >= MAX_WAIT_NS;
        }
    }

    private static final FreeShots INSTANCE = new FreeShots();
    private static boolean registered;

    private final Object lock = new Object();
    /** Blocks by place in the active picture, the least recently asked for dropped past {@link #KEPT}. */
    private final LinkedHashMap<Long, Block> blocks = new LinkedHashMap<>(32, 0.75f, true);
    private final ArrayDeque<Block> queue = new ArrayDeque<>();
    /** Held for the whole export, even when workers are writing tiles and the render queue is empty. */
    private Look active;
    private TilePyramid.Progress progress;
    private Block current;
    private String failure;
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

    static void begin(Look look, TilePyramid.Progress progress) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.active != null) {
                throw new IllegalStateException("Another 3D export is running");
            }
            look.cancelled = false;
            INSTANCE.active = look;
            INSTANCE.progress = progress;
        }
    }

    static void end(Look look) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.active == look) {
                INSTANCE.active = null;
                INSTANCE.progress = null;
                INSTANCE.failure = null;
                INSTANCE.clearBlocks();
            }
        }
    }

    private void clearBlocks() {
        current = null;
        queue.clear();
        blocks.clear();
        lock.notifyAll();
    }

    static boolean cancelled(Look look) {
        synchronized (INSTANCE.lock) {
            return look.cancelled || INSTANCE.active == look && INSTANCE.progress.cancelled();
        }
    }

    static void incomplete(Look look) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.active == look && !INSTANCE.progress.cancelled()) {
                INSTANCE.progress.incomplete();
            }
        }
    }

    /** Whether pictures are being made: the view works for them. Any thread. */
    static boolean busy() {
        synchronized (INSTANCE.lock) {
            return INSTANCE.active != null;
        }
    }

    /** A screen in a different dimension must not tear down the export's builders. */
    static boolean drawingOtherDimension(int dimension) {
        synchronized (INSTANCE.lock) {
            return INSTANCE.active != null && INSTANCE.active.dimension != dimension;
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

    private void checkActive(Look look) throws IOException {
        if (active != look || progress.cancelled()) {
            throw new TilePyramid.CancelledException();
        }
        if (failure != null) {
            throw new IOException(failure);
        }
    }

    private int[] get(Look look, int tu, int tv) throws IOException {
        int bu = Math.floorDiv(tu, BLOCK), bv = Math.floorDiv(tv, BLOCK);
        long key = ((long) bu << 32) | (bv & 0xFFFFFFFFL);
        synchronized (lock) {
            checkActive(look);
            Block block = blocks.get(key);
            if (block == null) {
                block = new Block(look, bu, bv);
                blocks.put(key, block);
                queue.add(block);
                trim();
            }
            try {
                // Blocks not drawn yet are never dropped (trim), so it is drawn in time.
                while (block.tiles == null) {
                    lock.wait(200);
                    checkActive(look);
                }
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                throw new TilePyramid.CancelledException();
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
            if (b.tiles != null) {
                it.remove();
            }
        }
    }

    /** Check the world again at capture time. A worker may still be waking up from cancellation. */
    static Block next(Object world) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.active == null) {
                return null;
            }
            if (world == null || world != INSTANCE.active.world || INSTANCE.progress.cancelled()) {
                INSTANCE.active.cancelled = true;
                end(INSTANCE.active);
                return null;
            }
            if (INSTANCE.current == null && !INSTANCE.queue.isEmpty()) {
                INSTANCE.current = INSTANCE.queue.remove();
                INSTANCE.current.started = System.nanoTime();
            }
            return INSTANCE.current;
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || framebuffer == null && !busy()) {
            return;
        }
        Block block = next(Minecraft.getMinecraft().theWorld);
        if (block == null) {
            // Only the render thread may release GL resources.
            if (framebuffer != null && !busy()) {
                framebuffer.release();
                framebuffer = null;
                read = null;
            }
            return;
        }
        try {
            step(block);
        } catch (Throwable t) {
            WayFarMap.LOG.warn("3D map pictures: drawing failed", t);
            fail(block, String.valueOf(t));
        }
    }

    /** Draws until settled, or returns the best available image at the deadline. */
    private void step(Block block) {
        Look look = block.look;
        int side = look.tileSize * BLOCK;
        if (framebuffer == null || framebuffer.width != side) {
            if (framebuffer != null) {
                framebuffer.release();
                framebuffer = null;
                read = null;
            }
            if (!OwnFramebuffer.supported()) {
                fail(block, "the graphics card has no framebuffers");
                return;
            }
            ByteBuffer pixels = BufferUtils.createByteBuffer(side * side * 4);
            framebuffer = new OwnFramebuffer(side, side, true);
            read = pixels;
        }
        // The middle of the block on the projection plane, and the ground point there.
        double tileBlocks = look.tileSize / look.pixelsPerBlock;
        double u = (block.bu * BLOCK + BLOCK / 2.0) * tileBlocks, v = (block.bv * BLOCK + BLOCK / 2.0) * tileBlocks;
        double[] ground = look.projection.unproject(u, v, IsoProjection.REFERENCE_Y);

        OwnFramebuffer.Bindings previous = new OwnFramebuffer.Bindings();
        GL11.glPushAttrib(
            GL11.GL_VIEWPORT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_TRANSFORM_BIT);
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
                look.night,
                block.started);
            if (!view.hasDepth()) {
                fail(block, "3D block " + block.bu + "," + block.bv + " not drawn");
            } else if (block.ready(view.settled(), System.nanoTime())) {
                read.clear();
                GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
                try {
                    GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                    GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
                    GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
                    GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
                    GL11.glReadPixels(0, 0, side, side, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, read);
                } finally {
                    GL11.glPopClientAttrib();
                }
                finish(block, split(read, look.tileSize), view.incomplete());
            }
        } finally {
            previous.restore();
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
    static int[][] split(ByteBuffer pixels, int size) {
        int side = size * BLOCK;
        int[][] tiles = new int[BLOCK * BLOCK][];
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
                if (tiles[t] == null) {
                    tiles[t] = new int[size * size];
                }
                tiles[t][(y % size) * size + x % size] = 0xFF000000 | r << 16 | g << 8 | b;
            }
        }
        // An entire block may be transparent at the edge of a projected chunk.
        return tiles;
    }

    /** A fatal draw error invalidates all outstanding requests, including ones earlier in the writer's queue. */
    static void fail(Block block, String reason) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.current == block) {
                INSTANCE.failure = reason;
                INSTANCE.clearBlocks();
            }
        }
    }

    static void finish(Block block, int[][] tiles, boolean incomplete) {
        synchronized (INSTANCE.lock) {
            if (INSTANCE.current != block) {
                return; // A cancelled frame must not change the next export's statistics or cache.
            }
            if (block.settledFrames < SETTLED_FRAMES || incomplete) {
                incomplete(block.look);
            }
            block.tiles = tiles;
            INSTANCE.current = null;
            INSTANCE.trim();
            INSTANCE.lock.notifyAll();
        }
    }
}
