package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import WayFarMap.WayFarMap;
import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.share.DevStress;

/**
 * The 3D map, drawn from the recorded blocks at any angle, zoom and cut: the only way the 3D map is drawn, so turning,
 * going back to a view and cutting never change how it looks.
 * <p>
 * Up close every block is drawn ({@link FreeMesher}); from afar the chunks are drawn as colored cubes of 1, 2, 4...
 * blocks
 * ({@link FreeLod}), always a few pixels each, so the view is light at any zoom. Everything is built by background
 * threads and kept: moving, turning and zooming only draw what is already there, and what will be wanted next (the
 * next zoom level, the area around the player while the map is closed) is built ahead. While something isn't built
 * yet, the nearest level that is takes its place: there are no holes.
 * <p>
 * The cut is done by the graphics card: everything above it is left out, and its lid is drawn from a small picture of
 * the layer the cut passes through, made from the chunks' kept columns ({@link FreeColumns}) at once.
 */
public final class FreeView {

    public static final FreeView INSTANCE = new FreeView();

    /** No cut. */
    public static final int NO_CUT = Integer.MAX_VALUE;
    /** Screen pixels per block from which every block is drawn; below, cubes of a few pixels. */
    private static final double NEAR_PIXELS = 4;
    /** Chunks drawn block by block at most (the nearest to the middle); farther ones as cubes of one block. */
    private static final int MAX_NEAR = 3600;
    /** Memory of the graphics card for the drawings, in bytes: block by block, and from afar. */
    private static final long NEAR_BYTES = 448L << 20, TILE_BYTES = 320L << 20;
    /** Memory for the chunks' columns. */
    private static final long COLUMNS_BYTES = Math.max(
        64L << 20,
        Math.min(
            256L << 20,
            Runtime.getRuntime()
                .maxMemory() / 24));
    /** Time per frame spent handing finished drawings to the graphics card. */
    private static final long UPLOAD_NANOS = 5_000_000L;
    /** Same, per game tick while the map is open, and while it is closed. */
    private static final long TICK_UPLOAD_NANOS = 12_000_000L, BACKGROUND_NANOS = 2_000_000L;
    /** Light of the cut's lid, of 15. */
    private static final int CUT_LIGHT = 11;
    /** Chunks looked for at most this far from the middle of the screen, in chunks. */
    private static final int REACH = 2048;

    // ---------------------------------------------------------------- what is kept

    /** A chunk drawn block by block. */
    private static final class Near {

        long loggedAgain;
        final int cx, cz;
        long time, around;
        int opaque = -1, translucent = -1;
        /**
         * The blocks drawn their own ways, 4 parts: recorded models (pass 0, 1), then what the game's renderers drew
         * (pass 0, 1). Each part is pairs of a texture (0: the block atlas) and the list of what is drawn with it.
         */
        int[][] special;
        /** Which of the 4 parts have something, by bit. */
        int specialParts;
        long bytes;
        boolean ready;
        int lastFrame;
        /** A newer drawing being finished (its blocks for the game's renderers), shown once done. */
        Build pending;
        /** The see-through quads of {@link #translucent}, in the order they are drawn; null if none. */
        int[] translucentData;
        /** The direction toward the viewer they were sorted for (NaN: never). */
        double sortedX = Double.NaN, sortedY, sortedZ;

        Near(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
        }
    }

    private static final class Build {

        long time, around;
        int opaque = -1, translucent = -1;
        int[] specials;
        /** The chunks the drawing was made from (3x3), for the game's renderers; dropped once they are done. */
        ChunkBlocks[] around3;
        long bytes;
        /** The quads still to hand to the card (a few at a time: a huge chunk held a frame up for seconds). */
        int[] opaqueData, translucentData;
        int opaqueAt, translucentAt;
        int[] opaqueParts = new int[0], translucentParts = new int[0];
        /** The see-through quads, kept to be sorted again as the view turns. */
        int[] keptTranslucent;
        long compileNanos;
        String bigLog;
    }

    /**
     * Whether the backs of the blocks near are left out ({@code -Dwayfarmap.cullBacks=true}). Off: what tile entities
     * draw is taken without culling, and parts mods draw one-sided were missing seen from behind (holes in models).
     */
    private static final boolean CULL_BACKS = Boolean.getBoolean("wayfarmap.cullBacks");

    /** Chunks put off as the regions in memory are older than the store: since when. */
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> staleSince = new java.util.concurrent.ConcurrentHashMap<>();

    /** At most this many quads of a chunk or tile are handed to the card at once. */
    private static final int PART_QUADS = 16384;
    private FreeLod.Result compilingTile;
    private Build tileBuild;
    /** Quads of the blocks for the game's renderers handed to the card at once (a list each). */
    private static final int SPECIAL_PART_INTS = 8192 * 4 * FreeMesher.INTS;
    /** Drawings being handed to the card, part by part, oldest first. */
    private final java.util.ArrayDeque<Object[]> compiling = new java.util.ArrayDeque<>();

    /** A tile drawn from afar. */
    private static final class Tile {

        final int level, tx, tz;
        long timeHash;
        int opaque = -1, translucent = -1;
        long bytes;
        int lastFrame;
        int yMax = 255;

        Tile(int level, int tx, int tz) {
            this.level = level;
            this.tx = tx;
            this.tz = tz;
        }
    }

    /** What is known of a tile's chunks: whether any is recorded, their highest block, their times. */
    private static final class TileMeta {

        int count, yMax = -1;
        long hash;
        int checked = Integer.MIN_VALUE;
        /** Some of its regions' chunk lists weren't read yet: looked at again next frame. */
        boolean incomplete;
    }

    private final Map<Long, Near> nears = new HashMap<>();
    private long nearBytes;
    @SuppressWarnings("unchecked")
    private final Map<Long, Tile>[] tiles = new Map[FreeLod.LEVELS + 1];
    @SuppressWarnings("unchecked")
    private final Map<Long, TileMeta>[] metas = new Map[FreeLod.LEVELS + 1];
    private long tileBytes;
    /** Reads, unpacks and builds for the dimension shown; null until shown. */
    private FreePipeline pipeline;
    /** Chunks drawn block by block waiting for their blocks the game draws (render thread). */
    private final ArrayDeque<Near> specialsQueue = new ArrayDeque<>();

    private int dimension = Integer.MIN_VALUE;
    private volatile BlockStore store;
    /** The recorded world as the render thread reads it (picking, the game's renderers). */
    private FreeAccess access;
    private volatile int generation;
    private int frame;
    private int lightmap = -1;
    /** Blocks whose renderer failed with the map's world: drawn as plain boxes from then on. */
    private final Set<Block> broken = new HashSet<>();
    private final DoubleBuffer plane = BufferUtils.createDoubleBuffer(4);
    private final FloatBuffer matrix = BufferUtils.createFloatBuffer(16);
    /** The cut drawn last. */
    private int cut = NO_CUT;
    /** Whether something in sight isn't drawn as it should be yet. */
    private boolean pending;
    /** Drawing off the screen ({@link #drawOffscreen}): window pixels a GUI pixel then, and the light at night. */
    private boolean offscreen, night;
    private double offscreenFactor;

    private FreeView() {
        for (int level = 1; level <= FreeLod.LEVELS; level++) {
            tiles[level] = new HashMap<>();
            metas[level] = new HashMap<>();
        }
    }

    private static long key(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }

    /** Frees everything (resource packs changed, world left). Render thread. */
    public void reset() {
        generation++;
        ViewLog.log("RESET", "everything drawn thrown away (resource packs changed, world left or other dimension)");
        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }
        for (Near near : nears.values()) {
            free(near);
        }
        nears.clear();
        nearBytes = 0;
        for (int level = 1; level <= FreeLod.LEVELS; level++) {
            for (Tile tile : tiles[level].values()) {
                free(tile);
            }
            tiles[level].clear();
            metas[level].clear();
        }
        tileBytes = 0;
        specialsQueue.clear();
        if (specialsJob != null) {
            specialsJob.drop();
            specialsJob = null;
        }
        compiling.clear();
        if (tileBuild != null) {
            deleteBuild(tileBuild);
            tileBuild = null;
            compilingTile = null;
        }
        lid.clear();
        broken.clear();
        FreeBlocks.clear();
        FreeBlocks.clearColors();
        access = null;
        store = null;
        dimension = Integer.MIN_VALUE;
    }

    private void free(Near near) {
        deleteList(near.opaque);
        deleteList(near.translucent);
        deleteSpecials(near.special);
        near.special = null;
        near.specialParts = 0;
        if (near.pending != null) {
            deleteBuild(near.pending);
            near.pending = null;
        }
        near.opaque = near.translucent = -1;
        near.translucentData = null;
    }

    private static void free(Tile tile) {
        deleteList(tile.opaque);
        deleteList(tile.translucent);
        tile.opaque = tile.translucent = -1;
    }

    private static void deleteList(int mesh) {
        FreeMeshes.delete(mesh);
    }

    /** Deletes what a drawing not shown has on the card. */
    private static void deleteBuild(Build build) {
        deleteList(build.opaque);
        deleteList(build.translucent);
        for (int part : build.opaqueParts) {
            deleteList(part);
        }
        for (int part : build.translucentParts) {
            deleteList(part);
        }
        build.opaque = build.translucent = -1;
        build.opaqueParts = build.translucentParts = new int[0];
        build.opaqueData = build.translucentData = null;
    }

    /** Window pixels per GUI pixel of what is drawn now. */
    private double factor() {
        return offscreen ? offscreenFactor : ScaledScreen.currentFactor();
    }

    /**
     * Draws the view into the bound framebuffer, {@code width} by {@code height} of its pixels with the projection set
     * to them (GUI-like: top left at 0, 0), at {@code pixelsPerBlock}, by day or at night: a picture of the map
     * ({@link FreeShots}). Render thread.
     */
    void drawOffscreen(int dimensionId, IsoProjection p, double centerX, double centerZ, double pixelsPerBlock,
        int width, int height, boolean atNight) {
        offscreen = true;
        offscreenFactor = 1;
        night = atNight;
        try {
            draw(dimensionId, p, centerX, centerZ, pixelsPerBlock, width, height, NO_CUT, false);
        } finally {
            offscreen = false;
            night = false;
        }
    }

    /** Whether something in sight is still being drawn. */
    public boolean building() {
        return pending;
    }

    /** Sets up for the dimension; false if there is nothing recorded. */
    private boolean begin(int dimensionId) {
        BlockStore s = IsoMap.INSTANCE.store(dimensionId);
        if (s == null) {
            return false;
        }
        if (dimensionId != dimension || store != s) {
            reset();
            dimension = dimensionId;
            store = s;
        }
        if (THROUGHPUT != null && !throughputStarted) {
            throughputStarted = true;
            Thread bench = new Thread(() -> throughput(s), "WayFarMap 3D throughput bench");
            bench.setDaemon(true);
            bench.start();
        }
        if (pipeline == null) {
            pipeline = new FreePipeline(s, this::run, COLUMNS_BYTES, generation);
            pipeline.start(benchWorkers > 0 ? benchWorkers : FreePipeline.workerCount());
            access = new FreeAccess(s, pipeline.inMemory, false);
        }
        FreeBlocks.prepareColors();
        return true;
    }

    // ---------------------------------------------------------------- what to draw

    /** The screen's view: which boxes of the world show. */
    private static final class View {

        final IsoProjection p;
        final double centerX, centerZ, scale;
        final double minU, maxU, minV, maxV;
        final int fromX, toX, fromZ, toZ;
        final int middleX, middleZ;

        View(IsoProjection p, double centerX, double centerZ, double scale, double width, double height) {
            this.p = p;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.scale = scale;
            double u0 = p.u(centerX, centerZ), v0 = p.v(centerX, IsoProjection.REFERENCE_Y, centerZ);
            minU = u0 - width / 2.0 / scale;
            maxU = u0 + width / 2.0 / scale;
            minV = v0 - height / 2.0 / scale;
            maxV = v0 + height / 2.0 / scale;
            middleX = (int) Math.floor(centerX) >> 4;
            middleZ = (int) Math.floor(centerZ) >> 4;
            double minX = centerX, maxX = centerX, minZ = centerZ, maxZ = centerZ;
            for (double su : new double[] { minU, maxU }) {
                for (double sv : new double[] { minV, maxV }) {
                    for (double y : new double[] { 0, 256 }) {
                        double[] ground = p.unproject(su, sv, y);
                        minX = Math.min(minX, ground[0]);
                        maxX = Math.max(maxX, ground[0]);
                        minZ = Math.min(minZ, ground[1]);
                        maxZ = Math.max(maxZ, ground[1]);
                    }
                }
            }
            fromX = Math.max(middleX - REACH, (int) Math.floor(minX) >> 4) - 1;
            toX = Math.min(middleX + REACH, (int) Math.floor(maxX) >> 4) + 1;
            fromZ = Math.max(middleZ - REACH, (int) Math.floor(minZ) >> 4) - 1;
            toZ = Math.min(middleZ + REACH, (int) Math.floor(maxZ) >> 4) + 1;
        }

        boolean shows(double x0, double y0, double z0, double x1, double y1, double z1) {
            double[] box = p.projectBox(x0, y0, z0, x1, y1, z1);
            return !(box[2] < minU || box[0] > maxU || box[3] < minV || box[1] > maxV);
        }

        /** Squared distance in chunks of a chunk from the middle. */
        long distance(int cx, int cz) {
            long dx = cx - middleX, dz = cz - middleZ;
            return dx * dx + dz * dz;
        }
    }

    /** The level drawn at a zoom: 0 block by block, n cubes of {@code 1 << (n - 1)} blocks. */
    private static int levelFor(double pixelsPerBlock) {
        if (pixelsPerBlock >= NEAR_PIXELS) {
            return 0;
        }
        int level = 1;
        double px = NEAR_PIXELS / 2;
        while (level < FreeLod.LEVELS && pixelsPerBlock < px) {
            level++;
            px /= 2;
        }
        return level;
    }

    /** A chunk not drawn block by block yet, drawn meanwhile as its part of a tile from afar. */
    private static final class Clip {

        final Tile tile;
        /** The chunk's corner in the tile, in blocks. */
        final float x0, z0;

        Clip(Tile tile, float x0, float z0) {
            this.tile = tile;
            this.x0 = x0;
            this.z0 = z0;
        }
    }

    /** What a frame draws. */
    private static final class Frame {

        final List<Near> near = new ArrayList<>();
        final List<Tile> tiles = new ArrayList<>();
        final List<Clip> clips = new ArrayList<>();
        final List<long[]> plan = new ArrayList<>();
        /** Recorded chunks in sight drawn by nothing (not built yet, no tile to stand in). */
        final List<Long> holes = new ArrayList<>();
    }

    // ---------------------------------------------------------------- drawing

    /**
     * Draws the view over the screen rectangle (0, 0, width, height) in GUI pixels. The point (centerX, REFERENCE_Y,
     * centerZ) shows at the middle; {@code scale} is GUI pixels per block. Blocks from {@code cutY} up are left out
     * ({@link #NO_CUT} for none).
     */
    public void draw(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height, int cutY) {
        draw(dimensionId, p, centerX, centerZ, scale, width, height, cutY, false);
    }

    /** The last frame's view, for drawing models into the map's depth ({@link #depthAt}). */
    private IsoProjection depthView;
    private double depthCenterX, depthCenterZ, depthPerBlock, depthScale;

    /**
     * As {@link #draw(int, IsoProjection, double, double, double, int, int, int)}; with {@code keepDepth} the map's
     * depth is left in the depth buffer, so models drawn next (the mobs, the player) hide behind the map exactly as
     * blocks do, at any angle, zoom and cut. Whoever keeps it clears it after.
     */
    public void draw(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height, int cutY, boolean keepDepth) {
        depthView = null;
        if (!offscreen && FreeShots.drawingOtherDimension(dimensionId)) {
            Theme.centered(Minecraft.getMinecraft().fontRenderer, Lang.format("wayfarmap.pictures.making"),
                width / 2, height / 2 - 4, Theme.TEXT);
            return;
        }
        if (!begin(dimensionId)) {
            return;
        }
        long started = System.nanoTime();
        frame++;
        cut = cutY;
        pending = false;
        access.forget();
        upload(UPLOAD_NANOS);
        long uploaded = System.nanoTime();
        double pixelsPerBlock = scale * factor();
        int level = levelFor(pixelsPerBlock);
        View view = new View(p, centerX, centerZ, scale, width, height);
        Frame f = new Frame();
        if (level == 0) {
            pickNear(view, f);
        } else {
            pickTiles(view, level, f);
        }
        prefetch(view, level, f);
        boolean shaders = FreeShaders.ready();
        if (shaders) {
            // The lid's runs are kept ready also without a cut, so turning it on shows it at once.
            lid.update(f, System.nanoTime() + (cut != NO_CUT ? 6_000_000L : 1_500_000L));
            lid.plan(f.plan);
            if (cut != NO_CUT && lid.missing()) {
                pending = true;
            }
        }
        if (offscreen || !FreeShots.busy()) {
            // While pictures are made the screen shows what is built and asks for nothing: their plan stands.
            setPlan(f.plan);
        }
        long planned = System.nanoTime();

        Minecraft mc = Minecraft.getMinecraft();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        checking = checkAsked;
        checkAsked = false;
        try {
            setUp(mc);
            if (checking) {
                guiMatrix.clear();
                GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, guiMatrix);
            }
            GL11.glTranslated(width / 2.0, height / 2.0, 0);
            double reach = (height / 2.0 / scale + 256) / Math.max(0.05, p.sinE) + width / 2.0 / scale;
            loadView(p, scale, reach);
            viewMatrix.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, viewMatrix);
            depthView = p;
            depthCenterX = centerX;
            depthCenterZ = centerZ;
            depthPerBlock = depthPerBlock(reach);
            depthScale = scale;
            if (shaders) {
                GL20.glUseProgram(FreeShaders.terrain);
                FreeMeshes.terrain(FreeShaders.tPlace);
                GL20.glUniform1i(FreeShaders.tAtlas, 0);
                GL20.glUniform1i(FreeShaders.tLightmap, 1);
                GL20.glUniform1f(FreeShaders.tCut, cut == NO_CUT ? 1e6f : cut - 0.002f);
                GL20.glUniform1f(FreeShaders.tAlphaRef, 0.1f);
                GL20.glUniform4f(FreeShaders.tBox, -1e9f, -1e9f, 1e9f, 1e9f);
            } else if (cut != NO_CUT) {
                plane.clear();
                plane.put(0)
                    .put(-1)
                    .put(0)
                    .put(cut - IsoProjection.REFERENCE_Y - 0.002);
                plane.flip();
                GL11.glClipPlane(GL11.GL_CLIP_PLANE0, plane);
                GL11.glEnable(GL11.GL_CLIP_PLANE0);
            }
            // Opaque: block by block, the game's blocks, from afar, the lid.
            textured(shaders, true);
            for (Near near : f.near) {
                if (near.opaque >= 0 || (near.specialParts & 5) != 0) {
                    at(near.cx << 4, near.cz << 4, centerX, centerZ);
                    if (near.opaque >= 0 && shown(LAYER_BLOCKS)) {
                        // Only if asked: the backs left out (half the work for a chunk packed with models).
                        if (CULL_BACKS) {
                            GL11.glEnable(GL11.GL_CULL_FACE);
                        }
                        FreeMeshes.draw(near.opaque);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    if ((near.specialParts & 1) != 0 && shown(LAYER_MODELS)) {
                        callSpecial(near, 0, shaders);
                    }
                    if ((near.specialParts & 4) != 0 && shown(LAYER_GAME)) {
                        // Blocks the game's renderers draw here, backs left out as the game draws its terrain (they
                        // are made for it): through the clear pixels of mods' glass the insides of the far sides
                        // showed. Not the recorded models: what tile entities draw has one-sided parts.
                        GL11.glEnable(GL11.GL_CULL_FACE);
                        callSpecial(near, 2, shaders);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    GL11.glPopMatrix();
                }
            }
            textured(shaders, false);
            for (Tile tile : f.tiles) {
                if (tile.opaque >= 0 && shown(LAYER_FAR)) {
                    int chunks = FreeLod.tileChunks(tile.level);
                    at(tile.tx * chunks << 4, tile.tz * chunks << 4, centerX, centerZ);
                    FreeMeshes.draw(tile.opaque);
                    GL11.glPopMatrix();
                }
            }
            drawClips(f, shaders, false, centerX, centerZ);
            if (cut != NO_CUT && shaders) {
                lid.draw(f, centerX, centerZ, 0);
                GL20.glUseProgram(FreeShaders.terrain);
                FreeMeshes.terrain(FreeShaders.tPlace);
            }
            // See-through, the farthest first.
            GL11.glEnable(GL11.GL_BLEND);
            OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 1, 0);
            // While checking the drawing, the see-through things are in the depth too (to be found where they are).
            GL11.glDepthMask(checking);
            if (shaders) {
                GL20.glUniform1f(FreeShaders.tAlphaRef, 0.004f);
            }
            sortFarFirst(f, p);
            textured(shaders, true);
            resortsLeft = RESORTS_PER_FRAME;
            for (Near near : f.near) {
                if (near.translucent >= 0) {
                    sortTranslucent(near, p);
                }
                if (near.translucent >= 0 || (near.specialParts & 10) != 0) {
                    at(near.cx << 4, near.cz << 4, centerX, centerZ);
                    if (near.translucent >= 0 && shown(LAYER_SEE_THROUGH)) {
                        // The map's own faces of see-through cubes (glass, ice, water), backs left out as the game
                        // does: through a glass top the insides of the far walls showed, every pane framed (a grid
                        // in a patch of glass the game draws clear).
                        GL11.glEnable(GL11.GL_CULL_FACE);
                        FreeMeshes.draw(near.translucent);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    if ((near.specialParts & 2) != 0 && shown(LAYER_MODELS)) {
                        callSpecial(near, 1, shaders);
                    }
                    if ((near.specialParts & 8) != 0 && shown(LAYER_GAME)) {
                        // The see-through ones the game's renderers draw (mods' stained glass) the same.
                        GL11.glEnable(GL11.GL_CULL_FACE);
                        callSpecial(near, 3, shaders);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    GL11.glPopMatrix();
                }
            }
            textured(shaders, false);
            for (Tile tile : f.tiles) {
                if (tile.translucent >= 0 && shown(LAYER_FAR)) {
                    int chunks = FreeLod.tileChunks(tile.level);
                    at(tile.tx * chunks << 4, tile.tz * chunks << 4, centerX, centerZ);
                    FreeMeshes.draw(tile.translucent);
                    GL11.glPopMatrix();
                }
            }
            drawClips(f, shaders, true, centerX, centerZ);
            if (cut != NO_CUT && shaders) {
                lid.draw(f, centerX, centerZ, 1);
            }
            if (checking) {
                checking = false;
                check(f, level, centerX, centerZ, width, height);
            }
        } finally {
            if (shaders) {
                GL20.glUseProgram(0);
                FreeMeshes.terrain(-1);
            }
            // The map is the background: what is drawn over it (the panels, the markers) mustn't hide behind it.
            GL11.glDepthMask(true);
            if (!keepDepth) {
                GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            }
            GL11.glDisable(GL11.GL_CLIP_PLANE0);
            OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
            GL11.glMatrixMode(GL11.GL_TEXTURE);
            GL11.glLoadIdentity();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
            GL11.glColor4f(1f, 1f, 1f, 1f);
        }
        long drawn = System.nanoTime();
        if (ViewLog.on()) {
            ViewLog.glErrors("drawing the 3D map");
            viewLog(dimensionId, p, centerX, centerZ, scale * factor(), level, width, height, f, drawn - started);
        }
        if (frame % 30 == 0) {
            evict();
        }
        stats.pending = pending;
        stats.frame(level, f.near.size(), f.tiles.size(), uploaded - started, planned - uploaded, drawn - planned);
        bench(level, drawn - started);
    }

    // ---------------------------------------------------------------- checking the drawing

    private boolean checkAsked, checking;
    private final FloatBuffer guiMatrix = BufferUtils.createFloatBuffer(16);

    /**
     * Checks the next frame's drawing against the recorded blocks (key 8, the log on): each few pixels of the map where
     * nothing is drawn, no whole block may be in the way of the look (a hole, a block seen through). Written to the 3D
     * view log as CHECK. Points drawn where no block is near are not counted: models reach out of their blocks (an
     * enchanting table's book), so they were mostly false alarms.
     */
    public void askCheck() {
        checkAsked = true;
    }

    private void check(Frame f, int level, double centerX, double centerZ, int width, int height) {
        long t0 = System.nanoTime();
        FloatBuffer projection = BufferUtils.createFloatBuffer(16), view = BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection);
        viewMatrix.rewind();
        view.put(viewMatrix);
        view.flip();
        viewMatrix.rewind();
        IntBuffer viewport = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport);
        // The map's rectangle on the window.
        FloatBuffer a = BufferUtils.createFloatBuffer(3), b = BufferUtils.createFloatBuffer(3);
        guiMatrix.rewind();
        org.lwjgl.util.glu.GLU.gluProject(0, 0, 0, guiMatrix, projection, viewport, a);
        guiMatrix.rewind();
        projection.rewind();
        viewport.rewind();
        org.lwjgl.util.glu.GLU.gluProject(width, height, 0, guiMatrix, projection, viewport, b);
        projection.rewind();
        viewport.rewind();
        int x0 = (int) Math.ceil(Math.min(a.get(0), b.get(0))) + 2, x1 = (int) Math.max(a.get(0), b.get(0)) - 2;
        int y0 = (int) Math.ceil(Math.min(a.get(1), b.get(1))) + 2, y1 = (int) Math.max(a.get(1), b.get(1)) - 2;
        if (x1 <= x0 || y1 <= y0) {
            return;
        }
        int w = x1 - x0, h = y1 - y0;
        FloatBuffer depth = BufferUtils.createFloatBuffer(w * h);
        GL11.glReadPixels(x0, y0, w, h, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depth);
        // The chunks drawn now (a hole only counts where the map draws the chunk).
        java.util.Set<Long> drawn = new java.util.HashSet<>();
        for (Near near : f.near) {
            if (near.ready) {
                drawn.add(key(near.cx, near.cz));
            }
        }
        for (Tile tile : f.tiles) {
            int chunks = FreeLod.tileChunks(tile.level);
            for (int i = 0; i < chunks * chunks; i++) {
                drawn.add(key(tile.tx * chunks + i % chunks, tile.tz * chunks + i / chunks));
            }
        }
        // The heights the drawn chunks have blocks between: a look through the empty sky (most of the points that
        // draw nothing) is followed only there, not through the whole height of the world.
        drawnBottom = 256;
        drawnTop = -1;
        for (long k : drawn) {
            int cx = (int) (k >> 32), cz = (int) k;
            int top = access.store.top(cx, cz);
            if (top >= 0) {
                drawnTop = Math.max(drawnTop, top);
                drawnBottom = Math.min(drawnBottom, access.store.bottom(cx, cz));
            }
        }
        int step = Math.max(2, (int) Math.sqrt((double) w * h / 40000));
        int samples = 0, holes = 0;
        StringBuilder holeList = new StringBuilder();
        Map<Long, Integer> holeChunks = new HashMap<>();
        FloatBuffer near = BufferUtils.createFloatBuffer(3), far = BufferUtils.createFloatBuffer(3);
        // One inversion for all the points (the library's unproject inverted the matrices again for each of them,
        // three times a point: most of the check's time).
        double[] inverse = inverse(projection, view);
        int[] vp = { viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3) };
        for (int py = 0; py < h; py += step) {
            for (int px = 0; px < w; px += step) {
                samples++;
                float d = depth.get(py * w + px);
                double wx = x0 + px + 0.5, wy = y0 + py + 0.5;
                unproject(inverse, vp, wx, wy, 0, near);
                unproject(inverse, vp, wx, wy, 1, far);
                double ax = near.get(0) + centerX, ay = near.get(1) + IsoProjection.REFERENCE_Y,
                    az = near.get(2) + centerZ;
                double bx = far.get(0) + centerX, by = far.get(1) + IsoProjection.REFERENCE_Y,
                    bz = far.get(2) + centerZ;
                double dx = bx - ax, dy = by - ay, dz = bz - az;
                double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (length <= 0) {
                    continue;
                }
                dx /= length;
                dy /= length;
                dz /= length;
                if (d >= 0.99999f) {
                    // Nothing drawn: the look must pass no whole block of a chunk drawn now.
                    int[] hit = firstCube(ax, ay, az, dx, dy, dz, length, drawn);
                    if (hit != null) {
                        holes++;
                        holeChunks.merge(key(hit[0] >> 4, hit[2] >> 4), 1, Integer::sum);
                        if (holes <= 12) {
                            holeList.append(' ')
                                .append(hit[0])
                                .append(' ')
                                .append(hit[1])
                                .append(' ')
                                .append(hit[2])
                                .append(' ')
                                .append(ViewLog.block(hit[3]))
                                .append(FreeBlocks.draw(hit[3]) == FreeBlocks.DRAW_CUBE ? " cube" : " its own way")
                                .append(faces(hit[0], hit[1], hit[2]))
                                .append(" (screen ")
                                .append(x0 + px)
                                .append(' ')
                                .append(viewport.get(3) - (y0 + py))
                                .append(");");
                        }
                    }
                }
            }
        }
        ViewLog.log(
            "CHECK",
            "level " + level
                + (cut != NO_CUT ? " cut " + cut : "")
                + " layers hidden "
                + hiddenLayers
                + ": "
                + samples
                + " points, "
                + holes
                + " holes (a whole block seen through) in "
                + (System.nanoTime() - t0) / 1_000_000
                + " ms");
        if (holes > 0) {
            ViewLog.log("CHECK", "  holes, the block seen through:" + holeList + " by chunk " + chunks(holeChunks));
        }
        lastCheck = new int[] { samples, holes };
    }

    /** The last check: points, holes (for the dev tests). */
    public int[] lastCheck;

    /** For a hole: each side's neighbor (o = opaque: the side left out) and the side's icon (- = none). */
    private String faces(int x, int y, int z) {
        StringBuilder r = new StringBuilder(" sides");
        Block block = access.getBlock(x, y, z);
        for (int side = 0; side < 6; side++) {
            int[] n = FreeMesher.NEXT[side];
            int next = access.cell(x + n[0], y + n[1], z + n[2]);
            boolean opaque = next == FreeAccess.BELOW || FreeBlocks.opaque(FreeBlocks.key(next));
            IIcon icon;
            try {
                icon = block.getIcon(access, x, y, z, side);
            } catch (Throwable t) {
                icon = null;
            }
            r.append(' ')
                .append(side)
                .append(opaque ? "o" : "")
                .append(icon == null ? "-" : "")
                .append(opaque ? "(" + ViewLog.block(FreeBlocks.key(next)) + ")" : "");
        }
        return r.toString();
    }

    private static String chunks(Map<Long, Integer> counts) {
        StringBuilder r = new StringBuilder();
        counts.entrySet()
            .stream()
            .sorted((x, y) -> y.getValue() - x.getValue())
            .limit(8)
            .forEach(
                e -> r.append(' ')
                    .append(e.getKey() >> 32)
                    .append(',')
                    .append((int) (long) e.getKey())
                    .append('=')
                    .append(e.getValue()));
        return r.toString();
    }

    /** The inverse of projection times view (both column-major, as GL keeps them), column-major. */
    private static double[] inverse(FloatBuffer projection, FloatBuffer view) {
        double[] p = new double[16], v = new double[16], m = new double[16];
        for (int i = 0; i < 16; i++) {
            p[i] = projection.get(i);
            v[i] = view.get(i);
        }
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                double s = 0;
                for (int k = 0; k < 4; k++) {
                    s += p[k * 4 + r] * v[c * 4 + k];
                }
                m[c * 4 + r] = s;
            }
        }
        double[] inv = new double[16];
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14]
            - m[9] * m[6] * m[15]
            + m[9] * m[7] * m[14]
            + m[13] * m[6] * m[11]
            - m[13] * m[7] * m[10];
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14]
            + m[8] * m[6] * m[15]
            - m[8] * m[7] * m[14]
            - m[12] * m[6] * m[11]
            + m[12] * m[7] * m[10];
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13]
            - m[8] * m[5] * m[15]
            + m[8] * m[7] * m[13]
            + m[12] * m[5] * m[11]
            - m[12] * m[7] * m[9];
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13]
            + m[8] * m[5] * m[14]
            - m[8] * m[6] * m[13]
            - m[12] * m[5] * m[10]
            + m[12] * m[6] * m[9];
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14]
            + m[9] * m[2] * m[15]
            - m[9] * m[3] * m[14]
            - m[13] * m[2] * m[11]
            + m[13] * m[3] * m[10];
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14]
            - m[8] * m[2] * m[15]
            + m[8] * m[3] * m[14]
            + m[12] * m[2] * m[11]
            - m[12] * m[3] * m[10];
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13]
            + m[8] * m[1] * m[15]
            - m[8] * m[3] * m[13]
            - m[12] * m[1] * m[11]
            + m[12] * m[3] * m[9];
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13]
            - m[8] * m[1] * m[14]
            + m[8] * m[2] * m[13]
            + m[12] * m[1] * m[10]
            - m[12] * m[2] * m[9];
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14]
            - m[5] * m[2] * m[15]
            + m[5] * m[3] * m[14]
            + m[13] * m[2] * m[7]
            - m[13] * m[3] * m[6];
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14]
            + m[4] * m[2] * m[15]
            - m[4] * m[3] * m[14]
            - m[12] * m[2] * m[7]
            + m[12] * m[3] * m[6];
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13]
            - m[4] * m[1] * m[15]
            + m[4] * m[3] * m[13]
            + m[12] * m[1] * m[7]
            - m[12] * m[3] * m[5];
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13]
            + m[4] * m[1] * m[14]
            - m[4] * m[2] * m[13]
            - m[12] * m[1] * m[6]
            + m[12] * m[2] * m[5];
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10]
            + m[5] * m[2] * m[11]
            - m[5] * m[3] * m[10]
            - m[9] * m[2] * m[7]
            + m[9] * m[3] * m[6];
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10]
            - m[4] * m[2] * m[11]
            + m[4] * m[3] * m[10]
            + m[8] * m[2] * m[7]
            - m[8] * m[3] * m[6];
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9]
            + m[4] * m[1] * m[11]
            - m[4] * m[3] * m[9]
            - m[8] * m[1] * m[7]
            + m[8] * m[3] * m[5];
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9]
            - m[4] * m[1] * m[10]
            + m[4] * m[2] * m[9]
            + m[8] * m[1] * m[6]
            - m[8] * m[2] * m[5];
        double det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
        double d = det == 0 ? 0 : 1 / det;
        for (int i = 0; i < 16; i++) {
            inv[i] *= d;
        }
        return inv;
    }

    /** Window x y and depth z back to the view's space, as gluUnProject does, with the inverse made once. */
    private static void unproject(double[] inv, int[] vp, double x, double y, double z, FloatBuffer out) {
        double nx = (x - vp[0]) / vp[2] * 2 - 1, ny = (y - vp[1]) / vp[3] * 2 - 1, nz = z * 2 - 1;
        double ox = inv[0] * nx + inv[4] * ny + inv[8] * nz + inv[12];
        double oy = inv[1] * nx + inv[5] * ny + inv[9] * nz + inv[13];
        double oz = inv[2] * nx + inv[6] * ny + inv[10] * nz + inv[14];
        double ow = inv[3] * nx + inv[7] * ny + inv[11] * nz + inv[15];
        out.clear();
        out.put(0, (float) (ox / ow));
        out.put(1, (float) (oy / ow));
        out.put(2, (float) (oz / ow));
    }

    /**
     * The first whole opaque block (drawn as a cube, below the cut) the look passes, in a chunk drawn now: {x, y, z,
     * key}, or null.
     */
    /** The lowest and highest block of the chunks drawn, for {@link #firstCube} (set by the check). */
    private int drawnBottom, drawnTop = 255;

    private int[] firstCube(double ax, double ay, double az, double dx, double dy, double dz, double length,
        java.util.Set<Long> drawn) {
        // Only where the look is between the lowest and the highest block of the chunks drawn.
        if (drawnTop < 0) {
            return null;
        }
        double t0 = 0, t1 = length;
        if (Math.abs(dy) > 1e-9) {
            double ta = (drawnTop + 1 - ay) / dy, tb = (drawnBottom - ay) / dy;
            t0 = Math.max(t0, Math.min(ta, tb));
            t1 = Math.min(t1, Math.max(ta, tb));
        }
        double top = cut != NO_CUT ? cut : 256;
        for (double t = t0; t <= t1; t += 0.25) {
            double x = ax + dx * t, y = ay + dy * t, z = az + dz * t;
            if (y >= top || y < 0) {
                continue;
            }
            int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
            if (!drawn.contains(key(bx >> 4, bz >> 4))) {
                continue;
            }
            Block block = access.getBlock(bx, by, bz);
            if (block == Blocks.air) {
                continue;
            }
            int key = Block.getIdFromBlock(block) | access.getBlockMetadata(bx, by, bz) << 16;
            int draw = FreeBlocks.draw(key);
            if ((draw == FreeBlocks.DRAW_CUBE || draw == FreeBlocks.DRAW_SPECIAL) && FreeBlocks.opaque(key)) {
                // Not at the edge of the block (the look may graze it between the samples).
                double fx = x - bx, fy = y - by, fz = z - bz;
                if (fx > 0.1 && fx < 0.9 && fy > 0.1 && fy < 0.9 && fz > 0.1 && fz < 0.9) {
                    return new int[] { bx, by, bz, key };
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- the view's log

    private String loggedView = "";
    private long loggedViewAt, lastFrameAt, secondStart;
    private int secondFrames, secondHolesMax, secondClipsMax;
    private long secondNanos, secondMaxNanos;
    /** Holes in sight: since when, and whether logged. */
    private final Map<Long, long[]> holeSince = new HashMap<>();

    private void viewLog(int dimensionId, IsoProjection p, double centerX, double centerZ, double pixelsPerBlock,
        int level, int width, int height, Frame f, long frameNanos) {
        long now = System.nanoTime();
        if (now - lastFrameAt > 5_000_000_000L) {
            ViewLog.log(
                "OPEN",
                "dimension=" + dimensionId
                    + " gl="
                    + GL11.glGetString(GL11.GL_VERSION)
                    + " | "
                    + GL11.glGetString(GL11.GL_RENDERER)
                    + " angelica="
                    + angelica()
                    + " shaders="
                    + FreeShaders.ready()
                    + " cullBacks="
                    + CULL_BACKS
                    + " near="
                    + nears.size()
                    + " java="
                    + System.getProperty("java.version"));
            secondStart = now;
            loggedView = "";
        }
        lastFrameAt = now;
        double turn = Math.toDegrees(Math.atan2(p.rightZ, p.rightX)), tilt = Math.toDegrees(Math.atan2(p.sinE, p.cosE));
        String view = String.format(
            java.util.Locale.ROOT,
            "level=%d pixelsPerBlock=%.2f turn=%.0f tilt=%.0f middle=%.0f,%.0f cut=%s screen=%dx%d",
            level,
            pixelsPerBlock,
            turn,
            tilt,
            centerX,
            centerZ,
            cut == NO_CUT ? "none" : String.valueOf(cut),
            width,
            height);
        if (!view.equals(loggedView) && now - loggedViewAt > 250_000_000L) {
            loggedView = view;
            loggedViewAt = now;
            ViewLog.log("VIEW", view);
        }
        secondFrames++;
        secondNanos += frameNanos;
        secondMaxNanos = Math.max(secondMaxNanos, frameNanos);
        secondHolesMax = Math.max(secondHolesMax, f.holes.size());
        secondClipsMax = Math.max(secondClipsMax, f.clips.size());
        // Holes kept for long: logged once each.
        Set<Long> seen = new HashSet<>(f.holes);
        holeSince.keySet()
            .retainAll(seen);
        for (long k : f.holes) {
            long[] since = holeSince.computeIfAbsent(k, x -> new long[] { now, 0 });
            if (since[1] == 0 && now - since[0] > 5_000_000_000L) {
                since[1] = 1;
                Near near = nears.get(k);
                ViewLog.log(
                    "HOLE",
                    "chunk " + (int) (k >> 32)
                        + " "
                        + (int) k
                        + " in sight drawn by nothing for 5 s: "
                        + (near == null ? "not built" : near.pending != null ? "being built" : "built, not ready")
                        + ", tile "
                        + (tiles[1].get(key((int) (k >> 32) >> 2, (int) k >> 2)) == null ? "none" : "there")
                        + ", recorded at "
                        + time((int) (k >> 32), (int) k));
            }
        }
        if (now - secondStart >= 1_000_000_000L) {
            ViewLog.log(
                "SECOND",
                String.format(
                    java.util.Locale.ROOT,
                    "frames=%d avgMs=%.1f maxMs=%.1f near=%d tiles=%d clips=%d holes=%d planned=%d compiling=%d "
                        + "specialsWaiting=%d results=%d nearMB=%d tileMB=%d pending=%s uploadMaxMs=%.1f slowestStep=%s:%.1fms",
                    secondFrames,
                    secondNanos / 1e6 / Math.max(1, secondFrames),
                    secondMaxNanos / 1e6,
                    f.near.size(),
                    f.tiles.size(),
                    secondClipsMax,
                    secondHolesMax,
                    f.plan.size(),
                    compiling.size(),
                    specialsQueue.size() + (specialsJob == null ? 0 : 1),
                    pipeline == null ? 0 : pipeline.waiting(),
                    nearBytes >> 20,
                    tileBytes >> 20,
                    pending,
                    uploadMaxNanos / 1e6,
                    slowest,
                    slowestNanos / 1e6));
            uploadMaxNanos = slowestNanos = 0;
            slowest = "-";
            secondStart = now;
            secondFrames = 0;
            secondNanos = secondMaxNanos = 0;
            secondHolesMax = secondClipsMax = 0;
        }
    }

    private static Boolean angelica;

    private static boolean angelica() {
        if (angelica == null) {
            try {
                Class.forName("com.gtnewhorizons.angelica.glsm.GLStateManager", false, FreeView.class.getClassLoader());
                angelica = true;
            } catch (Throwable t) {
                angelica = false;
            }
        }
        return angelica;
    }

    // ---------------------------------------------------------------- measuring how it scales

    /**
     * {@code -Dwayfarmap.pipelineBench=1,2,4,6,8}: with the 3D map left still, everything is thrown away and built
     * again once per number of builders, timed until the view is drawn whole; the results go to the log.
     */
    private static final String BENCH = System.getProperty("wayfarmap.pipelineBench");
    private int[] benchCounts;
    private int benchIndex = -1, benchSettled, benchFrames;
    private long benchStart, benchFrameNanos, benchMaxFrame;
    private long[] benchTotals;
    private int benchWorkers;
    private final List<String> benchLines = new ArrayList<>();

    private void bench(int level, long frameNanos) {
        if (BENCH == null) {
            return;
        }
        long now = System.nanoTime();
        if (benchCounts == null) {
            String[] parts = BENCH.split(",");
            benchCounts = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                benchCounts[i] = Integer.parseInt(parts[i].trim());
            }
            benchStart = now;
            return;
        }
        if (benchIndex >= benchCounts.length) {
            return;
        }
        if (benchIndex < 0) {
            // A few seconds for the game to settle after the map opened.
            if (now - benchStart > 8_000_000_000L) {
                benchNext(now);
            }
            return;
        }
        benchFrames++;
        benchFrameNanos += frameNanos;
        benchMaxFrame = Math.max(benchMaxFrame, frameNanos);
        boolean done = settled() && pipeline != null && pipeline.idle();
        benchSettled = done ? benchSettled + 1 : 0;
        if (benchSettled < 20) {
            return;
        }
        long[] totals = pipeline.totals(), nanos = pipeline.workerNanos();
        long all = Math.max(1, nanos[0] + nanos[1] + nanos[2]);
        String line = String.format(
            "PIPELINE_BENCH level %d, builders %d: %.0f ms; regions %d, chunks unpacked %d, near %d, columns %d,"
                + " tiles %d; builders busy %d%%, idle %d%%, waiting data %d%%; frames %d, avg %.1f ms, max %.1f ms",
            level,
            benchWorkers,
            (now - benchStart) / 1e6,
            totals[0] - benchTotals[0],
            totals[1] - benchTotals[1],
            totals[2] - benchTotals[2],
            totals[3] - benchTotals[3],
            totals[4] - benchTotals[4],
            nanos[0] * 100 / all,
            nanos[1] * 100 / all,
            nanos[2] * 100 / all,
            benchFrames,
            benchFrameNanos / 1e6 / benchFrames,
            benchMaxFrame / 1e6);
        benchLines.add(line);
        WayFarMap.LOG.info(line);
        WayFarMap.LOG.info("PIPELINE_BENCH stats: {}", pipeline.line());
        benchNext(now);
        if (benchIndex >= benchCounts.length) {
            for (String l : benchLines) {
                WayFarMap.LOG.info("PIPELINE_BENCH_SUMMARY {}", l);
            }
        }
    }

    /**
     * {@code -Dwayfarmap.pipelineThroughput=1,2,4,6,8}: the builders' pace alone, without the screen: for each number
     * of builders a pipeline of its own starts cold (nothing unpacked, no columns) and builds every recorded chunk
     * block by block and the tiles of levels 1 to 3 over them; the drawings are thrown away. Results go to the log.
     */
    private static final String THROUGHPUT = System.getProperty("wayfarmap.pipelineThroughput");
    private boolean throughputStarted;

    private void throughput(BlockStore s) {
        try {
            Thread.sleep(20_000L);
            net.minecraft.entity.player.EntityPlayer player = Minecraft.getMinecraft().thePlayer;
            int prx = player == null ? 0 : (int) Math.floor(player.posX) >> 9;
            int prz = player == null ? 0 : (int) Math.floor(player.posZ) >> 9;
            List<long[]> plan = new ArrayList<>();
            Set<Long> ids = new HashSet<>();
            Set<Long> tileKeys = new HashSet<>();
            long order = 0;
            for (int rz = prz - 8; rz <= prz + 8; rz++) {
                for (int rx = prx - 8; rx <= prx + 8; rx++) {
                    if (!s.anyInRegion(rx, rz)) {
                        continue;
                    }
                    for (int i = 0; i < 1024; i++) {
                        int cx = (rx << 5) + (i & 31), cz = (rz << 5) + (i >> 5);
                        if (s.time(cx, cz) == 0 || s.top(cx, cz) < 0) {
                            continue;
                        }
                        plan.add(new long[] { JOB_NEAR, 0, cx, cz, order++ });
                        ids.add(FreePipeline.Job.id(JOB_NEAR, 0, cx, cz));
                        for (int level = 1; level <= 3; level++) {
                            int chunks = FreeLod.tileChunks(level);
                            int tx = Math.floorDiv(cx, chunks), tz = Math.floorDiv(cz, chunks);
                            if (tileKeys.add(FreePipeline.Job.id(JOB_TILE, level, tx, tz))) {
                                plan.add(new long[] { JOB_TILE, level, tx, tz, 1_000_000L + order++, 0 });
                                ids.add(FreePipeline.Job.id(JOB_TILE, level, tx, tz));
                            }
                        }
                    }
                }
            }
            List<String> lines = new ArrayList<>();
            for (String part : THROUGHPUT.split(",")) {
                int n = Integer.parseInt(part.trim());
                java.util.concurrent.atomic.AtomicInteger finished = new java.util.concurrent.atomic.AtomicInteger();
                Set<Long> done = java.util.concurrent.ConcurrentHashMap.newKeySet();
                FreePipeline[] holder = new FreePipeline[1];
                FreePipeline p = new FreePipeline(s, (job, worker) -> {
                    FreePipeline q = holder[0];
                    if (job.kind == JOB_NEAR) {
                        FreeColumns had = q.columns.get(key(job.x, job.z));
                        worker.mesher.makeColumns = had == null || had.time != worker.access.time(job.x, job.z);
                        FreeMesher.Result r = worker.mesher.build(job.x, job.z);
                        if (r.columns != null) {
                            q.columns.put(key(job.x, job.z), r.columns);
                        }
                    } else if (job.kind == JOB_TILE) {
                        worker.lod.build(job.level, job.x, job.z, (cx, cz) -> tileColumns(q, worker, cx, cz), job.hash);
                    } else {
                        long time = worker.access.time(job.x, job.z);
                        FreeColumns c = q.columns.get(key(job.x, job.z));
                        if (time > 0 && (c == null || c.time != time)) {
                            ChunkBlocks blocks = worker.access.chunk(job.x, job.z);
                            if (blocks != null) {
                                q.columns.put(
                                    key(job.x, job.z),
                                    FreeColumns.build(worker.access, blocks, job.x, job.z, time));
                            }
                        }
                    }
                    if (ids.contains(job.id) && done.add(job.id)) {
                        finished.incrementAndGet();
                    }
                }, COLUMNS_BYTES);
                holder[0] = p;
                System.gc();
                Thread.sleep(2000L);
                long start = System.nanoTime();
                long gcStart = FreePipeline.gcNanos();
                p.start(n);
                p.setPlan(plan);
                while (finished.get() < ids.size() && System.nanoTime() - start < 300_000_000_000L) {
                    Thread.sleep(5L);
                }
                long elapsed = System.nanoTime() - start;
                long[] totals = p.totals(), nanos = p.workerNanos();
                long all = Math.max(1, nanos[0] + nanos[1] + nanos[2]);
                String line = String.format(
                    "PIPELINE_THROUGHPUT builders %d: %.0f ms for %d jobs (%d of them done); regions %d, chunks unpacked"
                        + " %d, near %d (%.0f/s), columns %d, tiles %d; builders busy %d%%, idle %d%%, waiting data %d%%;"
                        + " builders' processor time %.0f ms (%.0f%% of busy); GC %.0f ms",
                    n,
                    elapsed / 1e6,
                    ids.size(),
                    finished.get(),
                    totals[0],
                    totals[1],
                    totals[2],
                    totals[2] / (elapsed / 1e9),
                    totals[3],
                    totals[4],
                    nanos[0] * 100 / all,
                    nanos[1] * 100 / all,
                    nanos[2] * 100 / all,
                    nanos[3] / 1e6,
                    nanos[3] * 100.0 / Math.max(1, nanos[0]),
                    (FreePipeline.gcNanos() - gcStart) / 1e6);
                WayFarMap.LOG.info(line);
                WayFarMap.LOG.info("PIPELINE_THROUGHPUT stats: {}", p.line());
                lines.add(line);
                p.close();
            }
            for (String line : lines) {
                WayFarMap.LOG.info("PIPELINE_THROUGHPUT_SUMMARY {}", line);
            }
        } catch (Throwable t) {
            WayFarMap.LOG.warn("Free 3D view: throughput bench failed", t);
        }
    }

    private void benchNext(long now) {
        benchIndex++;
        if (benchIndex >= benchCounts.length) {
            benchWorkers = 0;
            return;
        }
        benchWorkers = benchCounts[benchIndex];
        int keepDimension = dimension;
        reset();
        begin(keepDimension);
        benchStart = System.nanoTime();
        benchSettled = benchFrames = 0;
        benchFrameNanos = benchMaxFrame = 0;
        benchTotals = pipeline == null ? new long[5] : pipeline.totals();
    }

    /** The chunks not drawn block by block yet: each only its own part of the tile standing in for it. */
    private void drawClips(Frame f, boolean shaders, boolean translucent, double centerX, double centerZ) {
        if (!shown(LAYER_FAR)) {
            return;
        }
        for (Clip clip : f.clips) {
            int list = translucent ? clip.tile.translucent : clip.tile.opaque;
            if (list < 0) {
                continue;
            }
            int chunks = FreeLod.tileChunks(clip.tile.level);
            at(clip.tile.tx * chunks << 4, clip.tile.tz * chunks << 4, centerX, centerZ);
            if (shaders) {
                GL20.glUniform4f(FreeShaders.tBox, clip.x0, clip.z0, clip.x0 + 16, clip.z0 + 16);
            } else {
                double[][] sides = { { 1, 0, 0, -clip.x0 }, { -1, 0, 0, clip.x0 + 16 }, { 0, 0, 1, -clip.z0 },
                    { 0, 0, -1, clip.z0 + 16 } };
                for (int i = 0; i < 4; i++) {
                    plane.clear();
                    plane.put(sides[i]);
                    plane.flip();
                    GL11.glClipPlane(GL11.GL_CLIP_PLANE1 + i, plane);
                    GL11.glEnable(GL11.GL_CLIP_PLANE1 + i);
                }
            }
            FreeMeshes.draw(list);
            if (shaders) {
                GL20.glUniform4f(FreeShaders.tBox, -1e9f, -1e9f, 1e9f, 1e9f);
            } else {
                for (int i = 0; i < 4; i++) {
                    GL11.glDisable(GL11.GL_CLIP_PLANE1 + i);
                }
            }
            GL11.glPopMatrix();
        }
    }

    /** The map's view (before a chunk's place), to put back what a renderer took off the stack. */
    private final FloatBuffer viewMatrix = BufferUtils.createFloatBuffer(16);

    private void callSpecial(Near near, int part, boolean shaders) {
        int[] pieces = near.special == null ? null : near.special[part];
        if (pieces == null) {
            return;
        }
        boolean own = false;
        for (int k = 0; k + 1 < pieces.length; k += 2) {
            if (pieces[k] != 0) {
                OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, pieces[k]);
                own = true;
            } else if (own) {
                bindAtlas();
                own = false;
            }
            FreeMeshes.draw(pieces[k + 1]);
        }
        if (own) {
            bindAtlas();
        }
    }

    private static void bindAtlas() {
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        Minecraft.getMinecraft()
            .getTextureManager()
            .bindTexture(TextureMap.locationBlocksTexture);
    }

    private static void deleteSpecials(int[][] special) {
        if (special == null) {
            return;
        }
        for (int[] pieces : special) {
            for (int k = 1; pieces != null && k < pieces.length; k += 2) {
                deleteList(pieces[k]);
            }
        }
    }

    private static ByteBuffer from(ByteBuffer buffer, int offset) {
        ByteBuffer view = buffer.duplicate();
        view.order(ByteOrder.nativeOrder());
        view.position(offset);
        return view;
    }

    private void at(int x, int z, double centerX, double centerZ) {
        GL11.glPushMatrix();
        GL11.glTranslated(x - centerX, -IsoProjection.REFERENCE_Y, z - centerZ);
    }

    private static void textured(boolean shaders, boolean on) {
        if (shaders) {
            GL20.glUniform1f(FreeShaders.tTextured, on ? 1f : 0f);
        } else if (on) {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
        } else {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        }
    }

    /** Chunks whose see-through quads may be sorted again in a frame (the rest wait for the next). */
    private static final int RESORTS_PER_FRAME = 12;
    /** Sorted again once the view has turned by more than this (cosine of 2 degrees). */
    private static final double RESORT_COS = Math.cos(Math.toRadians(2));
    private int resortsLeft;

    /**
     * Puts a chunk's see-through quads in the order the view needs, the farthest first. They are drawn blended and
     * without depth, so in the order they were made (block by block) a patch of glass behind another was drawn over
     * it. The view is parallel, so the order depends only on the direction it looks: sorted again when that turns.
     */
    private void sortTranslucent(Near near, IsoProjection p) {
        int[] data = near.translucentData;
        if (data == null) {
            return;
        }
        // Toward the viewer: against the rays.
        double dx = -p.rayX, dy = -p.rayY, dz = -p.rayZ;
        if (!Double.isNaN(near.sortedX) && near.sortedX * dx + near.sortedY * dy + near.sortedZ * dz >= RESORT_COS) {
            return;
        }
        if (resortsLeft <= 0) {
            return;
        }
        resortsLeft--;
        int quadInts = FreeMesher.INTS * 4, quads = data.length / quadInts;
        long[] order = new long[quads];
        for (int q = 0; q < quads; q++) {
            int b = q * quadInts;
            float x = 0, y = 0, z = 0;
            for (int c = 0; c < 4; c++) {
                int v = b + c * FreeMesher.INTS;
                x += Float.intBitsToFloat(data[v]);
                y += Float.intBitsToFloat(data[v + 1]);
                z += Float.intBitsToFloat(data[v + 2]);
            }
            float depth = (float) ((x * dx + y * dy + z * dz) / 4);
            // Sortable as an int: the float's bits, flipped for negatives; the quad's index below.
            int bits = Float.floatToIntBits(depth);
            bits ^= bits >> 31 & 0x7FFFFFFF;
            order[q] = (long) bits << 32 | q;
        }
        java.util.Arrays.sort(order);
        int[] sorted = new int[quads * quadInts];
        for (int i = 0; i < quads; i++) {
            System.arraycopy(data, (int) order[i] * quadInts, sorted, i * quadInts, quadInts);
        }
        int list = compile(sorted, 0, sorted.length, FreeMesher.INTS, true);
        if (list < 0) {
            return;
        }
        deleteList(near.translucent);
        near.translucent = list;
        near.translucentData = sorted;
        near.sortedX = dx;
        near.sortedY = dy;
        near.sortedZ = dz;
    }

    private static void sortFarFirst(Frame f, IsoProjection p) {
        f.near.sort(
            (a, b) -> Double.compare(p.toward(a.cx * 16 + 8, a.cz * 16 + 8), p.toward(b.cx * 16 + 8, b.cz * 16 + 8)));
        f.tiles.sort((a, b) -> {
            int ca = FreeLod.tileChunks(a.level) * 16, cb = FreeLod.tileChunks(b.level) * 16;
            return Double.compare(
                p.toward(a.tx * ca + ca / 2.0, a.tz * ca + ca / 2.0),
                p.toward(b.tx * cb + cb / 2.0, b.tz * cb + cb / 2.0));
        });
    }

    /**
     * Up close: the chunks in sight drawn block by block. Where some of a little tile's chunks aren't drawn yet, the
     * tile is drawn from afar instead (cubes of one block), so nothing is missing while they are built.
     */
    private void pickNear(View view, Frame f) {
        List<long[]> chunks = new ArrayList<>();
        for (int rz = view.fromZ >> 5; rz <= view.toZ >> 5; rz++) {
            for (int rx = view.fromX >> 5; rx <= view.toX >> 5; rx++) {
                if (!anyInRegion(rx, rz)) {
                    continue;
                }
                int x0 = Math.max(view.fromX, rx << 5), x1 = Math.min(view.toX, (rx << 5) + 31);
                int z0 = Math.max(view.fromZ, rz << 5), z1 = Math.min(view.toZ, (rz << 5) + 31);
                for (int cz = z0; cz <= z1; cz++) {
                    for (int cx = x0; cx <= x1; cx++) {
                        if (store.time(cx, cz) == 0) {
                            continue;
                        }
                        int top = store.top(cx, cz);
                        if (top < 0) {
                            continue;
                        }
                        if (!view.shows(cx << 4, 0, cz << 4, (cx << 4) + 16, top + 2, (cz << 4) + 16)) {
                            continue;
                        }
                        chunks.add(new long[] { cx, cz, view.distance(cx, cz) });
                    }
                }
            }
        }
        chunks.sort((a, b) -> Long.compare(a[2], b[2]));
        nearInSight2 = chunks.isEmpty() ? 0 : chunks.get(Math.min(chunks.size(), MAX_NEAR) - 1)[2];
        // By little tile (4x4 chunks): block by block if all its chunks in sight are, else from afar.
        Map<Long, List<long[]>> groups = new LinkedHashMap<>();
        for (int i = 0; i < chunks.size(); i++) {
            long[] c = chunks.get(i);
            groups.computeIfAbsent(key((int) c[0] >> 2, (int) c[1] >> 2), k -> new ArrayList<>())
                .add(new long[] { c[0], c[1], c[2], i < MAX_NEAR ? 1 : 0 });
        }
        for (Map.Entry<Long, List<long[]>> group : groups.entrySet()) {
            boolean all = true;
            boolean eligible = true;
            for (long[] c : group.getValue()) {
                Near near = nears.get(key((int) c[0], (int) c[1]));
                eligible &= c[3] == 1;
                if (near == null || !near.ready) {
                    all = false;
                }
            }
            int tx = (int) (group.getKey() >> 32), tz = (int) (long) group.getKey();
            Tile tile = tiles[1].get(group.getKey());
            if (all && eligible) {
                for (long[] c : group.getValue()) {
                    Near near = nears.get(key((int) c[0], (int) c[1]));
                    near.lastFrame = frame;
                    f.near.add(near);
                }
            } else if (tile != null && !eligible) {
                tile.lastFrame = frame;
                f.tiles.add(tile);
                pending = true;
            } else if (tile != null) {
                // The chunks ready block by block, the others as their own part of the tile meanwhile: never the
                // whole tile over chunks already drawn (they would turn to cubes and lose their models).
                tile.lastFrame = frame;
                pending = true;
                int span = FreeLod.tileChunks(1);
                for (long[] c : group.getValue()) {
                    Near near = nears.get(key((int) c[0], (int) c[1]));
                    if (near != null && near.ready) {
                        near.lastFrame = frame;
                        f.near.add(near);
                    } else {
                        f.clips.add(new Clip(tile, ((int) c[0] - tx * span) * 16, ((int) c[1] - tz * span) * 16));
                    }
                }
            } else {
                for (long[] c : group.getValue()) {
                    Near near = nears.get(key((int) c[0], (int) c[1]));
                    if (near != null && near.ready) {
                        near.lastFrame = frame;
                        f.near.add(near);
                    } else {
                        f.holes.add(key((int) c[0], (int) c[1]));
                    }
                }
                pending = true;
            }
            // What to build: the chunks block by block (nearest first), the tile to stand in meanwhile.
            long distance = group.getValue()
                .get(0)[2];
            if (eligible) {
                for (long[] c : group.getValue()) {
                    wantNear(f, (int) c[0], (int) c[1], c[2]);
                }
            }
            wantTile(f, 1, tx, tz, distance + (all ? 1_000_000L : 0), !(all && eligible));
        }
    }

    private void wantNear(Frame f, int cx, int cz, long priority) {
        Near near = nears.get(key(cx, cz));
        if (near != null && near.pending != null) {
            return;
        }
        if (near == null || !near.ready) {
            f.plan.add(new long[] { JOB_NEAR, 0, cx, cz, priority });
            pending = true;
            return;
        }
        if ((near.time != time(cx, cz) || near.around != around(cx, cz)) && known(cx, cz)) {
            // Recorded again: drawn again, the old drawing shown meanwhile. Not while a chunk list around isn't
            // known (it reads as nothing recorded then): a huge chunk was drawn again for nothing.
            if (IsoLog.on() && near.loggedAgain != near.time) {
                near.loggedAgain = near.time;
                IsoLog.log(
                    "NEAR_AGAIN " + cx
                        + ","
                        + cz
                        + " time "
                        + near.time
                        + "->"
                        + time(cx, cz)
                        + " around "
                        + near.around
                        + "->"
                        + around(cx, cz));
            }
            f.plan.add(new long[] { JOB_NEAR, 0, cx, cz, priority + 4_000_000L });
        }
    }

    /** From afar: the tiles in sight; a tile not built yet is stood in for by the finer ones or the coarser one. */
    private void pickTiles(View view, int level, Frame f) {
        int chunks = FreeLod.tileChunks(level);
        int fromX = Math.floorDiv(view.fromX, chunks), toX = Math.floorDiv(view.toX, chunks);
        int fromZ = Math.floorDiv(view.fromZ, chunks), toZ = Math.floorDiv(view.toZ, chunks);
        List<long[]> visible = new ArrayList<>();
        for (int tz = fromZ; tz <= toZ; tz++) {
            for (int tx = fromX; tx <= toX; tx++) {
                TileMeta meta = meta(level, tx, tz);
                if (meta.count == 0) {
                    continue;
                }
                int x0 = tx * chunks << 4, z0 = tz * chunks << 4;
                if (!view.shows(x0, 0, z0, x0 + (chunks << 4), meta.yMax + 2, z0 + (chunks << 4))) {
                    continue;
                }
                long d = view.distance(tx * chunks + chunks / 2, tz * chunks + chunks / 2);
                visible.add(new long[] { tx, tz, d });
            }
        }
        visible.sort((a, b) -> Long.compare(a[2], b[2]));
        Set<Long> parents = new HashSet<>();
        List<Object[]> draws = new ArrayList<>();
        for (long[] t : visible) {
            int tx = (int) t[0], tz = (int) t[1];
            Tile tile = tiles[level].get(key(tx, tz));
            wantTile(f, level, tx, tz, t[2], true);
            if (tile != null) {
                draws.add(new Object[] { tile, key(tx >> 1, tz >> 1) });
                continue;
            }
            pending = true;
            // Finer: all four there?
            List<Tile> children = new ArrayList<>();
            boolean all = level > 1;
            for (int i = 0; all && i < 4; i++) {
                int cx = tx * 2 + (i & 1), cz = tz * 2 + (i >> 1);
                if (meta(level - 1, cx, cz).count == 0) {
                    continue;
                }
                Tile child = tiles[level - 1].get(key(cx, cz));
                if (child == null) {
                    all = false;
                } else {
                    children.add(child);
                }
            }
            if (all && !children.isEmpty()) {
                for (Tile child : children) {
                    draws.add(new Object[] { child, key(tx >> 1, tz >> 1) });
                }
                continue;
            }
            if (level < FreeLod.LEVELS && tiles[level + 1].get(key(tx >> 1, tz >> 1)) != null) {
                parents.add(key(tx >> 1, tz >> 1));
                wantTile(f, level + 1, tx >> 1, tz >> 1, t[2], false);
            }
        }
        for (Object[] draw : draws) {
            if (!parents.contains((Long) draw[1])) {
                Tile tile = (Tile) draw[0];
                tile.lastFrame = frame;
                f.tiles.add(tile);
            }
        }
        for (long parent : parents) {
            Tile tile = tiles[level + 1].get(parent);
            tile.lastFrame = frame;
            f.tiles.add(tile);
        }
    }

    /** Asks for a tile to be built if it isn't, or is older than its chunks (checked now and then). */
    private void wantTile(Frame f, int level, int tx, int tz, long priority, boolean needed) {
        if (compilingTile != null && compilingTile.level == level && compilingTile.tx == tx && compilingTile.tz == tz) {
            return;
        }
        long k = key(tx, tz);
        Tile tile = tiles[level].get(k);
        if (tile == null) {
            TileMeta meta = meta(level, tx, tz);
            f.plan.add(new long[] { JOB_TILE, level, tx, tz, priority + (needed ? 0 : 2_000_000L), meta.hash });
            return;
        }
        TileMeta meta = meta(level, tx, tz);
        if (meta.hash != tile.timeHash && !meta.incomplete) {
            f.plan.add(new long[] { JOB_TILE, level, tx, tz, priority + 4_000_000L, meta.hash });
        }
    }

    /** What is known of a tile's chunks; looked at again every few seconds. */
    private TileMeta meta(int level, int tx, int tz) {
        long k = key(tx, tz);
        TileMeta meta = metas[level].get(k);
        if (meta == null) {
            meta = new TileMeta();
            metas[level].put(k, meta);
        }
        if (meta.checked == Integer.MIN_VALUE || frame - meta.checked > 90 && metaChecks < 24) {
            metaChecks++;
            meta.checked = frame;
            int chunks = FreeLod.tileChunks(level);
            int count = 0, yMax = -1;
            long hash = 1125899906842597L;
            int cx0 = tx * chunks, cz0 = tz * chunks;
            boolean incomplete = false;
            for (int rz = cz0 >> 5; rz <= (cz0 + chunks - 1) >> 5; rz++) {
                for (int rx = cx0 >> 5; rx <= (cx0 + chunks - 1) >> 5; rx++) {
                    if (!store.headerKnown(rx, rz)) {
                        pipeline.wantHeader(rx, rz);
                        incomplete = true;
                        pending = true;
                        continue;
                    }
                    if (!store.anyInRegion(rx, rz)) {
                        continue;
                    }
                    int x0 = Math.max(cx0, rx << 5), x1 = Math.min(cx0 + chunks - 1, (rx << 5) + 31);
                    int z0 = Math.max(cz0, rz << 5), z1 = Math.min(cz0 + chunks - 1, (rz << 5) + 31);
                    for (int cz = z0; cz <= z1; cz++) {
                        for (int cx = x0; cx <= x1; cx++) {
                            long time = store.time(cx, cz);
                            if (time == 0) {
                                continue;
                            }
                            count++;
                            yMax = Math.max(yMax, store.top(cx, cz));
                            hash = hash * 31 + time * 1000003L + cx * 31L + cz;
                        }
                    }
                }
            }
            // Neighbouring columns determine visible faces. Corners are never read by FreeLod.
            for (int i = 0; i < chunks; i++) {
                for (int side = 0; side < 4; side++) {
                    int cx = cx0 + (side < 2 ? i : side == 2 ? -1 : chunks);
                    int cz = cz0 + (side >= 2 ? i : side == 0 ? -1 : chunks);
                    long time = store.timeIfKnown(cx, cz);
                    if (time < 0) {
                        pipeline.wantHeader(cx >> 5, cz >> 5);
                        incomplete = true;
                        pending = true;
                    }
                    hash = hash * 31 + time;
                }
            }
            meta.count = count;
            meta.yMax = yMax;
            meta.hash = hash;
            meta.incomplete = incomplete;
            if (incomplete) {
                meta.checked = Integer.MIN_VALUE;
            }
        }
        return meta;
    }

    private int metaChecks;

    /** What may be wanted next: the finer level around the middle (zooming in), the coarser one (zooming out). */
    private void prefetch(View view, int level, Frame f) {
        metaChecks = 0;
        if (level == 0) {
            aroundNear(view, f);
        }
        if (frame % 8 != 0) {
            return;
        }
        if (tileBytes >= TILE_BYTES && (level != 1 || nearBytes >= NEAR_BYTES * 8 / 10)) {
            return;
        }
        // Zooming in: the middle half of the view, one level finer.
        int spanX = (view.toX - view.fromX) / 4, spanZ = (view.toZ - view.fromZ) / 4;
        int mx = (view.fromX + view.toX) / 2, mz = (view.fromZ + view.toZ) / 2;
        if (level == 1 && nearBytes < NEAR_BYTES * 8 / 10) {
            int r = 0;
            for (int cz = mz - spanZ; cz <= mz + spanZ; cz++) {
                for (int cx = mx - spanX; cx <= mx + spanX; cx++) {
                    if (r++ > MAX_NEAR / 2) {
                        break;
                    }
                    if (time(cx, cz) > 0 && store.top(cx, cz) >= 0) {
                        wantNear(f, cx, cz, 8_000_000L + view.distance(cx, cz));
                    }
                }
            }
        } else if (level > 1) {
            int finer = level - 1, chunks = FreeLod.tileChunks(finer);
            for (int tz = Math.floorDiv(mz - spanZ, chunks); tz <= Math.floorDiv(mz + spanZ, chunks); tz++) {
                for (int tx = Math.floorDiv(mx - spanX, chunks); tx <= Math.floorDiv(mx + spanX, chunks); tx++) {
                    if (meta(finer, tx, tz).count > 0) {
                        wantTile(
                            f,
                            finer,
                            tx,
                            tz,
                            8_000_000L + view.distance(tx * chunks + chunks / 2, tz * chunks + chunks / 2),
                            false);
                    }
                }
            }
        }
        if (tileBytes >= TILE_BYTES) {
            return;
        }
        // Zooming out and panning: the next level over twice the view, the one after over four times, the level
        // drawn over half the view more (each about as many tiles as are drawn).
        for (int step = level == 0 ? 1 : 0; step <= 2; step++) {
            int at = level + step;
            if (at > FreeLod.LEVELS) {
                break;
            }
            double grow = step == 0 ? 1.5 : 1 << step;
            int halfX = (int) Math.ceil((view.toX - view.fromX) * grow / 2) + 1;
            int halfZ = (int) Math.ceil((view.toZ - view.fromZ) * grow / 2) + 1;
            int chunks = FreeLod.tileChunks(at);
            for (int tz = Math.floorDiv(mz - halfZ, chunks); tz <= Math.floorDiv(mz + halfZ, chunks); tz++) {
                for (int tx = Math.floorDiv(mx - halfX, chunks); tx <= Math.floorDiv(mx + halfX, chunks); tx++) {
                    if (meta(at, tx, tz).count > 0) {
                        wantTile(
                            f,
                            at,
                            tx,
                            tz,
                            (10_000_000L + 2_000_000L * step)
                                + view.distance(tx * chunks + chunks / 2, tz * chunks + chunks / 2),
                            false);
                    }
                }
            }
        }
    }

    /**
     * Up close: the chunks the view would show turned to any side, built too (after those in sight), so turning
     * shows them at once, drawn as they are, not as cubes while they are built.
     */
    /** Squared distance in chunks of the farthest chunk in sight drawn block by block, the last frame. */
    private long nearInSight2;

    private void aroundNear(View view, Frame f) {
        // Only with room left on the card: else they would be made, freed for the ones in sight, made again...
        if (nearBytes > NEAR_BYTES * 8 / 10 || nearInSight2 <= 0) {
            return;
        }
        // As far as the farthest chunk in sight: what turning can bring into sight.
        long r2 = nearInSight2;
        int r = (int) Math.ceil(Math.sqrt(r2));
        int count = 0;
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                if ((long) dx * dx + (long) dz * dz > r2) {
                    continue;
                }
                int x = view.middleX + dx, z = view.middleZ + dz;
                if (nears.containsKey(key(x, z)) && nears.get(key(x, z)).lastFrame == frame) {
                    continue;
                }
                if (time(x, z) > 0 && store.top(x, z) >= 0) {
                    if (++count > MAX_NEAR / 2) {
                        return;
                    }
                    wantNear(f, x, z, 6_000_000L + view.distance(x, z));
                }
            }
        }
    }

    // ---------------------------------------------------------------- ahead of time

    /**
     * Builds ahead around the player while the map is closed (each game tick, a little), so it opens drawn: the
     * chunks around block by block and the levels from afar over a wider area. Render thread.
     */
    public void background(int dimensionId, double x, double z) {
        if (FreeShots.busy()) {
            // Pictures being made: the view works for them meanwhile.
            return;
        }
        if (!begin(dimensionId)) {
            return;
        }
        frame++;
        upload(BACKGROUND_NANOS);
        if (frame % 20 != 0) {
            return;
        }
        int pcx = (int) Math.floor(x) >> 4, pcz = (int) Math.floor(z) >> 4;
        Frame f = new Frame();
        int radius = 12;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                long d = (long) dx * dx + (long) dz * dz;
                if (d > (long) radius * radius) {
                    continue;
                }
                int cx = pcx + dx, cz = pcz + dz;
                if (time(cx, cz) > 0 && store.top(cx, cz) >= 0) {
                    wantNear(f, cx, cz, d);
                }
            }
        }
        for (int level = 1; level <= 3; level++) {
            int chunks = FreeLod.tileChunks(level), reach = Math.max(1, 48 / chunks);
            int tcx = Math.floorDiv(pcx, chunks), tcz = Math.floorDiv(pcz, chunks);
            for (int tz = tcz - reach; tz <= tcz + reach; tz++) {
                for (int tx = tcx - reach; tx <= tcx + reach; tx++) {
                    if (meta(level, tx, tz).count > 0) {
                        long dx = tx - tcx, dz = tz - tcz;
                        wantTile(f, level, tx, tz, 1000 + level * 100L + dx * dx + dz * dz, false);
                    }
                }
            }
        }
        metaChecks = 0;
        setPlan(f.plan);
        if (frame % 600 == 0) {
            evict();
        }
    }

    /**
     * Goes on handing finished drawings to the graphics card once a game tick while the map is open: frames may be
     * few while nothing moves. Render thread.
     */
    public void tick() {
        if (store != null) {
            upload(TICK_UPLOAD_NANOS);
        }
    }

    /** Kept for the 3D map's tiles: the free view is drawn instead of them now; nothing to do ahead. */
    public void prepare(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height) {}

    // ---------------------------------------------------------------- the builders

    private static final int JOB_NEAR = FreePipeline.NEAR, JOB_TILE = FreePipeline.TILE,
        JOB_COLUMNS = FreePipeline.COLUMNS;

    private void setPlan(List<long[]> wanted) {
        wanted.sort((a, b) -> Long.compare(a[4], b[4]));
        if (wanted.size() > 4000) {
            wanted = new ArrayList<>(wanted.subList(0, 4000));
        }
        // The intermediate seven frames omit prefetch requests. Keep their results eligible until rechecked.
        if (frame % 8 == 0) {
            pipeline.rememberPrefetch(wanted);
        }
        pipeline.setPlan(wanted);
        stats.planned = wanted.size();
    }

    // ---------------------------------------------------------------- reading the store without waiting on it

    /**
     * When the chunk was recorded (0: never), as the store knows it; a region whose chunk list isn't read yet reads
     * as nothing recorded, and its list is asked for (the render thread reads no file). Render thread.
     */
    private long time(int cx, int cz) {
        long time = store.timeIfKnown(cx, cz);
        if (time < 0) {
            pipeline.wantHeader(cx >> 5, cz >> 5);
            pending = true;
            return 0;
        }
        return time;
    }

    private boolean anyInRegion(int rx, int rz) {
        if (!store.headerKnown(rx, rz)) {
            pipeline.wantHeader(rx, rz);
            pending = true;
            return false;
        }
        return store.anyInRegion(rx, rz);
    }

    /** Whether the store knows when the chunk and the four next to it were recorded. */
    private boolean known(int cx, int cz) {
        return store.timeIfKnown(cx, cz) >= 0 && store.timeIfKnown(cx - 1, cz) >= 0
            && store.timeIfKnown(cx + 1, cz) >= 0
            && store.timeIfKnown(cx, cz - 1) >= 0
            && store.timeIfKnown(cx, cz + 1) >= 0;
    }

    /** {@link FreeMesher#around} from what is known now. */
    private long around(int cx, int cz) {
        long h = 17;
        h = h * 31 + time(cx - 1, cz);
        h = h * 31 + time(cx + 1, cz);
        h = h * 31 + time(cx, cz - 1);
        h = h * 31 + time(cx, cz + 1);
        return h;
    }

    // ---------------------------------------------------------------- the builders' work

    /** Does a job on a builder thread, from the regions unpacked only. */
    private void run(FreePipeline.Job job, FreePipeline.Worker worker) {
        FreePipeline p = worker.pipeline();
        if (p != pipeline || p.store != store) {
            p.done(job.id);
            return;
        }
        int x = job.x, z = job.z;
        if (job.kind == JOB_NEAR) {
            // The regions in memory not yet as the store has them (it was recorded again): put off, not built from
            // the old blocks (the plan would ask for it again and again, a huge chunk held up for a second each).
            boolean stale = false;
            for (int i = 0; i < 5 && !stale; i++) {
                int nx = x + (i == 1 ? -1 : i == 2 ? 1 : 0), nz = z + (i == 3 ? -1 : i == 4 ? 1 : 0);
                long known = p.store.timeIfKnown(nx, nz);
                stale = known > 0 && worker.access.time(nx, nz) != known;
            }
            long k = key(x, z);
            if (stale) {
                long now = System.nanoTime();
                Long first = staleSince.get(k);
                if (first == null || now - first > 10_000_000_000L) {
                    // A new time the memory is behind.
                    staleSince.put(k, now);
                    if (IsoLog.on()) {
                        IsoLog.log(
                            "NEAR_STALE " + x + "," + z + " put off: the regions in memory are older than the store");
                    }
                }
                long since = staleSince.get(k);
                // At most a few seconds: should the memory never catch up, built as it is.
                if (System.nanoTime() - since < 3_000_000_000L) {
                    throw new FreeAccess.NotReady(x, z);
                }
            }
            staleSince.remove(k);
            FreeColumns had = p.columns.get(key(x, z));
            worker.mesher.makeColumns = had == null || had.time != worker.access.time(x, z);
            FreeMesher.Result result = worker.mesher.build(x, z);
            result.generation = p.generation;
            if (result.columns != null) {
                p.columns.put(key(x, z), result.columns);
            }
            result.columns = null;
            long bytes = 256L + 4L * (result.opaque.length + (long) result.translucent.length + result.specials.length);
            if (result.specials.length == 0) {
                result.around3 = null;
            } else {
                for (ChunkBlocks chunk : result.around3) {
                    if (chunk != null) {
                        bytes += 4L * chunk.weight();
                    }
                }
            }
            p.finish(job, result, bytes);
        } else if (job.kind == JOB_TILE) {
            if (!FreeBlocks.colorsReady()) {
                throw new FreeAccess.NotReady(x, z);
            }
            FreeLod.Result result = worker.lod
                .build(job.level, x, z, (cx, cz) -> tileColumns(p, worker, cx, cz), job.hash);
            result.generation = p.generation;
            p.finish(job, result, 256L + 4L * (result.opaque.length + (long) result.translucent.length));
        } else {
            long time = worker.access.time(x, z);
            if (time <= 0) {
                return;
            }
            FreeColumns c = p.columns.get(key(x, z));
            if (c != null && c.time == time) {
                return;
            }
            worker.access.limit(48);
            ChunkBlocks blocks = worker.access.chunk(x, z);
            if (blocks != null) {
                p.columns.put(key(x, z), FreeColumns.build(worker.access, blocks, x, z, time));
            }
        }
    }

    /**
     * A chunk's columns for a tile: as made, or made now if its region is unpacked; else the tile is put off (its
     * builder never reads the store).
     */
    private static FreeColumns tileColumns(FreePipeline p, FreePipeline.Worker worker, int cx, int cz) {
        long time = p.store.timeIfKnown(cx, cz);
        if (time < 0) {
            throw new FreeAccess.NotReady(cx, cz);
        }
        if (time == 0) {
            return null;
        }
        FreeColumns c = p.columnsAt(cx, cz, time);
        if (c != null) {
            return c;
        }
        c = p.columnsNow(worker, cx, cz);
        if (c == null) {
            throw new FreeAccess.NotReady(cx, cz);
        }
        return c;
    }

    // ---------------------------------------------------------------- handing drawings to the graphics card

    /** The longest a hand-over to the card took this second, and its longest step (for the log). */
    private long uploadMaxNanos, slowestNanos;
    private String slowest = "-";

    private void slow(String what, long since) {
        long took = System.nanoTime() - since;
        if (took > slowestNanos) {
            slowestNanos = took;
            slowest = what;
        }
    }

    private void upload(long budget) {
        long started = System.nanoTime();
        try {
            uploadWithin(budget);
        } finally {
            uploadMaxNanos = Math.max(uploadMaxNanos, System.nanoTime() - started);
        }
    }

    private void uploadWithin(long budget) {
        long deadline = System.nanoTime() + budget;
        while (System.nanoTime() < deadline) {
            if (compilingTile != null) {
                long t = System.nanoTime();
                if (compilePart(tileBuild, FreeLod.INTS, false)) {
                    tileBuilt(compilingTile, tileBuild);
                    compilingTile = null;
                    tileBuild = null;
                }
                slow("tile", t);
                continue;
            }
            Object[] part = compiling.peek();
            if (part != null) {
                Near near = (Near) part[0];
                Build build = (Build) part[1];
                if (near.pending != build || nears.get(key(near.cx, near.cz)) != near) {
                    // Dropped, or drawn again meanwhile.
                    compiling.poll();
                    if (near.pending != build) {
                        deleteBuild(build);
                    }
                    continue;
                }
                // Not freed for the budget while it is handed over.
                near.lastFrame = Math.max(near.lastFrame, frame - 1);
                long t = System.nanoTime();
                if (compilePart(build, FreeMesher.INTS, true)) {
                    compiling.poll();
                    compiled(near, build);
                }
                slow("compile", t);
                continue;
            }
            SpecialsJob specials = specialsJob;
            if (specials == null) {
                Near waiting = specialsQueue.poll();
                if (waiting != null) {
                    if (waiting.pending != null && nears.get(key(waiting.cx, waiting.cz)) == waiting) {
                        specialsJob = new SpecialsJob(waiting);
                        // Not freed for the budget while its blocks are drawn.
                        waiting.lastFrame = Math.max(waiting.lastFrame, frame - 1);
                    }
                    continue;
                }
            } else {
                if (!specials.wanted()) {
                    specialsJob = null;
                    specials.drop();
                } else {
                    specials.near.lastFrame = Math.max(specials.near.lastFrame, frame - 1);
                    long t = System.nanoTime();
                    if (!specials.drawn) {
                        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
                        try {
                            specials.drawn = specials.step(deadline);
                        } finally {
                            GL11.glPopAttrib();
                        }
                        slow("specials", t);
                    } else {
                        if (specials.lists(deadline)) {
                            specialsJob = null;
                        }
                        slow("specialsLists", t);
                    }
                }
                continue;
            }
            Object done = pipeline == null ? null : pipeline.poll();
            if (done == null) {
                break;
            }
            if (done instanceof FreeMesher.Result) {
                FreeMesher.Result r = (FreeMesher.Result) done;
                if (r.generation == generation) {
                    long t = System.nanoTime();
                    nearBuilt(r);
                    slow("near", t);
                }
            } else {
                FreeLod.Result r = (FreeLod.Result) done;
                if (r.generation == generation) {
                    compilingTile = r;
                    tileBuild = new Build();
                    tileBuild.opaqueData = r.opaque;
                    tileBuild.translucentData = r.translucent;
                }
            }
        }
    }

    private void nearBuilt(FreeMesher.Result r) {
        long k = key(r.cx, r.cz);
        Near near = nears.get(k);
        if (near == null) {
            near = new Near(r.cx, r.cz);
            nears.put(k, near);
        }
        if (near.pending != null) {
            deleteBuild(near.pending);
        }
        Build build = new Build();
        build.time = r.time;
        build.around = r.around;
        build.opaqueData = r.opaque;
        build.translucentData = r.translucent;
        build.bytes = (r.opaque.length + r.translucent.length) * 4L + 256;
        build.specials = r.specials;
        if (IsoLog.on() && r.opaque.length + r.translucent.length > 400_000) {
            build.bigLog = "NEAR_BIG " + r.cx
                + ","
                + r.cz
                + (near.ready
                    ? " again (time " + (near.time == r.time ? "same" : near.time + "->" + r.time)
                        + ", around "
                        + (near.around == r.around ? "same" : "other")
                        + ")"
                    : " first")
                + " quads opaque="
                + r.opaque.length / FreeMesher.INTS / 4
                + " translucent="
                + r.translucent.length / FreeMesher.INTS / 4
                + " specials="
                + r.specials.length
                + " modelQuads="
                + r.modelQuads
                + " hidden="
                + r.hiddenQuads;
        }
        build.around3 = r.specials.length == 0 ? null : r.around3;
        if (ViewLog.on()) {
            ViewLog.log(
                "NEAR",
                r.cx + " "
                    + r.cz
                    + (near.ready ? " again" : " first")
                    + " quads="
                    + (r.opaque.length + r.translucent.length) / FreeMesher.INTS / 4
                    + " specials="
                    + r.specials.length
                    + " modelQuads="
                    + r.modelQuads
                    + " hidden="
                    + r.hiddenQuads);
        }
        near.pending = build;
        near.lastFrame = Math.max(near.lastFrame, frame - 1);
        compiling.add(new Object[] { near, build });
    }

    /** Hands the next part of a drawing to the card; true once all of it is. */
    private boolean compilePart(Build build, int ints, boolean textured) {
        int partInts = PART_QUADS * 4 * ints;
        long start = System.nanoTime();
        if (build.opaqueData != null && build.opaqueAt < build.opaqueData.length) {
            int to = Math.min(build.opaqueData.length, build.opaqueAt + partInts);
            build.opaqueParts = add(
                build.opaqueParts,
                compile(build.opaqueData, build.opaqueAt, to, ints, textured));
            build.opaqueAt = to;
        } else if (build.translucentData != null && build.translucentAt < build.translucentData.length) {
            int to = Math.min(build.translucentData.length, build.translucentAt + partInts);
            build.translucentParts = add(
                build.translucentParts,
                compile(build.translucentData, build.translucentAt, to, ints, textured));
            build.translucentAt = to;
        }
        build.compileNanos += System.nanoTime() - start;
        boolean done = (build.opaqueData == null || build.opaqueAt >= build.opaqueData.length)
            && (build.translucentData == null || build.translucentAt >= build.translucentData.length);
        if (!done) {
            return false;
        }
        build.opaque = joined(build.opaqueParts);
        build.translucent = joined(build.translucentParts);
        build.opaqueParts = build.translucentParts = new int[0];
        build.keptTranslucent = build.translucentData != null && build.translucentData.length > 0
            ? build.translucentData
            : null;
        build.opaqueData = build.translucentData = null;
        return true;
    }

    private static int[] add(int[] lists, int list) {
        if (list < 0) {
            return lists;
        }
        int[] grown = java.util.Arrays.copyOf(lists, lists.length + 1);
        grown[lists.length] = list;
        return grown;
    }

    /** One mesh drawing the parts, -1 if none. */
    private static int joined(int[] parts) {
        return FreeMeshes.join(parts);
    }

    /** All of a drawing is on the card: shown, or its blocks for the game's renderers made first. */
    private void compiled(Near near, Build build) {
        if (build.bigLog != null) {
            IsoLog.log(build.bigLog + " compileMs=" + build.compileNanos / 1_000_000.0);
        }
        if (build.specials.length == 0) {
            finish(near, null, 0, 0);
        } else {
            specialsQueue.add(near);
        }
    }

    /** Shows a chunk's new drawing. */
    private void finish(Near near, int[][] special, int specialParts, long specialBytes) {
        Build build = near.pending;
        near.pending = null;
        deleteList(near.opaque);
        deleteList(near.translucent);
        deleteSpecials(near.special);
        nearBytes -= near.bytes;
        near.opaque = build.opaque;
        near.translucent = build.translucent;
        near.translucentData = build.translucent >= 0 ? build.keptTranslucent : null;
        near.sortedX = Double.NaN;
        near.special = special;
        near.specialParts = specialParts;
        near.time = build.time;
        near.around = build.around;
        near.bytes = FreeMeshes.size(near.opaque) + FreeMeshes.size(near.translucent) + 256 + specialBytes;
        nearBytes += near.bytes;
        near.ready = true;
        DevStress.step("on the 3D map (near)", near.cx, near.cz);
    }

    private void tileBuilt(FreeLod.Result r, Build build) {
        long k = key(r.tx, r.tz);
        Tile tile = tiles[r.level].get(k);
        if (tile == null) {
            tile = new Tile(r.level, r.tx, r.tz);
            tiles[r.level].put(k, tile);
            tile.lastFrame = frame - 1;
        }
        free(tile);
        tileBytes -= tile.bytes;
        tile.opaque = build.opaque;
        tile.translucent = build.translucent;
        tile.bytes = FreeMeshes.size(tile.opaque) + FreeMeshes.size(tile.translucent) + 256;
        tile.timeHash = r.timeHash;
        tile.yMax = r.yMax;
        tileBytes += tile.bytes;
        if (DevStress.ENABLED) {
            int chunks = FreeLod.tileChunks(r.level);
            DevStress.stepArea("on the 3D map (level " + r.level + ")", r.tx * chunks, r.tz * chunks, chunks);
        }
    }

    /** Quads of vertex arrays ({@link FreeMesher} or {@link FreeLod} vertices) on the card. */
    private int compile(int[] data, int from, int to, int ints, boolean textured) {
        return FreeMeshes.upload(data, from, to, ints, textured);
    }

    /** What one part's blocks drew, taken from the tessellator by texture (0: the block atlas). */
    private static final class Taken implements BlockModels.Sink {

        final LinkedHashMap<Integer, FreeMesher.Ints> byTexture = new LinkedHashMap<>();
        int current;
        boolean failed;

        /** Takes what the tessellator holds (nothing drawn), and starts it again. */
        void take(Tessellator tessellator) {
            FreeMesher.Ints target = byTexture.get(current);
            if (target == null) {
                target = new FreeMesher.Ints();
                byTexture.put(current, target);
            }
            if (!BlockModels.take(tessellator, target) && !failed) {
                failed = true;
                WayFarMap.LOG
                    .warn("3D map: the blocks drawn by the game's renderers can't be taken from the tessellator");
            }
        }

        @Override
        public void texture(Tessellator tessellator, int glTexture) {
            take(tessellator);
            current = glTexture;
        }
    }

    /** The chunk whose blocks for the game's renderers are being drawn, a few at a time (render thread). */
    private SpecialsJob specialsJob;

    /**
     * The blocks the game draws in its own ways, drawn by its renderers on the render thread: as many each frame as
     * its time allows, going on the next frame where it stopped (a chunk of thousands of them took whole seconds of
     * one frame).
     */
    private final class SpecialsJob {

        final Near near;
        final Build build;
        final FreeAccess own;
        final Taken[] taken = new Taken[SPECIAL_LISTS];
        final RenderBlocks renderBlocks;
        final int ox, oz;
        /** The part being drawn and the next of its blocks. */
        int list, next;
        boolean texturesLoaded;
        /** All its blocks drawn: their lists being made. */
        boolean drawn;

        SpecialsJob(Near near) {
            this.near = near;
            this.build = near.pending;
            // Read from the chunks the drawing was made from: nothing read from the store here.
            own = new FreeAccess(store, pipeline.inMemory, false);
            if (build.around3 != null) {
                for (int i = 0; i < 9; i++) {
                    own.preset(near.cx + i % 3 - 1, near.cz + i / 3 - 1, build.around3[i]);
                }
                build.around3 = null;
            }
            // Their tile entities from the game's world where it has the same blocks (see FreeAccess#live).
            net.minecraft.world.World game = Minecraft.getMinecraft().theWorld;
            own.live = game != null && game.provider.dimensionId == dimension ? game : null;
            renderBlocks = new RenderBlocks(own);
            ox = near.cx << 4;
            oz = near.cz << 4;
            for (int i = 0; i < SPECIAL_LISTS; i++) {
                taken[i] = new Taken();
            }
        }

        /** Still wanted: not dropped nor drawn again meanwhile. */
        boolean wanted() {
            return near.pending == build && nears.get(key(near.cx, near.cz)) == near;
        }

        /** Draws blocks until the deadline (one at least); true once all are. */
        boolean step(long deadline) {
            FreeAccess saved = access;
            access = own;
            int worldPass = RenderPass.world();
            Tessellator tessellator = Tessellator.instance;
            try {
                if (!texturesLoaded) {
                    texturesLoaded = true;
                    BlockModels.loadTextures(own.chunk(near.cx, near.cz));
                }
                ChunkBlocks recorded = own.chunk(near.cx, near.cz);
                boolean first = true;
                for (; list < SPECIAL_LISTS; list++, next = 0) {
                    int pass = list & 1;
                    boolean models = list < 2;
                    Taken into = taken[list];
                    RenderPass.setWorld(pass);
                    if (!TessGuard.drawing(tessellator)) {
                        tessellator.startDrawingQuads();
                    }
                    try {
                        for (; next < build.specials.length; next++) {
                            if (!first && System.nanoTime() > deadline) {
                                return false;
                            }
                            first = false;
                            drawSpecial(build.specials[next], pass, models, recorded, into, tessellator);
                        }
                    } finally {
                        into.take(tessellator);
                        discardAll(tessellator);
                        tessellator.setTranslation(0, 0, 0);
                    }
                }
                return true;
            } finally {
                RenderPass.setWorld(worldPass);
                access = saved;
            }
        }

        private void drawSpecial(int cell, int pass, boolean models, ChunkBlocks recorded, Taken into,
            Tessellator tessellator) {
            int x = ox + (cell & 15), z = oz + (cell >> 4 & 15), y = cell >> 8 & 255;
            boolean texturesOnly = (cell & FreeMesher.SPECIAL_TEXTURES_ONLY) != 0;
            Block block = own.getBlock(x, y, z);
            if (block == null || block == Blocks.air || hiddenKinds.contains(block)) {
                return;
            }
            // Drawn from its tile entity: the model the game made of it, if it was recorded.
            int model = recorded == null || y < recorded.yMin || y > recorded.yMax ? -1
                : recorded.model(ChunkBlocks.index(cell & 15, y, cell >> 4 & 15, recorded.yMin));
            if (model >= 0 != models) {
                return;
            }
            if (pass == 0) {
                seen(block, models, x, y, z);
            }
            if (!TessGuard.drawing(tessellator)) {
                tessellator.startDrawingQuads();
            }
            // As the chunk's drawing has it, whatever the block before left: a renderer that moved the translation
            // shifted every block after it (buildings floating where nothing is).
            tessellator.setTranslation(-ox, 0, -oz);
            if (model >= 0) {
                try {
                    BlockModels.draw(tessellator, recorded, model, pass, x, y, z, own, texturesOnly, into);
                } catch (RuntimeException e) {
                    // This block only: the chunk's others are still drawn.
                    WayFarMap.LOG.debug("Free 3D view: the model at {} {} {} failed", x, y, z, e);
                    ViewLog.once(
                        "model " + block,
                        "MODEL_FAILED",
                        ViewLog.block(
                            block,
                            own.getBlockMetadata(x, y, z)) + " at " + x + " " + y + " " + z + ": " + ViewLog.error(e));
                    // What it drew before failing is left out.
                    discardAll(tessellator);
                    tessellator.startDrawingQuads();
                }
                into.texture(tessellator, 0);
                return;
            }
            int brokenBefore = broken.size();
            drawWithMatrix(tessellator, block, x, y, z, pass);
            if (broken.size() != brokenBefore) {
                // Its renderer failed half way: what it drew is left out, the block drawn as a box instead.
                discardAll(tessellator);
                tessellator.startDrawingQuads();
                tessellator.setTranslation(-ox, 0, -oz);
                drawWithMatrix(tessellator, block, x, y, z, pass);
            }
            // Each block's own vertices taken at once: a renderer that draws the tessellator itself draws only its
            // own.
            into.take(tessellator);
        }

        private void drawWithMatrix(Tessellator tessellator, Block block, int x, int y, int z, int pass) {
            int start = TessGuard.start(tessellator);
            // Whatever the renderer does to the matrix (a scale or a move it doesn't undo) is undone after it.
            float[] before = ViewLog.on() ? modelview() : null;
            GL11.glPushMatrix();
            try {
                drawBlock(renderBlocks, tessellator, block, x, y, z, pass);
            } finally {
                if (before != null) {
                    float[] after = modelview();
                    if (!Arrays.equals(before, after)) {
                        ViewLog.once(
                            "matrix " + block,
                            "MATRIX",
                            ViewLog.block(block, own.getBlockMetadata(x, y, z)) + " at "
                                + x
                                + " "
                                + y
                                + " "
                                + z
                                + ": its renderer changed the matrix and left it so (undone)");
                    }
                }
                GL11.glPopMatrix();
            }
            if (TessGuard.drawing(tessellator)) {
                TessGuard.keepNear(tessellator, start, x - ox, y, z - oz);
            }
        }

        /** The lists made so far, per part: pairs of texture and list. */
        private final int[][] special = new int[SPECIAL_LISTS][];
        private int listsPart, listsGroup, listsFrom;
        private long listsBytes;
        /** See-through quads of the block atlas taken so far, to go with the chunk's own (sorted with them). */
        private FreeMesher.Ints seeThrough = new FreeMesher.Ints();

        /**
         * Hands what was drawn to the card as the chunk's own blocks are (vertex arrays in lists, by texture), a part
         * of it per call until the deadline; true once all is, and the chunk is shown. Not the tessellator recorded
         * into a list: with Angelica that showed nothing, or blocks where there are none.
         */
        boolean lists(long deadline) {
            boolean first = true;
            for (; listsPart < SPECIAL_LISTS; listsPart++, listsGroup = 0, listsFrom = 0) {
                List<Map.Entry<Integer, FreeMesher.Ints>> groups = new ArrayList<>(
                    taken[listsPart].byTexture.entrySet());
                for (; listsGroup < groups.size(); listsGroup++, listsFrom = 0) {
                    Map.Entry<Integer, FreeMesher.Ints> e = groups.get(listsGroup);
                    FreeMesher.Ints ints = e.getValue();
                    int count = ints.size - ints.size % (FreeMesher.INTS * 4);
                    if ((listsPart & 1) == 1 && e.getKey() == 0) {
                        // The see-through ones of the block atlas go with the chunk's own see-through faces, sorted
                        // with them: drawn after them in a mesh of their own, a patch of mods' glass covered the
                        // glass in front of it.
                        for (int k = 0; k < count; k++) {
                            seeThrough.add(ints.data[k]);
                        }
                        continue;
                    }
                    while (listsFrom < count) {
                        if (!first && System.nanoTime() > deadline) {
                            return false;
                        }
                        first = false;
                        int to = Math.min(count, listsFrom + SPECIAL_PART_INTS);
                        int list = compile(ints.data, listsFrom, to, FreeMesher.INTS, true);
                        listsBytes += FreeMeshes.size(list);
                        listsFrom = to;
                        if (list < 0) {
                            continue;
                        }
                        int[] pieces = special[listsPart] == null ? new int[0] : special[listsPart];
                        pieces = Arrays.copyOf(pieces, pieces.length + 2);
                        pieces[pieces.length - 2] = e.getKey();
                        pieces[pieces.length - 1] = list;
                        special[listsPart] = pieces;
                    }
                }
            }
            if (seeThrough.size > 0) {
                int[] own = build.keptTranslucent == null ? new int[0] : build.keptTranslucent;
                int[] all = Arrays.copyOf(own, own.length + seeThrough.size);
                System.arraycopy(seeThrough.data, 0, all, own.length, seeThrough.size);
                seeThrough = new FreeMesher.Ints();
                int mesh = compile(all, 0, all.length, FreeMesher.INTS, true);
                if (mesh >= 0) {
                    deleteList(build.translucent);
                    build.translucent = mesh;
                    build.keptTranslucent = all;
                }
            }
            int parts = 0;
            for (int i = 0; i < SPECIAL_LISTS; i++) {
                parts |= special[i] != null ? 1 << i : 0;
            }
            FreeView.this.finish(near, special, parts, listsBytes + 256);
            return true;
        }

        /** Its lists made so far, when it is dropped before shown. */
        void drop() {
            deleteSpecials(special);
        }
    }

    /** Ends the tessellator's drawing, nothing in it drawn. */
    private static void discardAll(Tessellator tessellator) {
        if (TessGuard.drawing(tessellator)) {
            BlockModels.end(tessellator);
        }
    }

    private final FloatBuffer modelviewRead = BufferUtils.createFloatBuffer(16);

    /** The modelview matrix as the GL state has it now (for the log: a renderer that moves it). */
    private float[] modelview() {
        modelviewRead.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelviewRead);
        float[] m = new float[16];
        modelviewRead.get(m);
        return m;
    }

    /** One block in one pass, as the world draws it, or as a plain box if its renderer can't. */
    private boolean drawBlock(RenderBlocks renderBlocks, Tessellator tessellator, Block block, int x, int y, int z,
        int pass) {
        boolean inPass;
        try {
            inPass = block.canRenderInPass(pass);
        } catch (RuntimeException e) {
            inPass = pass == 0;
        }
        if (!inPass) {
            return false;
        }
        if (!broken.contains(block)) {
            try {
                int type = block.getRenderType();
                if (type >= 0 && renderBlocks.renderBlockByRenderType(block, x, y, z)) {
                    return true;
                }
                // Nothing drawn: on purpose, or the block is drawn by its tile entity, which the map doesn't have.
                boolean byTileEntity = type == 22 || type < 0 || type > 41;
                boolean box = pass == 0 && byTileEntity
                    && FreeBlocks.makesTileEntity(block, access.getBlockMetadata(x, y, z));
                if (box) {
                    // Its tile entity there and drawing nothing of its own (a formed multiblock's hidden part, as
                    // Thaumcraft's alchemical furnace's, whose box hid the model): nothing, as the game draws it.
                    net.minecraft.tileentity.TileEntity te = access.getTileEntity(x, y, z);
                    if (te != null && !net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance
                        .hasSpecialRenderer(te)) {
                        box = false;
                    }
                }
                if (box) {
                    ViewLog.once(
                        "box " + block,
                        "AS_BOX",
                        ViewLog.block(block, access.getBlockMetadata(x, y, z)) + " at "
                            + x
                            + " "
                            + y
                            + " "
                            + z
                            + ": drawn by its tile entity, no model recorded (render type "
                            + type
                            + ")");
                }
                return box && drawBox(renderBlocks, tessellator, block, x, y, z);
            } catch (Throwable t) {
                broken.add(block);
                WayFarMap.LOG.debug("Free 3D view: {} is drawn as a box", block.getUnlocalizedName(), t);
                ViewLog.once(
                    "failed " + block,
                    "RENDERER_FAILED",
                    ViewLog.block(block, access.getBlockMetadata(x, y, z)) + " at "
                        + x
                        + " "
                        + y
                        + " "
                        + z
                        + ": "
                        + ViewLog.error(t)
                        + " (drawn as a box from now on)");
            }
        }
        return pass == 0 && drawBox(renderBlocks, tessellator, block, x, y, z);
    }

    /** Chests, machines and anything else drawn by its tile entity: a box of its bounds with its side textures. */
    private boolean drawBox(RenderBlocks renderBlocks, Tessellator tessellator, Block block, int x, int y, int z) {
        int meta = access.getBlockMetadata(x, y, z);
        renderBlocks.enableAO = false;
        try {
            block.setBlockBoundsBasedOnState(access, x, y, z);
            renderBlocks.setRenderBoundsFromBlock(block);
        } catch (Throwable t) {
            renderBlocks.setRenderBounds(0, 0, 0, 1, 1, 1);
        }
        boolean any = false;
        for (int side = 0; side < 6; side++) {
            int[] n = FreeMesher.NEXT[side];
            try {
                if (access.getBlock(x + n[0], y + n[1], z + n[2])
                    .isOpaqueCube()) {
                    continue;
                }
            } catch (Throwable ignored) {}
            IIcon icon;
            try {
                icon = block.getIcon(side, meta);
            } catch (Throwable t) {
                icon = null;
            }
            if (icon == null) {
                continue;
            }
            float shade = FreeMesher.SHADE[side];
            tessellator.setBrightness(access.getLightBrightnessForSkyBlocks(x + n[0], y + n[1], z + n[2], 0));
            tessellator.setColorOpaque_F(shade, shade, shade);
            switch (side) {
                case 0:
                    renderBlocks.renderFaceYNeg(block, x, y, z, icon);
                    break;
                case 1:
                    renderBlocks.renderFaceYPos(block, x, y, z, icon);
                    break;
                case 2:
                    renderBlocks.renderFaceZNeg(block, x, y, z, icon);
                    break;
                case 3:
                    renderBlocks.renderFaceZPos(block, x, y, z, icon);
                    break;
                case 4:
                    renderBlocks.renderFaceXNeg(block, x, y, z, icon);
                    break;
                default:
                    renderBlocks.renderFaceXPos(block, x, y, z, icon);
                    break;
            }
            any = true;
        }
        return any;
    }

    /** Frees the drawings not used for longest past the budgets (never those of the last frames). */
    private void evict() {
        if (nearBytes > NEAR_BYTES) {
            List<Near> all = new ArrayList<>(nears.values());
            all.sort((a, b) -> Integer.compare(a.lastFrame, b.lastFrame));
            for (Near near : all) {
                if (nearBytes <= NEAR_BYTES * 9 / 10 || near.lastFrame >= frame - 60) {
                    break;
                }
                nearBytes -= near.bytes;
                free(near);
                nears.remove(key(near.cx, near.cz));
            }
        }
        if (tileBytes > TILE_BYTES) {
            List<Tile> all = new ArrayList<>();
            for (int level = 1; level <= FreeLod.LEVELS; level++) {
                all.addAll(tiles[level].values());
            }
            all.sort((a, b) -> Integer.compare(a.lastFrame, b.lastFrame));
            for (Tile tile : all) {
                if (tileBytes <= TILE_BYTES * 9 / 10 || tile.lastFrame >= frame - 60) {
                    break;
                }
                tileBytes -= tile.bytes;
                free(tile);
                tiles[tile.level].remove(key(tile.tx, tile.tz));
            }
        }
    }

    // ---------------------------------------------------------------- the cut's lid

    private final Lid lid = new Lid();

    /**
     * The lid of the cut, made once per chunk and tile and never again for another height: the columns of each chunk
     * drawn block by block (and of one column per cube for each tile from afar) are kept on the card as their runs of
     * blocks, top first; the lid shader finds the run the cut passes through in each column. Moving the cut changes one
     * number, so it is at once at any height; the runs are kept while the map is shown, also without a cut, so turning
     * it on is at once too.
     */
    private final class Lid {

        /** The heads: per column of a slot, where its runs are (24 bits) and how many (8 bits). */
        private static final int HEADS = 2048;
        private static final int CHUNK_TEXELS = 16, TILE_TEXELS = 64;
        /** The runs: per run its top, bottom and material (16 bits); in blocks of a row's part. */
        private static final int RUNS_WIDTH = 2048, RUNS_HEIGHT = 4096, BLOCK = 512;
        private static final int BLOCKS = RUNS_WIDTH / BLOCK * RUNS_HEIGHT;
        /** The materials: per material 4 texels in a row: (u0, v0), (du, dv), average color and water, tint. */
        private static final int MATERIALS_WIDTH = 1024, MATERIALS_HEIGHT = 256;
        private static final int MAX_MATERIALS = MATERIALS_WIDTH / 4 * MATERIALS_HEIGHT;

        private int chunkHeads = -1, tileHeads = -1, runsTexture = -1, materials = -1;
        /** Palette index and tint to material. */
        private final Map<Long, Integer> materialIndex = new HashMap<>();
        private final Map<Long, Slot> chunkSlots = new HashMap<>(), tileSlots = new HashMap<>();
        private final ArrayDeque<Integer> freeChunk = new ArrayDeque<>(), freeTile = new ArrayDeque<>();
        private int nextChunk, nextTile;
        private final ArrayDeque<Integer> freeBlocks = new ArrayDeque<>();
        private int nextBlock;
        private final ByteBuffer heads = BufferUtils.createByteBuffer(TILE_TEXELS * TILE_TEXELS * 4);
        private final ByteBuffer runs = BufferUtils.createByteBuffer(BLOCK * 4);
        private final ByteBuffer material = BufferUtils.createByteBuffer(16);
        private ByteBuffer quads = BufferUtils.createByteBuffer(4096 * 80);
        /** Whether a slot the frame draws has no runs yet. */
        private boolean missing;
        /** Runs of the slot being made, before they go to the card. */
        private int[] staged = new int[4096];
        private int stagedCount;
        private final int[] columnAddress = new int[TILE_TEXELS * TILE_TEXELS];
        private final int[] columnCount = new int[TILE_TEXELS * TILE_TEXELS];
        private int[] blockList = new int[64];
        private int blockCount;

        private final class Slot {

            final int index;
            long time = Long.MIN_VALUE;
            int lastFrame;
            int[] blocks = new int[0];

            Slot(int index) {
                this.index = index;
            }
        }

        void clear() {
            chunkSlots.clear();
            tileSlots.clear();
            freeChunk.clear();
            freeTile.clear();
            freeBlocks.clear();
            nextChunk = 0;
            nextTile = 0;
            nextBlock = 0;
            materialIndex.clear();
        }

        private int texture(int width, int height) {
            int id = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
            GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                width,
                height,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
            return id;
        }

        private void textures() {
            if (chunkHeads >= 0) {
                return;
            }
            chunkHeads = texture(HEADS, HEADS);
            tileHeads = texture(HEADS, HEADS);
            runsTexture = texture(RUNS_WIDTH, RUNS_HEIGHT);
            materials = texture(MATERIALS_WIDTH, MATERIALS_HEIGHT);
        }

        /** The material of a run (its block's icon and the tint it has there), added to the table if new. */
        private int material(int paletteIndex, int tint565) {
            long k = (long) paletteIndex << 16 | tint565 & 0xFFFF;
            Integer known = materialIndex.get(k);
            if (known != null) {
                return known;
            }
            int index = materialIndex.size();
            if (index >= MAX_MATERIALS) {
                return 0;
            }
            materialIndex.put(k, index);
            int key = FreeColumns.Palette.key(paletteIndex);
            // A block drawn from its model: its model's color (its own icon may be anything).
            IIcon icon = key >>> 20 != 0 ? null : FreeBlocks.icon(key, 1);
            int tint = FreeBlocks.from565((short) tint565);
            boolean water = FreeBlocks.look(key) == FreeBlocks.LOOK_WATER;
            material.clear();
            if (icon == null) {
                material.putInt(0)
                    .putInt(0);
            } else {
                int u0 = word(icon.getMinU()), v0 = word(icon.getMinV());
                int du = word(icon.getMaxU() - icon.getMinU()), dv = word(icon.getMaxV() - icon.getMinV());
                material.put((byte) (u0 >> 8))
                    .put((byte) u0)
                    .put((byte) (v0 >> 8))
                    .put((byte) v0);
                material.put((byte) (du >> 8))
                    .put((byte) du)
                    .put((byte) (dv >> 8))
                    .put((byte) dv);
            }
            int average = icon == null ? FreeColumns.Palette.top(paletteIndex) : FreeBlocks.average(icon);
            material.put((byte) (average >> 16))
                .put((byte) (average >> 8))
                .put((byte) average)
                .put((byte) (water ? 255 : icon == null ? 128 : 0));
            material.put((byte) (tint >> 16))
                .put((byte) (tint >> 8))
                .put((byte) tint)
                .put((byte) 255);
            material.flip();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, materials);
            GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                (index % (MATERIALS_WIDTH / 4)) * 4,
                index / (MATERIALS_WIDTH / 4),
                4,
                1,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                material);
            return index;
        }

        private int word(float f) {
            return Math.max(0, Math.min(65535, Math.round(f * 65535)));
        }

        /**
         * Puts on the card the runs of what the frame draws that has none yet (or changed), nearest first, until the
         * deadline. Not tied to the height of the cut.
         */
        void update(Frame f, long deadline) {
            textures();
            missing = false;
            int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                boolean late = false;
                for (Near near : f.near) {
                    if (!chunk(near.cx, near.cz, late)) {
                        missing = true;
                    }
                    late = late || System.nanoTime() > deadline;
                }
                for (Tile tile : f.tiles) {
                    if (!tile(tile, late)) {
                        missing = true;
                    }
                    late = late || System.nanoTime() > deadline;
                }
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            }
        }

        boolean missing() {
            return missing;
        }

        private Slot slot(Map<Long, Slot> slots, ArrayDeque<Integer> free, long k, boolean tile) {
            Slot slot = slots.get(k);
            if (slot != null) {
                return slot;
            }
            int max = tile ? (HEADS / TILE_TEXELS) * (HEADS / TILE_TEXELS)
                : (HEADS / CHUNK_TEXELS) * (HEADS / CHUNK_TEXELS);
            Integer index = free.poll();
            if (index == null) {
                int next = tile ? nextTile : nextChunk;
                if (next < max) {
                    index = next;
                    if (tile) {
                        nextTile++;
                    } else {
                        nextChunk++;
                    }
                } else {
                    // Full: the slot not drawn for longest is taken.
                    Map.Entry<Long, Slot> oldest = null;
                    for (Map.Entry<Long, Slot> e : slots.entrySet()) {
                        if (oldest == null || e.getValue().lastFrame < oldest.getValue().lastFrame) {
                            oldest = e;
                        }
                    }
                    if (oldest == null || oldest.getValue().lastFrame >= frame - 1) {
                        return null;
                    }
                    slots.remove(oldest.getKey());
                    release(oldest.getValue());
                    index = oldest.getValue().index;
                }
            }
            slot = new Slot(index);
            slots.put(k, slot);
            return slot;
        }

        private void release(Slot slot) {
            for (int b : slot.blocks) {
                freeBlocks.add(b);
            }
            slot.blocks = new int[0];
            slot.time = Long.MIN_VALUE;
        }

        /** Whether the chunk's runs are on the card as they are now (made now when {@code late} is false). */
        private boolean chunk(int cx, int cz, boolean late) {
            long k = key(cx, cz);
            long time = time(cx, cz);
            Slot slot = chunkSlots.get(k);
            if (slot != null) {
                slot.lastFrame = frame;
                if (slot.time == time) {
                    return true;
                }
            }
            FreeColumns c = pipeline.columns.get(k);
            if (c == null || c.time != time) {
                askColumns(cx, cz);
                return slot != null && slot.time != Long.MIN_VALUE;
            }
            if (late) {
                return slot != null && slot.time != Long.MIN_VALUE;
            }
            slot = slot(chunkSlots, freeChunk, k, false);
            if (slot == null) {
                return false;
            }
            slot.lastFrame = frame;
            stagedCount = 0;
            for (int column = 0; column < 256; column++) {
                stage(c, column, column, true);
            }
            return store(slot, CHUNK_TEXELS, chunkHeads, time);
        }

        private boolean tile(Tile tile, boolean late) {
            long k = key(tile.tx, tile.tz) * 8 + tile.level;
            Slot slot = tileSlots.get(k);
            if (slot != null) {
                slot.lastFrame = frame;
                if (slot.time == tile.timeHash) {
                    return true;
                }
            }
            if (late) {
                return false;
            }
            int chunks = FreeLod.tileChunks(tile.level), v = FreeLod.cube(tile.level);
            // All the tile's chunks' columns first: a tile is made whole or not at all.
            FreeColumns[] all = new FreeColumns[chunks * chunks];
            boolean complete = true;
            for (int j = 0; j < chunks; j++) {
                for (int i = 0; i < chunks; i++) {
                    int cx = tile.tx * chunks + i, cz = tile.tz * chunks + j;
                    long time = time(cx, cz);
                    if (time == 0) {
                        continue;
                    }
                    FreeColumns c = pipeline.columns.get(key(cx, cz));
                    if (c == null || c.time != time) {
                        // Not made yet, or made from an older copy of the chunk: a tile of it would show blocks that
                        // are no longer there (and be kept as if up to date).
                        askColumns(cx, cz);
                        complete = false;
                    }
                    all[j * chunks + i] = c;
                }
            }
            if (!complete) {
                return false;
            }
            slot = slot(tileSlots, freeTile, k, true);
            if (slot == null) {
                return false;
            }
            slot.lastFrame = frame;
            stagedCount = 0;
            int half = Math.min(8, v / 2);
            for (int z = 0; z < FreeLod.TILE_CUBES; z++) {
                int bz = z * v + half;
                for (int x = 0; x < FreeLod.TILE_CUBES; x++) {
                    int bx = x * v + half;
                    FreeColumns c = all[(bz >> 4) * chunks + (bx >> 4)];
                    stage(c, c == null ? -1 : (bz & 15) * 16 + (bx & 15), z * FreeLod.TILE_CUBES + x, v == 1);
                }
            }
            return store(slot, TILE_TEXELS, tileHeads, tile.timeHash);
        }

        /** Adds a column's runs (at most 255, top first) to the slot being made. */
        private void stage(FreeColumns c, int column, int at, boolean whole) {
            int from = column < 0 ? 0 : c.start[column], to = column < 0 ? 0 : c.start[column + 1];
            int count = Math.min(255, to - from);
            columnAddress[at] = stagedCount;
            columnCount[at] = count;
            if (staged.length < stagedCount + count) {
                staged = java.util.Arrays.copyOf(staged, Math.max(staged.length * 2, stagedCount + count));
            }
            if (count > 0 && c.lid == null && !whole) {
                // One column of a chunk for a cube from afar: its runs as they are, the chunk's others never needed.
                for (int r = from; r < from + count; r++) {
                    int run = c.runs[r];
                    int m = material(FreeColumns.index(run), c.tints[r]);
                    staged[stagedCount++] = FreeColumns.top(run) | FreeColumns.bottom(run) << 8 | m << 16;
                }
                return;
            }
            if (count > 0 && c.lid == null) {
                int[] lid = new int[c.runs.length];
                for (int r = 0; r < lid.length; r++) {
                    int run = c.runs[r];
                    int m = material(FreeColumns.index(run), c.tints[r]);
                    lid[r] = FreeColumns.top(run) | FreeColumns.bottom(run) << 8 | m << 16;
                }
                c.lid = lid;
            }
            if (count > 0) {
                System.arraycopy(c.lid, from, staged, stagedCount, count);
                stagedCount += count;
            }
        }

        /**
         * Sends the staged runs to the card, in blocks of the runs texture (a column never split between two), and
         * the slot's heads pointing at them. False when the card's runs are full of what the frame draws.
         */
        private boolean store(Slot slot, int texels, int headsTexture, long time) {
            int columns = texels * texels;
            // Blocks: a new one where the next column doesn't fit in what is left of the current.
            blockCount = 0;
            int used = BLOCK;
            int[] where = columnAddress;
            for (int i = 0; i < columns; i++) {
                int count = columnCount[i];
                if (count == 0) {
                    continue;
                }
                if (used + count > BLOCK) {
                    if (blockCount == blockList.length) {
                        blockList = java.util.Arrays.copyOf(blockList, blockCount * 2);
                    }
                    blockList[blockCount++] = -1;
                    used = 0;
                }
                used += count;
            }
            // The blocks the slot had are given back first.
            release(slot);
            int[] blocks = new int[blockCount];
            for (int b = 0; b < blockCount; b++) {
                Integer free = freeBlocks.poll();
                int block = free != null ? free : nextBlock < BLOCKS ? nextBlock++ : -1;
                if (block < 0) {
                    block = evictBlock();
                }
                if (block < 0) {
                    for (int i = 0; i < b; i++) {
                        freeBlocks.add(blocks[i]);
                    }
                    return false;
                }
                blocks[b] = block;
            }
            slot.blocks = blocks;
            // Copies each column to its block, and points its head at it.
            heads.clear();
            int b = -1;
            used = BLOCK;
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, runsTexture);
            runs.clear();
            for (int i = 0; i < columns; i++) {
                int count = columnCount[i];
                if (count == 0) {
                    heads.putInt(0);
                    continue;
                }
                if (used + count > BLOCK) {
                    if (b >= 0) {
                        sendRuns(blocks[b]);
                    }
                    b++;
                    used = 0;
                    runs.clear();
                }
                int block = blocks[b];
                int address = (block / (RUNS_WIDTH / BLOCK)) * RUNS_WIDTH + (block % (RUNS_WIDTH / BLOCK)) * BLOCK
                    + used;
                heads.put((byte) (address >> 16))
                    .put((byte) (address >> 8))
                    .put((byte) address)
                    .put((byte) count);
                int from = where[i];
                for (int r = from; r < from + count; r++) {
                    int run = staged[r];
                    runs.put((byte) run)
                        .put((byte) (run >> 8))
                        .put((byte) (run >> 16))
                        .put((byte) (run >> 24));
                }
                used += count;
            }
            if (b >= 0) {
                sendRuns(blocks[b]);
            }
            heads.flip();
            int perRow = HEADS / texels;
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, headsTexture);
            GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                (slot.index % perRow) * texels,
                (slot.index / perRow) * texels,
                texels,
                texels,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                heads);
            slot.time = time;
            return true;
        }

        private void sendRuns(int block) {
            int length = runs.position() / 4;
            runs.flip();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, runsTexture);
            GL11.glTexSubImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                (block % (RUNS_WIDTH / BLOCK)) * BLOCK,
                block / (RUNS_WIDTH / BLOCK),
                length,
                1,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                runs);
            runs.clear();
        }

        /** A block of runs freed from the slots not drawn for longest; -1 when all are drawn now. */
        private int evictBlock() {
            Map<Long, Slot> from = null;
            Map.Entry<Long, Slot> oldest = null;
            for (Map<Long, Slot> slots : java.util.Arrays.asList(chunkSlots, tileSlots)) {
                for (Map.Entry<Long, Slot> e : slots.entrySet()) {
                    Slot s = e.getValue();
                    if (s.blocks.length > 0 && (oldest == null || s.lastFrame < oldest.getValue().lastFrame)) {
                        oldest = e;
                        from = slots;
                    }
                }
            }
            if (oldest == null || oldest.getValue().lastFrame >= frame - 1) {
                return -1;
            }
            Slot s = oldest.getValue();
            from.remove(oldest.getKey());
            (from == chunkSlots ? freeChunk : freeTile).add(s.index);
            release(s);
            return freeBlocks.isEmpty() ? -1 : freeBlocks.poll();
        }

        private final Set<Long> asked = new HashSet<>();

        private void askColumns(int cx, int cz) {
            if (asked.size() < 4096) {
                asked.add(key(cx, cz));
            }
        }

        /** Asks for the columns the lid misses, with the frame's plan. */
        void plan(List<long[]> wanted) {
            for (long k : asked) {
                wanted.add(new long[] { JOB_COLUMNS, 0, (int) (k >> 32), (int) k, 500 });
            }
            asked.clear();
        }

        /** Draws the lid of what the frame draws: {@code pass} 0 the solid blocks, 1 the water. */
        void draw(Frame f, double centerX, double centerZ, int pass) {
            if (chunkHeads < 0) {
                return;
            }
            GL20.glUseProgram(FreeShaders.lid);
            FreeMeshes.terrain(-1);
            GL20.glUniform1i(FreeShaders.lAtlas, 0);
            GL20.glUniform1i(FreeShaders.lHeads, 2);
            GL20.glUniform1i(FreeShaders.lRuns, 3);
            GL20.glUniform1i(FreeShaders.lMaterials, 4);
            GL20.glUniform1f(FreeShaders.lHeadsSize, HEADS);
            GL20.glUniform2f(FreeShaders.lRunsSize, RUNS_WIDTH, RUNS_HEIGHT);
            GL20.glUniform2f(FreeShaders.lMaterialsSize, MATERIALS_WIDTH, MATERIALS_HEIGHT);
            GL20.glUniform1f(FreeShaders.lPass, pass);
            GL20.glUniform1f(FreeShaders.lLayer, cut - 1);
            GL20.glUniform1f(FreeShaders.lLight, GameLight.of(CUT_LIGHT, 0, GameLight.gamma()));
            float y = (float) (cut - 0.005 - IsoProjection.REFERENCE_Y);
            GL13.glActiveTexture(GL13.GL_TEXTURE3);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, runsTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, materials);
            // Chunks drawn block by block.
            if (!f.near.isEmpty()) {
                heads(chunkHeads);
                GL20.glUniform1f(FreeShaders.lTextured, 1f);
                quads.clear();
                int count = 0;
                for (Near near : f.near) {
                    Slot slot = chunkSlots.get(key(near.cx, near.cz));
                    if (slot == null || slot.time == Long.MIN_VALUE) {
                        continue;
                    }
                    count += quad((near.cx << 4) - centerX, (near.cz << 4) - centerZ, 16, y, slot.index, CHUNK_TEXELS);
                }
                flush(count);
            }
            if (!f.tiles.isEmpty()) {
                heads(tileHeads);
                GL20.glUniform1f(FreeShaders.lTextured, 0f);
                quads.clear();
                int count = 0;
                for (Tile tile : f.tiles) {
                    Slot slot = tileSlots.get(key(tile.tx, tile.tz) * 8 + tile.level);
                    if (slot == null || slot.time != tile.timeHash) {
                        continue;
                    }
                    int size = FreeLod.tileChunks(tile.level) * 16;
                    count += quad(
                        (double) tile.tx * size - centerX,
                        (double) tile.tz * size - centerZ,
                        size,
                        y,
                        slot.index,
                        TILE_TEXELS);
                }
                flush(count);
            }
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }

        private void heads(int texture) {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }

        private int quad(double x, double z, double size, float y, int index, int texelsPerSide) {
            if (quads.remaining() < 80) {
                ByteBuffer bigger = BufferUtils.createByteBuffer(quads.capacity() * 2);
                quads.flip();
                bigger.put(quads);
                quads = bigger;
            }
            int perRow = HEADS / texelsPerSide;
            // A hair inside the slot, so its edge never reads the next slot's column.
            float inset = 1 / 512f;
            float sx = (index % perRow) * texelsPerSide + inset, sy = (index / perRow) * texelsPerSide + inset;
            // And a hair over its neighbors, so no crack of what is under shows between two.
            double over = 0.02;
            float x0 = (float) (x - over), z0 = (float) (z - over), x1 = (float) (x + size + over),
                z1 = (float) (z + size + over);
            float s1 = sx + texelsPerSide - 2 * inset, t1 = sy + texelsPerSide - 2 * inset;
            vertex(x0, y, z0, sx, sy);
            vertex(x1, y, z0, s1, sy);
            vertex(x1, y, z1, s1, t1);
            vertex(x0, y, z1, sx, t1);
            return 1;
        }

        private void vertex(float x, float y, float z, float s, float t) {
            quads.putFloat(x)
                .putFloat(y)
                .putFloat(z)
                .putFloat(s)
                .putFloat(t);
        }

        private void flush(int count) {
            if (count == 0) {
                return;
            }
            quads.flip();
            if (GLContext.getCapabilities().OpenGL15) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            }
            GL11.glVertexPointer(3, GL11.GL_FLOAT, 20, from(quads, 0));
            GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 20, from(quads, 12));
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, count * 4);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            quads.clear();
        }
    }

    // ---------------------------------------------------------------- set-up

    private void setUp(Minecraft mc) {
        // The light map: the light kept with each block, as the game shows it by day, never quite black.
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glLoadIdentity();
        float unit = 1f / 256f;
        GL11.glScalef(unit, unit, unit);
        GL11.glTranslatef(8f, 8f, 8f);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightmap());
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240f, 240f);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        mc.getTextureManager()
            .bindTexture(TextureMap.locationBlocksTexture);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glClearDepth(1.0);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glDisable(GL11.GL_BLEND);
    }

    /** The brightness setting the lightmap was made for: made again when the player changes it. */
    private float lightmapGamma = Float.NaN;
    /** Whether the lightmap is the one at night. */
    private boolean lightmapNight;
    /** At night the sky gives this much less light, as in the game; moonlight and torch light are tinted. */
    private static final int NIGHT_SKY_DROP = 11;
    private static final float[] MOON = { 0.82f, 0.94f, 1.47f }, WARM = { 1.05f, 0.88f, 0.62f };

    /**
     * The game's lightmap ({@link GameLight#of}): by day grey, sky light down, block light across; at night
     * (pictures of the map at night) the sky's light lower and bluish, torches' warm.
     */
    private int lightmap() {
        float gamma = GameLight.gamma();
        if (lightmap >= 0 && gamma == lightmapGamma && night == lightmapNight) {
            return lightmap;
        }
        if (lightmap < 0) {
            lightmap = GL11.glGenTextures();
        }
        lightmapGamma = gamma;
        lightmapNight = night;
        ByteBuffer pixels = BufferUtils.createByteBuffer(16 * 16 * 4);
        for (int sky = 0; sky < 16; sky++) {
            for (int block = 0; block < 16; block++) {
                if (night) {
                    int dim = Math.max(0, sky - NIGHT_SKY_DROP);
                    float base = GameLight.of(dim, 0, gamma), lit = GameLight.of(dim, block, gamma);
                    for (int c = 0; c < 3; c++) {
                        float v = base * MOON[c] + (lit - base) * WARM[c];
                        pixels.put((byte) Math.max(0, Math.min(255, Math.round(v * 255))));
                    }
                    pixels.put((byte) 255);
                    continue;
                }
                float b = GameLight.of(sky, block, gamma);
                int v = Math.min(255, Math.round(b * 255));
                pixels.put((byte) v)
                    .put((byte) v)
                    .put((byte) v)
                    .put((byte) 255);
            }
        }
        pixels.flip();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightmap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 16, 16, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        return lightmap;
    }

    /**
     * World offsets from the middle point to the screen: right by u, down by v (as {@link IsoProjection}), and the
     * depth nearer to the viewer the higher, scaled to fit the GUI's depth range (a thousand either way).
     */
    private void loadView(IsoProjection p, double scale, double reach) {
        double depth = depthPerBlock(reach);
        float s = (float) scale;
        matrix.clear();
        matrix.put(
            new float[] { //
                s * (float) p.rightX, s * (float) (p.towardX * p.sinE), (float) (depth * p.towardX * p.cosE), 0f, //
                0f, -s * (float) p.cosE, (float) (depth * p.sinE), 0f, //
                s * (float) p.rightZ, s * (float) (p.towardZ * p.sinE), (float) (depth * p.towardZ * p.cosE), 0f, //
                0f, 0f, 0f, 1f });
        matrix.flip();
        GL11.glMultMatrix(matrix);
    }

    private static double depthPerBlock(double reach) {
        return 900.0 / (reach + 256 + 160);
    }

    /** Whether the last frame drew the map, so {@link #depthAt} and {@link #depthPerPixel} hold. */
    public boolean hasDepth() {
        return depthView != null;
    }

    /** The GUI depth the last frame gave a world point (higher is nearer to the viewer). */
    public double depthAt(double x, double y, double z) {
        IsoProjection p = depthView;
        return depthPerBlock * (p.towardX * p.cosE * (x - depthCenterX) + p.sinE * (y - IsoProjection.REFERENCE_Y)
            + p.towardZ * p.cosE * (z - depthCenterZ));
    }

    /** GUI depth per GUI pixel of the last frame's scale: what a model drawn in pixels is squeezed by in depth. */
    public double depthPerPixel() {
        return depthPerBlock / depthScale;
    }

    /** The cut of the last frame: blocks from this height up are not drawn ({@link #NO_CUT}: none). */
    public int cut() {
        return cut;
    }

    // ---------------------------------------------------------------- layers (finding what draws a wrong thing)

    /** Up close: blocks and their models; see-through blocks; what the game's renderers draw. From afar: tiles. */
    public static final int LAYER_BLOCKS = 1, LAYER_SEE_THROUGH = 2, LAYER_GAME = 4, LAYER_FAR = 8, LAYER_MODELS = 16;
    private static int hiddenLayers;
    /** The lists of a chunk's blocks drawn their own way: recorded models (2 passes), the game's renderers (2). */
    private static final int SPECIAL_LISTS = 4;
    /** The kinds of blocks drawn their own way so far, in the order first met (to hide one kind after another). */
    private static final java.util.List<Block> seenKinds = new java.util.ArrayList<>();
    private static final java.util.Set<Block> seenSet = new java.util.HashSet<>();
    /** The kinds of block left out up close (keys 6 and 7), empty for none. */
    private static final java.util.Set<Block> hiddenKinds = new java.util.HashSet<>();
    /** The search for the kind that draws a wrong thing: the kinds still suspected, [searchFrom, searchTo). */
    private static java.util.List<Block> searched;
    private static int searchFrom, searchTo;

    private static void seen(Block block, boolean model, int x, int y, int z) {
        if (seenSet.add(block)) {
            seenKinds.add(block);
            ViewLog.log(
                "KIND",
                "#" + seenKinds.size()
                    + " "
                    + ViewLog.block(block, 0)
                    + " drawn "
                    + (model ? "from its recorded model" : "by the game's renderer")
                    + ", first at "
                    + x
                    + " "
                    + y
                    + " "
                    + z);
        }
    }

    /**
     * Finds the kind of block drawn its own way that draws a wrong thing, by halves: the first half of the suspected
     * kinds is left out up close, everything drawn again; {@code gone} says whether the wrong thing went away with
     * them (else it is in the other half). Starts a search if none is going on. Returns what to tell the player.
     */
    public String searchKinds(boolean gone) {
        if (searched == null) {
            searched = new java.util.ArrayList<>(seenKinds);
            searchFrom = 0;
            searchTo = searched.size();
        } else {
            int middle = (searchFrom + searchTo + 1) / 2;
            if (gone) {
                searchTo = middle;
            } else {
                searchFrom = middle;
            }
        }
        hiddenKinds.clear();
        String say;
        if (searchTo - searchFrom <= 1) {
            String found = searchFrom < searched.size() ? ViewLog.block(searched.get(searchFrom), 0) : "none";
            say = "found: " + found + " (all shown again)";
            ViewLog.log("LAYERS", "the kind drawing the wrong thing: " + found);
            searched = null;
        } else {
            int middle = (searchFrom + searchTo + 1) / 2;
            hiddenKinds.addAll(searched.subList(searchFrom, middle));
            say = "left out " + (middle - searchFrom)
                + " kinds of "
                + (searchTo - searchFrom)
                + " suspected: 6 if the wrong thing is gone, 7 if not";
            StringBuilder names = new StringBuilder();
            for (Block block : searched.subList(searchFrom, middle)) {
                names.append(' ')
                    .append(ViewLog.block(block, 0));
            }
            ViewLog.log("LAYERS", "left out now:" + names);
        }
        reset();
        return say;
    }

    private static boolean shown(int layer) {
        return (hiddenLayers & layer) == 0;
    }

    /** Hides or shows a layer of the drawing (only while the 3D view log is on); returns whether it is shown now. */
    public static boolean toggleLayer(int layer) {
        hiddenLayers ^= layer;
        ViewLog.log(
            "LAYERS",
            "hidden now: " + (hiddenLayers == 0 ? "none"
                : ((hiddenLayers & LAYER_BLOCKS) != 0 ? "1 blocks and models " : "")
                    + ((hiddenLayers & LAYER_SEE_THROUGH) != 0 ? "2 see-through " : "")
                    + ((hiddenLayers & LAYER_GAME) != 0 ? "3 the game's renderers " : "")
                    + ((hiddenLayers & LAYER_FAR) != 0 ? "4 from afar " : "")
                    + ((hiddenLayers & LAYER_MODELS) != 0 ? "5 recorded models" : "")));
        return shown(layer);
    }

    /** All layers shown again (the log turned off, the map closed). */
    public static void showAllLayers() {
        hiddenLayers = 0;
        searched = null;
        if (!hiddenKinds.isEmpty()) {
            hiddenKinds.clear();
            INSTANCE.reset();
        }
    }

    // ---------------------------------------------------------------- the mouse

    /**
     * The drawn block seen at a screen point (relative to the middle, GUI pixels): {x, y, z, side} as
     * {@link IsoMap#pick}, or null. Blocks above the cut are not there.
     */
    public int[] pick(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, double offsetX,
        double offsetY) {
        if (dimensionId != dimension || access == null) {
            return null;
        }
        double u = p.u(centerX, centerZ) + offsetX / scale;
        double v = p.v(centerX, IsoProjection.REFERENCE_Y, centerZ) + offsetY / scale;
        double y0 = cut == NO_CUT ? 256 : Math.min(256, cut);
        double[] start = p.unproject(u, v, y0);
        double x = start[0], y = y0 - 1e-6, z = start[1];
        double dx = p.rayX, dy = p.rayY, dz = p.rayZ;
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        int stepX = dx > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        double tx = Math.abs(dx) < 1e-9 ? Double.MAX_VALUE : (dx > 0 ? bx + 1 - x : x - bx) / Math.abs(dx);
        double ty = (y - by) / -dy;
        double tz = Math.abs(dz) < 1e-9 ? Double.MAX_VALUE : (dz > 0 ? bz + 1 - z : z - bz) / Math.abs(dz);
        double sx = Math.abs(dx) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(dx);
        double sy = 1 / -dy;
        double sz = Math.abs(dz) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(dz);
        int side = 1;
        access.limit(64);
        for (int i = 0; i < 8000 && by >= 0; i++) {
            if (by <= 255 && store.timeIfKnown(bx >> 4, bz >> 4) > 0) {
                int cell = access.cell(bx, by, bz);
                if (cell == FreeAccess.BELOW) {
                    return new int[] { bx, by, bz, side };
                }
                if (ChunkBlocks.blockId(cell) != 0) {
                    Block block = Block.getBlockById(ChunkBlocks.blockId(cell));
                    if (block != null && block != Blocks.air) {
                        return new int[] { bx, by, bz, side };
                    }
                }
            }
            if (tx <= ty && tx <= tz) {
                bx += stepX;
                tx += sx;
                side = stepX > 0 ? 4 : 5;
            } else if (ty <= tz) {
                by--;
                ty += sy;
                side = 1;
            } else {
                bz += stepZ;
                tz += sz;
                side = stepZ > 0 ? 2 : 3;
            }
        }
        return null;
    }

    /**
     * Writes to the 3D view log all about the block at (x, y, z) as the map has it and as the world has it now: the
     * recorded block, how it is drawn (cube, model, the game's renderer), when its chunk was recorded, the block in the
     * world there, the chunk's recorded blocks that differ from the world's, and the models around it that reach past
     * their block. For finding blocks on the map that aren't in the world, or that are see-through.
     */
    /**
     * The quads of the recorded model at (x, y, z), one a line: the pass, the sprite, the four corners in 1/256 of a
     * block from the block's corner (x y z) and the side it lies on (-1: inside the block). For seeing what another mod
     * put into a model (MyCTMLib's quarters of a casing, an overlay over them) without its jar.
     */
    private static void logQuads(ChunkBlocks blocks, int x, int y, int z) {
        if (y < blocks.yMin || y > blocks.yMax) {
            return;
        }
        int model = blocks.model(ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin));
        if (model < 0) {
            return;
        }
        int[] data = blocks.modelData;
        int from = blocks.quadsFrom(model), to = blocks.quadsTo(model);
        StringBuilder r = new StringBuilder("  model quads ").append((to - from) / BlockModels.QUAD);
        int shown = 0;
        for (int q = from; q + BlockModels.QUAD <= to && shown < 200; q += BlockModels.QUAD, shown++) {
            int head = data[q], index = head & 0xFFFFFF;
            r.append("\n    #")
                .append(shown)
                .append(" pass ")
                .append(head >>> 24)
                .append(' ')
                .append(index < blocks.modelSprites.length ? blocks.modelSprites[index] : "?" + index)
                .append(" side ")
                .append(BlockModels.sideOf(data, q))
                .append(':');
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                r.append(' ')
                    .append((short) (data[b] >> 16))
                    .append(',')
                    .append((short) data[b])
                    .append(',')
                    .append((short) (data[b + 1] >> 16));
            }
        }
        ViewLog.log("PICK", r.toString());
    }

    public void inspect(int dimensionId, int x, int y, int z) {
        if (dimensionId != dimension || access == null || store == null) {
            ViewLog.log("PICK", x + " " + y + " " + z + ": not the dimension shown");
            return;
        }
        StringBuilder r = new StringBuilder();
        int cx = x >> 4, cz = z >> 4;
        long time = store.time(cx, cz);
        r.append(x)
            .append(' ')
            .append(y)
            .append(' ')
            .append(z)
            .append(" chunk ")
            .append(cx)
            .append(',')
            .append(cz)
            .append(": recorded ")
            .append(time <= 0 ? "never (" + time + ")" : (System.currentTimeMillis() - time) / 1000 + " s ago");
        access.forget();
        ChunkBlocks blocks = access.chunk(cx, cz);
        net.minecraft.world.World world = Minecraft.getMinecraft().theWorld;
        // The client's chunk provider says every chunk exists (an empty one where it has none).
        boolean loaded = world != null && world.provider.dimensionId == dimensionId
            && !(world.getChunkFromChunkCoords(cx, cz) instanceof net.minecraft.world.chunk.EmptyChunk)
            && world.getChunkFromChunkCoords(cx, cz).isChunkLoaded;
        r.append(loaded ? ", loaded in the game" : ", not loaded in the game");
        Near near = nears.get(key(cx, cz));
        r.append(
            near == null ? "; not drawn block by block now"
                : "; drawn block by block from the copy of "
                    + (near.time == time ? "now" : "another time (" + near.time + ")")
                    + (near.pending != null ? ", a newer drawing being made" : ""));
        if (blocks == null) {
            r.append("; no recorded blocks");
            ViewLog.log("PICK", r.toString());
            return;
        }
        r.append("; yMin ")
            .append(blocks.yMin)
            .append(" yMax ")
            .append(blocks.yMax)
            .append(", models ")
            .append(blocks.modelCells.length)
            .append(blocks.modelsPending ? " (more to make)" : "");
        ViewLog.log("PICK", r.toString());
        for (int dy = 1; dy >= -1; dy--) {
            describe(blocks, world, loaded, x, y + dy, z, dy == 0 ? "  here" : dy > 0 ? "  above" : "  below");
        }
        logQuads(blocks, x, y, z);
        if (loaded) {
            // The recorded blocks of the chunk the world doesn't have there (or has others).
            net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            int differ = 0;
            StringBuilder list = new StringBuilder();
            for (int by = Math.max(0, blocks.yMin); by <= Math.min(255, blocks.yMax); by++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int cell = blocks.cell(lx, by, lz);
                        int id = ChunkBlocks.blockId(cell);
                        Block real = chunk.getBlock(lx, by, lz);
                        int realId = Block.getIdFromBlock(real);
                        if (id == realId
                            || (id == 0 && real.getMaterial() == net.minecraft.block.material.Material.air)) {
                            continue;
                        }
                        differ++;
                        if (differ <= 40) {
                            list.append("\n    ")
                                .append((cx << 4) + lx)
                                .append(' ')
                                .append(by)
                                .append(' ')
                                .append((cz << 4) + lz)
                                .append(" map ")
                                .append(id == 0 ? "air" : ViewLog.block(id | ChunkBlocks.meta(cell) << 16))
                                .append(", game ")
                                .append(ViewLog.block(real, chunk.getBlockMetadata(lx, by, lz)));
                        }
                    }
                }
            }
            ViewLog
                .log("PICK", "  the chunk: " + differ + " blocks recorded otherwise than the game has them now" + list);
        }
        // The column as drawn from afar (and in the cut's lid): its runs of blocks, from the top down.
        FreeColumns columns = pipeline == null ? null : pipeline.columns.get(key(cx, cz));
        if (columns == null) {
            ViewLog.log("PICK", "  from afar: the chunk's columns not made");
        } else {
            int column = (z & 15) * 16 + (x & 15);
            StringBuilder runs = new StringBuilder("  from afar (columns of the copy ")
                .append(columns.time == time ? "now" : "of another time " + columns.time)
                .append("):");
            for (int at = columns.start[column]; at < columns.start[column + 1]; at++) {
                int run = columns.runs[at];
                int runKey = FreeColumns.Palette.key(FreeColumns.index(run));
                runs.append(' ')
                    .append(FreeColumns.top(run))
                    .append("..")
                    .append(FreeColumns.bottom(run))
                    .append(' ')
                    .append(ViewLog.block(runKey))
                    .append(runKey >>> 20 != 0 ? " (model)" : "")
                    .append(
                        String.format(
                            " #%06x/#%06x",
                            FreeColumns.Palette.top(FreeColumns.index(run)) & 0xFFFFFF,
                            FreeColumns.Palette.side(FreeColumns.index(run)) & 0xFFFFFF))
                    .append(';');
            }
            ViewLog.log("PICK", runs.toString());
        }
        // Models around that reach out of their block: they draw into the blocks next to them.
        StringBuilder reach = new StringBuilder();
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                ChunkBlocks b = access.chunk((x + dx) >> 4, (z + dz) >> 4);
                if (b == null || b.modelCells.length == 0) {
                    continue;
                }
                for (int dy = -3; dy <= 3; dy++) {
                    int by = y + dy;
                    if (by < b.yMin || by > b.yMax) {
                        continue;
                    }
                    int index = ChunkBlocks.index((x + dx) & 15, by, (z + dz) & 15, b.yMin);
                    int model = b.model(index);
                    if (model < 0) {
                        continue;
                    }
                    float[] box = modelBox(b, model);
                    if (box[0] < -0.5f || box[1] < -0.5f
                        || box[2] < -0.5f
                        || box[3] > 1.5f
                        || box[4] > 1.5f
                        || box[5] > 1.5f) {
                        reach.append("\n    ")
                            .append(x + dx)
                            .append(' ')
                            .append(by)
                            .append(' ')
                            .append(z + dz)
                            .append(' ')
                            .append(ViewLog.block(FreeBlocks.key(b.cells[index])))
                            .append(" model from ")
                            .append(
                                String.format(
                                    "%.2f %.2f %.2f to %.2f %.2f %.2f",
                                    box[0],
                                    box[1],
                                    box[2],
                                    box[3],
                                    box[4],
                                    box[5]));
                    }
                }
            }
        }
        if (reach.length() > 0) {
            ViewLog.log("PICK", "  models around reaching out of their block:" + reach);
        }
    }

    private void describe(ChunkBlocks blocks, net.minecraft.world.World world, boolean loaded, int x, int y, int z,
        String what) {
        StringBuilder r = new StringBuilder(what).append(' ')
            .append(y)
            .append(": ");
        if (y < blocks.yMin || y > blocks.yMax) {
            r.append(y < blocks.yMin ? "below the copy (drawn as its filler)" : "above the copy (air)");
        } else {
            int index = ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin);
            int cell = blocks.cells[index];
            int id = ChunkBlocks.blockId(cell);
            if (id == 0) {
                r.append("map air");
            } else {
                int key = FreeBlocks.key(cell);
                int draw = FreeBlocks.draw(key);
                r.append("map ")
                    .append(ViewLog.block(key))
                    .append(" drawn ")
                    .append(
                        draw == FreeBlocks.DRAW_CUBE ? "as a cube"
                            : draw == FreeBlocks.DRAW_SPECIAL ? "its own way"
                                : draw == FreeBlocks.DRAW_LIQUID ? "as liquid"
                                    : draw == FreeBlocks.DRAW_SNOW ? "as snow" : "not (" + draw + ")");
                if (ChunkBlocks.deep(blocks.cells, index)) {
                    r.append(", deep inside (left out)");
                } else if (ChunkBlocks.closedIn(blocks.cells, index)) {
                    r.append(", closed in");
                }
                Block block = Block.getBlockById(id);
                if (block != null) {
                    r.append(", opaque ")
                        .append(block.isOpaqueCube())
                        .append(", render type ")
                        .append(block.getRenderType())
                        .append(", pass ")
                        .append(block.getRenderBlockPass());
                    if (broken.contains(block)) {
                        r.append(", its renderer failed: a box");
                    }
                }
                if (draw == FreeBlocks.DRAW_SPECIAL) {
                    int model = blocks.model(index);
                    if (model >= 0) {
                        float[] box = modelBox(blocks, model);
                        int[] passes = new int[4];
                        IIcon[] icons = BlockModels.icons(blocks);
                        int[] data = blocks.modelData;
                        for (int q = blocks.quadsFrom(model); q + BlockModels.QUAD
                            <= blocks.quadsTo(model); q += BlockModels.QUAD) {
                            int pass = data[q] >>> 24 == 1 ? 1 : 0;
                            int sprite = data[q] & 0xFFFFFF;
                            IIcon icon = icons == null || sprite >= icons.length ? null : icons[sprite];
                            boolean solid = icon != null && FreeMesher.solid(data, q, icon);
                            passes[pass * 2 + (solid ? 0 : 1)]++;
                        }
                        r.append(", model: pass 0 ")
                            .append(passes[0])
                            .append(" solid + ")
                            .append(passes[1])
                            .append(" see-through quads, pass 1 ")
                            .append(passes[2])
                            .append(" solid + ")
                            .append(passes[3])
                            .append(" see-through")
                            .append(icons == null ? " (icons not ready)" : "")
                            .append(", from ")
                            .append(
                                String.format(
                                    "%.2f %.2f %.2f to %.2f %.2f %.2f",
                                    box[0],
                                    box[1],
                                    box[2],
                                    box[3],
                                    box[4],
                                    box[5]));
                    } else {
                        r.append(blocks.modelsPending ? ", no model yet (a cube)" : ", no model (the game's renderer)");
                    }
                }
            }
            r.append(", light ")
                .append(ChunkBlocks.blockLight(cell))
                .append('/')
                .append(ChunkBlocks.skyLight(cell));
        }
        if (loaded && y >= 0 && y <= 255) {
            Block real = world.getBlock(x, y, z);
            r.append("; game ")
                .append(ViewLog.block(real, world.getBlockMetadata(x, y, z)));
            net.minecraft.tileentity.TileEntity te = world.getTileEntity(x, y, z);
            if (te != null) {
                r.append(" (")
                    .append(
                        te.getClass()
                            .getName())
                    .append(')');
            }
        }
        ViewLog.log("PICK", r.toString());
    }

    /** A model's box, relative to its block: {minX, minY, minZ, maxX, maxY, maxZ}. */
    private static float[] modelBox(ChunkBlocks blocks, int model) {
        float[] box = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE,
            -Float.MAX_VALUE };
        int[] data = blocks.modelData;
        for (int q = blocks.quadsFrom(model); q + BlockModels.QUAD <= blocks.quadsTo(model); q += BlockModels.QUAD) {
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                float px = BlockModels.unpos(data[b] >> 16), py = BlockModels.unpos(data[b]),
                    pz = BlockModels.unpos(data[b + 1] >> 16);
                box[0] = Math.min(box[0], px);
                box[1] = Math.min(box[1], py);
                box[2] = Math.min(box[2], pz);
                box[3] = Math.max(box[3], px);
                box[4] = Math.max(box[4], py);
                box[5] = Math.max(box[5], pz);
            }
        }
        if (box[0] == Float.MAX_VALUE) {
            Arrays.fill(box, 0);
        }
        return box;
    }

    // ---------------------------------------------------------------- how it goes (for tests)

    /** Measures of the frames drawn, for finding what is slow or missing. */
    public static final class Stats {

        public int level, near, tiles, planned;
        public long uploadNanos, planNanos, drawNanos;
        public long maxFrameNanos;
        public boolean pending;
        public int frames;

        void frame(int level, int near, int tiles, long upload, long plan, long draw) {
            this.level = level;
            this.near = near;
            this.tiles = tiles;
            uploadNanos = upload;
            planNanos = plan;
            drawNanos = draw;
            maxFrameNanos = Math.max(maxFrameNanos, upload + plan + draw);
            frames++;
        }

        public String line() {
            return String.format(
                "level %d, near %d, tiles %d, plan %d, upload %.1f ms, plan %.1f ms, draw %.1f ms, pending %s",
                level,
                near,
                tiles,
                planned,
                uploadNanos / 1e6,
                planNanos / 1e6,
                drawNanos / 1e6,
                pending);
        }
    }

    public final Stats stats = new Stats();

    /** Builder jobs waiting or running, and results not handed over yet. */
    public int backlog() {
        return pipeline == null ? 0 : pipeline.backlog();
    }

    /** Whether the frame drew everything as it should be (nothing standing in, nothing missing). */
    public boolean settled() {
        return !pending && compilingTile == null && (pipeline == null || !pipeline.hasResults()) && specialsQueue.isEmpty() && specialsJob == null;
    }

}
