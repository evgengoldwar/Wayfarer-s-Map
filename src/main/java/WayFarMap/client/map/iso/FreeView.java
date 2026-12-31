package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import WayFarMap.Config;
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
    static final long COLUMNS_BYTES = Math.max(
        64L << 20,
        Math.min(
            256L << 20,
            Runtime.getRuntime()
                .maxMemory() / 24));
    /** Time per frame spent handing finished drawings to the graphics card. */
    private static final long UPLOAD_NANOS = 5_000_000L;
    /** Same, per game tick while the map is open, and while it is closed. */
    private static final long TICK_UPLOAD_NANOS = 12_000_000L, BACKGROUND_NANOS = 2_000_000L;
    /** Chunks looked for at most this far from the middle of the screen, in chunks. */
    private static final int REACH = 2048;

    // ---------------------------------------------------------------- what is kept

    /** A chunk drawn block by block. */
    static final class Near {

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

    static final class Build {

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
    static final boolean CULL_BACKS = Boolean.getBoolean("wayfarmap.cullBacks");

    /** At most this many quads of a chunk or tile are handed to the card at once. */
    private static final int PART_QUADS = 16384;

    /** A tile drawn from afar. */
    static final class Tile {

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
    static final class TileMeta {

        int count, yMax = -1;
        long hash;
        int checked = Integer.MIN_VALUE;
        long checkedForPicture = Long.MIN_VALUE;
        /** Some of its regions' chunk lists weren't read yet: looked at again next frame. */
        boolean incomplete;
    }

    private volatile int generation;
    int frame;
    private int lightmap = -1;
    private final DoubleBuffer plane = BufferUtils.createDoubleBuffer(4);
    private final FloatBuffer matrix = BufferUtils.createFloatBuffer(16);
    /** The cut drawn last. */
    private int cut = NO_CUT;
    /** Whether something in sight isn't drawn as it should be yet. */
    private boolean pending;
    private boolean incomplete;
    /** Drawing off the screen ({@link #drawOffscreen}): window pixels a GUI pixel then, and the light at night. */
    private boolean offscreen, night;
    private double offscreenFactor;
    private long pictureStarted;

    volatile FreeViewSession session = new FreeViewSession(Integer.MIN_VALUE, null);

    private final FreeViewDiagnostics diagnostics = new FreeViewDiagnostics(this);

    private FreeView() {}

    static long key(int x, int z) {
        return (long) x << 32 | (z & 0xFFFFFFFFL);
    }

    /** Frees everything (resource packs changed, world left). Render thread. */
    public void reset() {
        reset(Integer.MIN_VALUE, null);
    }

    private void reset(int nextDimension, BlockStore nextStore) {
        generation++;
        diagnostics.stopThroughput();
        ViewLog.log("RESET", "everything drawn thrown away (resource packs changed, world left or other dimension)");
        if (session.pipeline != null) {
            session.pipeline.close();
        }
        for (Near near : session.nears.values()) {
            free(near);
        }
        for (int level = 1; level <= FreeLod.LEVELS; level++) {
            for (Tile tile : session.tiles[level].values()) {
                free(tile);
            }
        }
        if (specialsJob != null) {
            specialsJob.drop();
            specialsJob = null;
        }
        if (session.tileBuild != null) {
            deleteBuild(session.tileBuild);
        }
        lid.clear();
        FreeBlocks.clear();
        FreeBlocks.clearColors();
        session = new FreeViewSession(nextDimension, nextStore);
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

    static void deleteList(int mesh) {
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
        int width, int height, boolean atNight, long started) {
        pictureStarted = started;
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
    boolean begin(int dimensionId) {
        BlockStore s = IsoMap.INSTANCE.store(dimensionId);
        if (s == null) {
            return false;
        }
        if (dimensionId != session.dimension || session.store != s) {
            reset(dimensionId, s);
        }
        diagnostics.startThroughput(s);
        if (session.pipeline == null) {
            session.pipeline = new FreePipeline(s, this::run, COLUMNS_BYTES, generation);
            session.pipeline
                .start(diagnostics.benchWorkers > 0 ? diagnostics.benchWorkers : FreePipeline.workerCount());
            session.access = new FreeAccess(s, session.pipeline.inMemory, false);
        }
        FreeBlocks.prepareColors();
        return true;
    }

    // ---------------------------------------------------------------- what to draw

    /** The screen's view: which boxes of the world show. */
    static final class View {

        final IsoProjection p;
        final double centerX, centerZ, scale;
        final double minU, maxU, minV, maxV;
        final int fromX, toX, fromZ, toZ;
        final int middleX, middleZ;

        View(IsoProjection p, double centerX, double centerZ, double scale, double width, double height,
            double focusY) {
            this.p = p;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.scale = scale;
            double u0 = p.u(centerX, centerZ), v0 = p.v(centerX, IsoProjection.REFERENCE_Y, centerZ);
            minU = u0 - width / 2.0 / scale;
            maxU = u0 + width / 2.0 / scale;
            minV = v0 - height / 2.0 / scale;
            maxV = v0 + height / 2.0 / scale;
            int originX = (int) Math.floor(centerX) >> 4, originZ = (int) Math.floor(centerZ) >> 4;
            // Keep visibility bounds on the original projection plane. Only the work order follows the target.
            double[] target = p.unproject(u0, v0, focusY);
            middleX = focusY == IsoProjection.REFERENCE_Y ? originX : (int) Math.floor(target[0]) >> 4;
            middleZ = focusY == IsoProjection.REFERENCE_Y ? originZ : (int) Math.floor(target[1]) >> 4;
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
            fromX = Math.max(originX - REACH, (int) Math.floor(minX) >> 4) - 1;
            toX = Math.min(originX + REACH, (int) Math.floor(maxX) >> 4) + 1;
            fromZ = Math.max(originZ - REACH, (int) Math.floor(minZ) >> 4) - 1;
            toZ = Math.min(originZ + REACH, (int) Math.floor(maxZ) >> 4) + 1;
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
    static final class Frame {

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
        draw(dimensionId, p, centerX, centerZ, scale, width, height, cutY, keepDepth, IsoProjection.REFERENCE_Y);
    }

    /** As above, prioritizing the world point at the height the camera is following. */
    public void draw(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height, int cutY, boolean keepDepth, double focusY) {
        depthView = null;
        if (!offscreen && FreeShots.drawingOtherDimension(dimensionId)) {
            Theme.centered(
                Minecraft.getMinecraft().fontRenderer,
                Lang.format("wayfarmap.pictures.making"),
                width / 2,
                height / 2 - 4,
                Theme.TEXT);
            return;
        }
        if (!begin(dimensionId)) {
            return;
        }
        long started = System.nanoTime();
        frame++;
        cut = cutY;
        pending = false;
        incomplete = false;
        session.access.forget();
        upload(UPLOAD_NANOS);
        long uploaded = System.nanoTime();
        double pixelsPerBlock = scale * factor();
        int level = levelFor(pixelsPerBlock);
        View view = new View(p, centerX, centerZ, scale, width, height, focusY);
        if (!offscreen) {
            IsoMap.INSTANCE.focus(dimensionId, view.middleX, view.middleZ);
        }
        // Overlap the first region header read with shader creation. Otherwise the first plan can be
        // empty and even ready builders must wait for another client tick and texture update.
        int rx = view.middleX >> 5, rz = view.middleZ >> 5;
        if (!session.store.headerKnown(rx, rz)) {
            session.pipeline.wantHeader(rx, rz);
        }
        boolean shaders = FreeShaders.ready();
        Frame f = new Frame();
        if (level == 0) {
            pickNear(view, f);
        } else {
            pickTiles(view, level, f);
        }
        prefetch(view, level, f);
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
        diagnostics.checking = diagnostics.checkAsked;
        diagnostics.checkAsked = false;
        try {
            setUp(mc);
            if (diagnostics.checking) {
                diagnostics.guiMatrix.clear();
                GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, diagnostics.guiMatrix);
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
                    if (near.opaque >= 0 && FreeViewDiagnostics.shown(LAYER_BLOCKS)) {
                        // Only if asked: the backs left out (half the work for a chunk packed with models).
                        if (CULL_BACKS) {
                            GL11.glEnable(GL11.GL_CULL_FACE);
                        }
                        FreeMeshes.draw(near.opaque);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    if ((near.specialParts & 1) != 0 && FreeViewDiagnostics.shown(LAYER_MODELS)) {
                        callSpecial(near, 0, shaders);
                    }
                    if ((near.specialParts & 4) != 0 && FreeViewDiagnostics.shown(LAYER_GAME)) {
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
                if (tile.opaque >= 0 && FreeViewDiagnostics.shown(LAYER_FAR)) {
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
            GL11.glDepthMask(diagnostics.checking);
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
                    if (near.translucent >= 0 && FreeViewDiagnostics.shown(LAYER_SEE_THROUGH)) {
                        // The map's own faces of see-through cubes (glass, ice, water), backs left out as the game
                        // does: through a glass top the insides of the far walls showed, every pane framed (a grid
                        // in a patch of glass the game draws clear).
                        GL11.glEnable(GL11.GL_CULL_FACE);
                        FreeMeshes.draw(near.translucent);
                        GL11.glDisable(GL11.GL_CULL_FACE);
                    }
                    if ((near.specialParts & 2) != 0 && FreeViewDiagnostics.shown(LAYER_MODELS)) {
                        callSpecial(near, 1, shaders);
                    }
                    if ((near.specialParts & 8) != 0 && FreeViewDiagnostics.shown(LAYER_GAME)) {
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
                if (tile.translucent >= 0 && FreeViewDiagnostics.shown(LAYER_FAR)) {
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
            if (diagnostics.checking) {
                diagnostics.checking = false;
                diagnostics.check(f, level, centerX, centerZ, width, height);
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
            diagnostics
                .viewLog(dimensionId, p, centerX, centerZ, scale * factor(), level, width, height, f, drawn - started);
        }
        if (frame % 30 == 0) {
            evict();
        }
        stats.pending = pending;
        stats.frame(level, f.near.size(), f.tiles.size(), uploaded - started, planned - uploaded, drawn - planned);
        diagnostics.bench(level, drawn - started);
    }

    public void askCheck() {
        diagnostics.askCheck();
    }

    public void inspect(int dimensionId, int x, int y, int z) {
        diagnostics.inspect(dimensionId, x, y, z);
    }

    boolean hasSpecialsJob() {
        return specialsJob != null;
    }

    /** The last check: points, holes (for the dev tests). */
    public int[] lastCheck;

    /** The chunks not drawn block by block yet: each only its own part of the tile standing in for it. */
    private void drawClips(Frame f, boolean shaders, boolean translucent, double centerX, double centerZ) {
        if (!FreeViewDiagnostics.shown(LAYER_FAR)) {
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
    final FloatBuffer viewMatrix = BufferUtils.createFloatBuffer(16);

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

    static void deleteSpecials(int[][] special) {
        if (special == null) {
            return;
        }
        for (int[] pieces : special) {
            for (int k = 1; pieces != null && k < pieces.length; k += 2) {
                deleteList(pieces[k]);
            }
        }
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
                        if (session.store.time(cx, cz) == 0) {
                            continue;
                        }
                        int top = session.store.top(cx, cz);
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
                Near near = session.nears.get(key((int) c[0], (int) c[1]));
                eligible &= c[3] == 1;
                if (near == null || !near.ready) {
                    all = false;
                }
            }
            int tx = (int) (group.getKey() >> 32), tz = (int) (long) group.getKey();
            Tile tile = session.tiles[1].get(group.getKey());
            if (all && eligible) {
                for (long[] c : group.getValue()) {
                    Near near = session.nears.get(key((int) c[0], (int) c[1]));
                    near.lastFrame = frame;
                    f.near.add(near);
                }
            } else if (tile != null && !eligible) {
                tile.lastFrame = frame;
                f.tiles.add(tile);
            } else if (tile != null) {
                // The chunks ready block by block, the others as their own part of the tile meanwhile: never the
                // whole tile over chunks already drawn (they would turn to cubes and lose their models).
                tile.lastFrame = frame;
                int span = FreeLod.tileChunks(1);
                for (long[] c : group.getValue()) {
                    Near near = session.nears.get(key((int) c[0], (int) c[1]));
                    if (near != null && near.ready) {
                        near.lastFrame = frame;
                        f.near.add(near);
                    } else {
                        f.clips.add(new Clip(tile, ((int) c[0] - tx * span) * 16, ((int) c[1] - tz * span) * 16));
                    }
                }
            } else {
                for (long[] c : group.getValue()) {
                    Near near = session.nears.get(key((int) c[0], (int) c[1]));
                    if (near != null && near.ready) {
                        near.lastFrame = frame;
                        f.near.add(near);
                    } else {
                        f.holes.add(key((int) c[0], (int) c[1]));
                    }
                }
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
        Near near = session.nears.get(key(cx, cz));
        if (near != null && near.pending != null) {
            // The old mesh can still be displayed on screen, but it is not the final picture.
            pending |= offscreen || !near.ready;
            return;
        }
        if (near == null || !near.ready) {
            if (session.pipeline.exhausted(JOB_NEAR, 0, cx, cz, session.store.timeIfKnown(cx, cz))) {
                incomplete = true;
                return;
            }
            f.plan.add(new long[] { JOB_NEAR, 0, cx, cz, priority });
            missing(session.pipeline.regionsAvailable(0, cx, cz));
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
            if (offscreen) {
                long revision = session.store.timeIfKnown(cx, cz);
                if (revision > 0) {
                    missing(
                        !session.pipeline.exhausted(JOB_NEAR, 0, cx, cz, revision)
                            && session.pipeline.regionsAvailable(0, cx, cz));
                }
            }
            // The first mesh can be a provisional one without models. Give a new recording the chunk's full
            // priority, even while unexplored chunks are coming in. Rebuilds for neighbours alone can wait.
            long extra = near.time == time(cx, cz) ? 4_000_000L : 0;
            f.plan.add(new long[] { JOB_NEAR, 0, cx, cz, priority + extra });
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
            Tile tile = session.tiles[level].get(key(tx, tz));
            wantTile(f, level, tx, tz, t[2], true);
            if (tile != null) {
                draws.add(new Object[] { tile, key(tx >> 1, tz >> 1) });
                continue;
            }
            // Finer: all four there?
            List<Tile> children = new ArrayList<>();
            boolean all = level > 1;
            for (int i = 0; all && i < 4; i++) {
                int cx = tx * 2 + (i & 1), cz = tz * 2 + (i >> 1);
                if (meta(level - 1, cx, cz).count == 0) {
                    continue;
                }
                Tile child = session.tiles[level - 1].get(key(cx, cz));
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
            if (level < FreeLod.LEVELS && session.tiles[level + 1].get(key(tx >> 1, tz >> 1)) != null) {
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
            Tile tile = session.tiles[level + 1].get(parent);
            tile.lastFrame = frame;
            f.tiles.add(tile);
        }
    }

    /** Asks for a tile to be built if it isn't, or is older than its chunks (checked now and then). */
    private void wantTile(Frame f, int level, int tx, int tz, long priority, boolean needed) {
        // A picture has a fixed zoom. A fallback's extra headers must not hold up the visible mesh.
        if (offscreen && !needed) return;
        if (session.compilingTile != null && session.compilingTile.level == level
            && session.compilingTile.tx == tx
            && session.compilingTile.tz == tz) {
            return;
        }
        long k = key(tx, tz);
        Tile tile = session.tiles[level].get(k);
        if (tile == null) {
            TileMeta meta = meta(level, tx, tz);
            if (session.pipeline.exhausted(JOB_TILE, level, tx, tz, meta.hash)) {
                incomplete |= needed;
                return;
            }
            if (needed) {
                missing(session.pipeline.regionsAvailable(level, tx, tz));
            }
            f.plan.add(new long[] { JOB_TILE, level, tx, tz, priority + (needed ? 0 : 2_000_000L), meta.hash });
            return;
        }
        TileMeta meta = meta(level, tx, tz);
        if (meta.hash != tile.timeHash && !meta.incomplete) {
            if (offscreen && meta.count > 0) {
                missing(
                    !session.pipeline.exhausted(JOB_TILE, level, tx, tz, meta.hash)
                        && session.pipeline.regionsAvailable(level, tx, tz));
            }
            f.plan.add(new long[] { JOB_TILE, level, tx, tz, priority + 4_000_000L, meta.hash });
        }
    }

    /** What is known of a tile's chunks; looked at again every few seconds. */
    private TileMeta meta(int level, int tx, int tz) {
        long k = key(tx, tz);
        TileMeta meta = session.metas[level].get(k);
        if (meta == null) {
            meta = new TileMeta();
            session.metas[level].put(k, meta);
        }
        // An export can settle in three frames, well before the normal screen refresh interval.
        if (meta.checked == Integer.MIN_VALUE || offscreen && meta.checkedForPicture != pictureStarted
            || frame - meta.checked > 90 && metaChecks < 24) {
            if (offscreen) meta.checkedForPicture = pictureStarted;
            metaChecks++;
            meta.checked = frame;
            int chunks = FreeLod.tileChunks(level);
            int count = 0, yMax = -1;
            long hash = 1125899906842597L;
            int cx0 = tx * chunks, cz0 = tz * chunks;
            boolean incomplete = false;
            for (int rz = cz0 >> 5; rz <= (cz0 + chunks - 1) >> 5; rz++) {
                for (int rx = cx0 >> 5; rx <= (cx0 + chunks - 1) >> 5; rx++) {
                    if (!session.store.headerKnown(rx, rz)) {
                        missingHeader(rx, rz);
                        incomplete = true;
                        continue;
                    }
                    if (!session.store.anyInRegion(rx, rz)) {
                        continue;
                    }
                    int x0 = Math.max(cx0, rx << 5), x1 = Math.min(cx0 + chunks - 1, (rx << 5) + 31);
                    int z0 = Math.max(cz0, rz << 5), z1 = Math.min(cz0 + chunks - 1, (rz << 5) + 31);
                    for (int cz = z0; cz <= z1; cz++) {
                        for (int cx = x0; cx <= x1; cx++) {
                            long time = session.store.time(cx, cz);
                            if (time == 0) {
                                continue;
                            }
                            count++;
                            yMax = Math.max(yMax, session.store.top(cx, cz));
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
                    long time = session.store.timeIfKnown(cx, cz);
                    if (time < 0) {
                        missingHeader(cx >> 5, cz >> 5);
                        incomplete = true;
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
        if (offscreen) {
            return; // A picture has a fixed zoom. Neighbouring views must never hold up its capture.
        }
        if (level == 0) {
            aroundNear(view, f);
        }
        if (frame % 8 != 0) {
            return;
        }
        if (session.tileBytes >= TILE_BYTES && (level != 1 || session.nearBytes >= NEAR_BYTES * 8 / 10)) {
            return;
        }
        // Zooming in: the middle half of the view, one level finer.
        int spanX = (view.toX - view.fromX) / 4, spanZ = (view.toZ - view.fromZ) / 4;
        int mx = (view.fromX + view.toX) / 2, mz = (view.fromZ + view.toZ) / 2;
        if (level == 1 && session.nearBytes < NEAR_BYTES * 8 / 10) {
            int r = 0;
            for (int cz = mz - spanZ; cz <= mz + spanZ; cz++) {
                for (int cx = mx - spanX; cx <= mx + spanX; cx++) {
                    if (r++ > MAX_NEAR / 2) {
                        break;
                    }
                    if (time(cx, cz) > 0 && session.store.top(cx, cz) >= 0) {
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
        if (session.tileBytes >= TILE_BYTES) {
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
        if (session.nearBytes > NEAR_BYTES * 8 / 10 || nearInSight2 <= 0) {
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
                if (session.nears.containsKey(key(x, z)) && session.nears.get(key(x, z)).lastFrame == frame) {
                    continue;
                }
                if (time(x, z) > 0 && session.store.top(x, z) >= 0) {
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
                if (time(cx, cz) > 0 && session.store.top(cx, cz) >= 0) {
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

    private int tickUploadedAt = -1;

    /**
     * Goes on handing finished drawings to the graphics card once a game tick while the map is open: frames may be
     * few while nothing moves. Render thread.
     */
    public void tick() {
        if (session.store == null || tickUploadedAt == frame) {
            return;
        }
        // A slow frame can be followed by multiple client ticks, all before the next screen update.
        // Leave time for the live renderers capturing tile entities and for the next visible frame.
        tickUploadedAt = frame;
        int ready = session.pipeline == null ? 0 : session.pipeline.waiting();
        upload(tickBudget(IsoMap.INSTANCE.chunksQueued(), Config.isoCaptureMs, ready));
    }

    static long tickBudget(int capturing, int captureMs, int ready) {
        if (capturing == 0) return TICK_UPLOAD_NANOS;
        // Do not let a full capture queue starve completed meshes. Increase the share gradually up to
        // half the normal tick budget while renderers are also recording the world.
        long minimum = 2_000_000L + Math.min(64, ready) * 62_500L;
        return Math.max(minimum, TICK_UPLOAD_NANOS - captureMs * 500_000L);
    }

    /** Kept for the 3D map's tiles: the free view is drawn instead of them now; nothing to do ahead. */
    public void prepare(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height) {}

    // ---------------------------------------------------------------- the builders

    static final int JOB_NEAR = FreePipeline.NEAR, JOB_TILE = FreePipeline.TILE, JOB_COLUMNS = FreePipeline.COLUMNS;

    private void setPlan(List<long[]> wanted) {
        wanted.sort((a, b) -> Long.compare(a[4], b[4]));
        if (wanted.size() > 4000) {
            wanted = new ArrayList<>(wanted.subList(0, 4000));
        }
        // The intermediate seven frames omit prefetch requests. Keep their results eligible until rechecked.
        if (frame % 8 == 0) {
            session.pipeline.rememberPrefetch(wanted);
        }
        session.pipeline.setPlan(wanted);
        stats.planned = wanted.size();
    }

    // ---------------------------------------------------------------- reading the store without waiting on it

    /**
     * When the chunk was recorded (0: never), as the store knows it; a region whose chunk list isn't read yet reads
     * as nothing recorded, and its list is asked for (the render thread reads no file). Render thread.
     */
    long time(int cx, int cz) {
        long time = session.store.timeIfKnown(cx, cz);
        if (time < 0) {
            missingHeader(cx >> 5, cz >> 5);
            return 0;
        }
        return time;
    }

    private boolean anyInRegion(int rx, int rz) {
        if (!session.store.headerKnown(rx, rz)) {
            missingHeader(rx, rz);
            return false;
        }
        return session.store.anyInRegion(rx, rz);
    }

    /** Whether the store knows when the chunk and the four next to it were recorded. */
    private boolean known(int cx, int cz) {
        return session.store.timeIfKnown(cx, cz) >= 0 && session.store.timeIfKnown(cx - 1, cz) >= 0
            && session.store.timeIfKnown(cx + 1, cz) >= 0
            && session.store.timeIfKnown(cx, cz - 1) >= 0
            && session.store.timeIfKnown(cx, cz + 1) >= 0;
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
        FreeViewSession working = session;
        FreePipeline p = worker.pipeline();
        if (p != working.pipeline || p.store != working.store) {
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
                Long first = working.staleSince.get(k);
                if (first == null || now - first > 10_000_000_000L) {
                    // A new time the memory is behind.
                    working.staleSince.put(k, now);
                    if (IsoLog.on()) {
                        IsoLog.log(
                            "NEAR_STALE " + x + "," + z + " put off: the regions in memory are older than the store");
                    }
                }
                long since = working.staleSince.get(k);
                // At most a few seconds: should the memory never catch up, built as it is.
                if (System.nanoTime() - since < 3_000_000_000L) {
                    throw new FreeAccess.NotReady(x, z);
                }
            }
            working.staleSince.remove(k);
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
    static FreeColumns tileColumns(FreePipeline p, FreePipeline.Worker worker, int cx, int cz) {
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

    private void upload(long budget) {
        long started = System.nanoTime();
        try {
            uploadWithin(budget);
        } finally {
            diagnostics.uploadMaxNanos = Math.max(diagnostics.uploadMaxNanos, System.nanoTime() - started);
        }
    }

    private void uploadWithin(long budget) {
        long deadline = System.nanoTime() + budget;
        while (System.nanoTime() < deadline) {
            if (session.compilingTile != null) {
                long t = System.nanoTime();
                if (compilePart(session.tileBuild, FreeLod.INTS, false)) {
                    tileBuilt(session.compilingTile, session.tileBuild);
                    session.compilingTile = null;
                    session.tileBuild = null;
                }
                diagnostics.slow("tile", t);
                continue;
            }
            Object[] part = session.compiling.peek();
            if (part != null) {
                Near near = (Near) part[0];
                Build build = (Build) part[1];
                if (near.pending != build || session.nears.get(key(near.cx, near.cz)) != near) {
                    // Dropped, or drawn again meanwhile.
                    session.compiling.poll();
                    if (near.pending != build) {
                        deleteBuild(build);
                    }
                    continue;
                }
                // Not freed for the budget while it is handed over.
                near.lastFrame = Math.max(near.lastFrame, frame - 1);
                long t = System.nanoTime();
                if (compilePart(build, FreeMesher.INTS, true)) {
                    session.compiling.poll();
                    compiled(near, build);
                }
                diagnostics.slow("compile", t);
                continue;
            }
            FreeViewSpecials.Job specials = specialsJob;
            if (specials == null) {
                Near waiting = session.specialsQueue.poll();
                if (waiting != null) {
                    if (waiting.pending != null && session.nears.get(key(waiting.cx, waiting.cz)) == waiting) {
                        specialsJob = specialRenderer.start(waiting);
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
                        diagnostics.slow("specials", t);
                    } else {
                        if (specials.lists(deadline)) {
                            specialsJob = null;
                        }
                        diagnostics.slow("specialsLists", t);
                    }
                }
                continue;
            }
            Object done = session.pipeline == null ? null : session.pipeline.poll();
            if (done == null) {
                break;
            }
            if (done instanceof FreeMesher.Result) {
                FreeMesher.Result r = (FreeMesher.Result) done;
                if (r.generation == generation) {
                    long t = System.nanoTime();
                    nearBuilt(r);
                    diagnostics.slow("near", t);
                }
            } else {
                FreeLod.Result r = (FreeLod.Result) done;
                if (r.generation == generation) {
                    session.compilingTile = r;
                    session.tileBuild = new Build();
                    session.tileBuild.opaqueData = r.opaque;
                    session.tileBuild.translucentData = r.translucent;
                }
            }
        }
    }

    /** Replace a mesh for changed light and borders only while it is still the current recording. */
    static boolean superseded(Near near, long time, long around, long recorded) {
        if (near.time == time) {
            return near.around == around || recorded > 0 && recorded != time;
        }
        return near.time == recorded;
    }

    private void nearBuilt(FreeMesher.Result r) {
        long k = key(r.cx, r.cz);
        Near near = session.nears.get(k);
        if (near == null) {
            near = new Near(r.cx, r.cz);
            session.nears.put(k, near);
        } else if (near.ready && superseded(near, r.time, r.around, session.store.timeIfKnown(r.cx, r.cz))) {
            return;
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
        session.compiling.add(new Object[] { near, build });
    }

    /** Hands the next part of a drawing to the card; true once all of it is. */
    private boolean compilePart(Build build, int ints, boolean textured) {
        int partInts = PART_QUADS * 4 * ints;
        long start = System.nanoTime();
        if (build.opaqueData != null && build.opaqueAt < build.opaqueData.length) {
            int to = Math.min(build.opaqueData.length, build.opaqueAt + partInts);
            build.opaqueParts = add(build.opaqueParts, compile(build.opaqueData, build.opaqueAt, to, ints, textured));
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
            session.specialsQueue.add(near);
        }
    }

    /** Shows a chunk's new drawing. */
    void finish(Near near, int[][] special, int specialParts, long specialBytes) {
        Build build = near.pending;
        near.pending = null;
        deleteList(near.opaque);
        deleteList(near.translucent);
        deleteSpecials(near.special);
        session.nearBytes -= near.bytes;
        near.opaque = build.opaque;
        near.translucent = build.translucent;
        near.translucentData = build.translucent >= 0 ? build.keptTranslucent : null;
        near.sortedX = Double.NaN;
        near.special = special;
        near.specialParts = specialParts;
        near.time = build.time;
        near.around = build.around;
        near.bytes = FreeMeshes.size(near.opaque) + FreeMeshes.size(near.translucent) + 256 + specialBytes;
        session.nearBytes += near.bytes;
        near.ready = true;
        DevStress.step("on the 3D map (near)", near.cx, near.cz);
    }

    private void tileBuilt(FreeLod.Result r, Build build) {
        long k = key(r.tx, r.tz);
        Tile tile = session.tiles[r.level].get(k);
        if (tile == null) {
            tile = new Tile(r.level, r.tx, r.tz);
            session.tiles[r.level].put(k, tile);
            tile.lastFrame = frame - 1;
        }
        free(tile);
        session.tileBytes -= tile.bytes;
        tile.opaque = build.opaque;
        tile.translucent = build.translucent;
        tile.bytes = FreeMeshes.size(tile.opaque) + FreeMeshes.size(tile.translucent) + 256;
        tile.timeHash = r.timeHash;
        tile.yMax = r.yMax;
        session.tileBytes += tile.bytes;
        if (DevStress.ENABLED) {
            int chunks = FreeLod.tileChunks(r.level);
            DevStress.stepArea("on the 3D map (level " + r.level + ")", r.tx * chunks, r.tz * chunks, chunks);
        }
    }

    /** Quads of vertex arrays ({@link FreeMesher} or {@link FreeLod} vertices) on the card. */
    int compile(int[] data, int from, int to, int ints, boolean textured) {
        return FreeMeshes.upload(data, from, to, ints, textured);
    }

    /** The chunk whose blocks for the game's renderers are being drawn, a few at a time (render thread). */
    private FreeViewSpecials.Job specialsJob;
    private final FreeViewSpecials specialRenderer = new FreeViewSpecials(this);

    /** Frees the drawings not used for longest past the budgets (never those of the last frames). */
    private void evict() {
        if (session.nearBytes > NEAR_BYTES) {
            List<Near> all = new ArrayList<>(session.nears.values());
            all.sort((a, b) -> Integer.compare(a.lastFrame, b.lastFrame));
            for (Near near : all) {
                if (session.nearBytes <= NEAR_BYTES * 9 / 10 || near.lastFrame >= frame - 60) {
                    break;
                }
                session.nearBytes -= near.bytes;
                free(near);
                session.nears.remove(key(near.cx, near.cz));
            }
        }
        if (session.tileBytes > TILE_BYTES) {
            List<Tile> all = new ArrayList<>();
            for (int level = 1; level <= FreeLod.LEVELS; level++) {
                all.addAll(session.tiles[level].values());
            }
            all.sort((a, b) -> Integer.compare(a.lastFrame, b.lastFrame));
            for (Tile tile : all) {
                if (session.tileBytes <= TILE_BYTES * 9 / 10 || tile.lastFrame >= frame - 60) {
                    break;
                }
                session.tileBytes -= tile.bytes;
                free(tile);
                session.tiles[tile.level].remove(key(tile.tx, tile.tz));
            }
        }
    }

    // ---------------------------------------------------------------- the cut's lid

    private final FreeViewLid lid = new FreeViewLid(this);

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

    public String searchKinds(boolean gone) {
        return diagnostics.searchKinds(gone);
    }

    public static boolean toggleLayer(int layer) {
        return FreeViewDiagnostics.toggleLayer(layer);
    }

    public static void showAllLayers() {
        FreeViewDiagnostics.showAllLayers();
    }

    // ---------------------------------------------------------------- the mouse

    /**
     * The drawn block seen at a screen point (relative to the middle, GUI pixels): {x, y, z, side} as
     * {@link IsoMap#pick}, or null. Blocks above the cut are not there.
     */
    public int[] pick(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, double offsetX,
        double offsetY) {
        if (dimensionId != session.dimension || session.access == null) {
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
        session.access.limit(64);
        for (int i = 0; i < 8000 && by >= 0; i++) {
            if (by <= 255 && session.store.timeIfKnown(bx >> 4, bz >> 4) > 0) {
                int cell = session.access.cell(bx, by, bz);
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
        return session.pipeline == null ? 0 : session.pipeline.backlog();
    }

    private void missingHeader(int rx, int rz) {
        session.pipeline.wantHeader(rx, rz);
        missing(!session.pipeline.unavailable(rx, rz));
    }

    private void missing(boolean canBuild) {
        pending |= canBuild;
        incomplete |= !canBuild;
    }

    /** Some dependencies exhausted their retries. Report a partial image instead of waiting indefinitely. */
    boolean incomplete() {
        return incomplete;
    }

    /** Whether the frame has finished all the work that can still make progress. */
    public boolean settled() {
        return !pending && session.compilingTile == null
            && (session.pipeline == null || !session.pipeline.hasResults())
            && session.specialsQueue.isEmpty()
            && specialsJob == null;
    }

}
