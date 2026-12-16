package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.IIcon;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;

/**
 * The 3D map seen from any side and height (the free camera), and cut open at a height: the recorded blocks drawn
 * live, as the game draws its world, in sections of 16x16x16 blocks, one display list per section and render pass.
 * The tiles of the 3D map only exist for its four fixed views and can't be cut, so then the map is drawn from here.
 * <p>
 * Every chunk in sight first gets a quick outline (the tops of its columns and the sides they show), so the view is
 * filled at once wherever it is moved; then the chunks are drawn block by block, nearest first, a few each frame,
 * ahead of time too: around the player while the map is closed, and while the tiles are shown.
 * <p>
 * The drawings don't depend on the cut: it is a clip plane, with a lid over what it opens (one layer of block tops per
 * chunk, quick to draw again). While a lid is drawn again for a new cut, the old one is shown moved to it.
 */
public final class FreeView {

    public static final FreeView INSTANCE = new FreeView();

    /** Chunks drawn block by block at most this far from the middle of the screen (in chunks). */
    private static final int RADIUS = 40;
    /** Chunks looked for at most this far from the middle of the screen (in chunks). */
    private static final int REACH = 160;
    /** Chunks drawn at most, the nearest to the middle of the screen. */
    private static final int MAX_VISIBLE = 4000;
    /** Chunk drawings kept; the least recently drawn are freed. */
    private static final int MAX_CHUNKS = 6000;
    /** Time per frame spent building. */
    private static final long BUILD_NANOS = 10_000_000L;
    /** Time per frame spent building ahead while the 3D map's tiles are shown. */
    private static final long PREPARE_NANOS = 4_000_000L;
    /** Time per game tick spent building as well, while something waits. */
    private static final long TICK_BUILD_NANOS = 20_000_000L;
    /** Light given to the faces the cut opens (the inside of walls and of the ground), of 15. */
    private static final int CUT_LIGHT = 11;
    /** No cut. */
    public static final int NO_CUT = Integer.MAX_VALUE;

    /** A section's drawing: its two display lists (render passes) and what they were drawn from. */
    private static final class Section {

        int list = -1;
        long time;
        /** Of the blocks it was drawn from, and those around it: {@link #hash}. */
        long hash;
        boolean opaque, translucent;
    }

    /** What is drawn of a chunk. */
    private static final class ChunkMesh {

        int outline = -1;
        long outlineTime;
        boolean outlineAny;
        /** The lid of the cut: the tops of the blocks just under it, at that height ({@link #buildCap}). */
        int cap = -1;
        int capCut;
        long capTime;
        /** Whether the lid covers the whole chunk (over an outline) or leaves the caves the cut opens. */
        boolean capFilled, capAny;
        final Section[] sections = new Section[16];
        /** The sections that can be seen: from the lowest ground seen from above (under the cut) to the top. */
        int sMin, sMax = -1;
        long rangeTime = -1;
        int rangeCut;
    }

    private final LinkedHashMap<Long, ChunkMesh> meshes = new LinkedHashMap<>(256, 0.75f, true);
    /** Chunks drawn in the last frame, the only ones the mouse can point at. */
    private final Set<Long> drawn = new HashSet<>();
    /** Blocks whose renderer failed with the map's world: drawn as plain boxes from then on. */
    private final Set<Block> broken = new HashSet<>();
    private final FloatBuffer matrix = BufferUtils.createFloatBuffer(16);
    private final DoubleBuffer plane = BufferUtils.createDoubleBuffer(4);
    private int dimension = Integer.MIN_VALUE;
    private Access access;
    private int lightmap = -1;
    /** Whether anything in sight still waits to be drawn (block by block, or at the current cut). */
    private boolean pending;
    /** The cut drawn last: blocks from this height up are left out. */
    private int cut = NO_CUT;
    /** The chunks in sight when last drawn, and the zoom: building goes on from them between frames. */
    private List<long[]> lastVisible;
    private double lastScale;
    /** Whether the last frame only built ahead ({@link #prepare}), slower so the tiles stay smooth. */
    private boolean preparing;

    private FreeView() {}

    /** Frees every chunk drawing (resource packs changed, world left). Render thread. */
    public void reset() {
        for (ChunkMesh mesh : meshes.values()) {
            free(mesh);
        }
        meshes.clear();
        drawn.clear();
        broken.clear();
        access = null;
        dimension = Integer.MIN_VALUE;
    }

    private static void free(ChunkMesh mesh) {
        if (mesh.outline >= 0) {
            GL11.glDeleteLists(mesh.outline, 1);
        }
        if (mesh.cap >= 0) {
            GL11.glDeleteLists(mesh.cap, 1);
        }
        for (Section section : mesh.sections) {
            if (section != null && section.list >= 0) {
                GL11.glDeleteLists(section.list, 2);
            }
        }
    }

    public boolean building() {
        return pending;
    }

    /**
     * Goes on building what is in sight, once a game tick while the map is open: frames may be few while nothing
     * moves (some packs lower the frame rate then), and the view would only fill in when the mouse moved. Render
     * thread.
     */
    public void tick() {
        if (pending && access != null && lastVisible != null) {
            access.forget();
            build(lastVisible, lastScale, preparing ? PREPARE_NANOS : TICK_BUILD_NANOS);
        }
    }

    /**
     * Builds, without drawing, what the free view would show of the 3D map's tiles: the drawings don't depend on the
     * angle, so the camera turns at once to a view already drawn. Render thread.
     */
    public void prepare(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height) {
        if (!begin(dimensionId, NO_CUT)) {
            return;
        }
        preparing = true;
        lastVisible = visibleChunks(access.store, p, centerX, centerZ, scale, width, height);
        lastScale = scale;
        build(lastVisible, scale, PREPARE_NANOS);
        // What would be in sight is kept; the rest is freed past the limit.
        drawn.clear();
        for (long[] chunk : lastVisible) {
            drawn.add(key((int) chunk[0], (int) chunk[1]));
        }
        trim();
    }

    /** Sets up for the dimension and cut; false if there is nothing recorded. */
    private boolean begin(int dimensionId, int cutY) {
        BlockStore store = IsoMap.INSTANCE.store(dimensionId);
        if (store == null) {
            return false;
        }
        if (dimensionId != dimension || access == null || access.store != store) {
            reset();
            dimension = dimensionId;
            access = new Access(store);
        }
        cut = cutY;
        access.forget();
        return true;
    }

    /**
     * Draws the view over the screen rectangle (0, 0, width, height) in GUI pixels. The point (centerX, REFERENCE_Y,
     * centerZ) shows at the middle; {@code scale} is GUI pixels per block. Blocks from {@code cutY} up are left out
     * ({@link #NO_CUT} for none).
     */
    public void draw(int dimensionId, IsoProjection p, double centerX, double centerZ, double scale, int width,
        int height, int cutY) {
        if (!begin(dimensionId, cutY)) {
            return;
        }
        preparing = false;
        Minecraft mc = Minecraft.getMinecraft();
        List<long[]> visible = visibleChunks(access.store, p, centerX, centerZ, scale, width, height);
        lastVisible = visible;
        lastScale = scale;
        build(visible, scale, BUILD_NANOS);
        drawn.clear();

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            setUp(mc);
            GL11.glTranslated(width / 2.0, height / 2.0, 0);
            double reach = visible.isEmpty() ? 0 : (Math.sqrt(visible.get(visible.size() - 1)[3]) + 2) * 16;
            loadView(p, scale, reach);
            if (cut != NO_CUT) {
                // Everything from the cut up is left out (the bottoms of the blocks there too: caves stay open).
                plane.clear();
                plane.put(0)
                    .put(-1)
                    .put(0)
                    .put(cut - IsoProjection.REFERENCE_Y - 0.002);
                plane.flip();
                GL11.glClipPlane(GL11.GL_CLIP_PLANE0, plane);
                GL11.glEnable(GL11.GL_CLIP_PLANE0);
            }
            List<long[]> translucent = new ArrayList<>();
            for (long[] chunk : visible) {
                ChunkMesh mesh = meshes.get(key((int) chunk[0], (int) chunk[1]));
                if (mesh == null) {
                    continue;
                }
                boolean detailed = detailed(mesh);
                if (!detailed && mesh.outline < 0) {
                    continue;
                }
                GL11.glPushMatrix();
                GL11.glTranslated((chunk[0] << 4) - centerX, -IsoProjection.REFERENCE_Y, (chunk[1] << 4) - centerZ);
                if (detailed) {
                    boolean any = false;
                    for (int s = mesh.sMin; s <= mesh.sMax; s++) {
                        Section section = mesh.sections[s];
                        if (section == null || section.list < 0) {
                            continue;
                        }
                        if (section.opaque) {
                            GL11.glCallList(section.list);
                        }
                        any |= section.translucent;
                    }
                    if (any) {
                        translucent.add(chunk);
                    }
                } else if (mesh.outlineAny) {
                    GL11.glCallList(mesh.outline);
                }
                if (cut != NO_CUT && mesh.cap >= 0 && mesh.capAny) {
                    // The lid, moved to the cut while it is drawn again for it.
                    GL11.glTranslated(0, cut - mesh.capCut, 0);
                    GL11.glCallList(mesh.cap);
                }
                GL11.glPopMatrix();
                drawn.add(key((int) chunk[0], (int) chunk[1]));
            }
            // Water and glass over what is behind them, the farthest first.
            GL11.glEnable(GL11.GL_BLEND);
            OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 1, 0);
            GL11.glDepthMask(false);
            for (int i = translucent.size() - 1; i >= 0; i--) {
                long[] chunk = translucent.get(i);
                ChunkMesh mesh = meshes.get(key((int) chunk[0], (int) chunk[1]));
                GL11.glPushMatrix();
                GL11.glTranslated((chunk[0] << 4) - centerX, -IsoProjection.REFERENCE_Y, (chunk[1] << 4) - centerZ);
                for (int s = mesh.sMin; s <= mesh.sMax; s++) {
                    Section section = mesh.sections[s];
                    if (section != null && section.list >= 0 && section.translucent) {
                        GL11.glCallList(section.list + 1);
                    }
                }
                GL11.glPopMatrix();
            }
        } finally {
            // The map is the background: what is drawn over it (the panels, the markers) mustn't hide behind it.
            GL11.glDepthMask(true);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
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
        // Not what is in sight (drawn above).
        trim();
    }

    /**
     * Whether the chunk is drawn block by block: all of its sections in sight have a drawing (maybe of older blocks);
     * cut, the one the cut passes through is enough (those under it follow).
     */
    private boolean detailed(ChunkMesh mesh) {
        if (mesh.sMax < mesh.sMin) {
            return false;
        }
        for (int s = cut == NO_CUT ? mesh.sMin : mesh.sMax; s <= mesh.sMax; s++) {
            if (mesh.sections[s] == null || mesh.sections[s].list < 0) {
                return false;
            }
        }
        return true;
    }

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

    private int lightmap() {
        if (lightmap >= 0) {
            return lightmap;
        }
        lightmap = GL11.glGenTextures();
        ByteBuffer pixels = BufferUtils.createByteBuffer(16 * 16 * 4);
        for (int sky = 0; sky < 16; sky++) {
            for (int block = 0; block < 16; block++) {
                float b = Math.max(brightness(sky), brightness(block) * 0.95f);
                b = 0.38f + 0.62f * b;
                int v = Math.min(255, (int) (b * 255));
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

    /** The game's brightness of a light level. */
    private static float brightness(int level) {
        float f = 1f - level / 15f;
        return (1f - f) / (f * 3f + 1f);
    }

    /**
     * World offsets from the middle point to the screen: right by u, down by v (as {@link IsoProjection}), and the
     * depth nearer to the viewer the higher, scaled to fit the GUI's depth range (a thousand either way).
     */
    private void loadView(IsoProjection p, double scale, double reach) {
        double depth = 900.0 / (reach + 256 + 160);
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

    /**
     * Chunks with blocks whose boxes show on the screen, nearest to the middle first: {chunkX, chunkZ, time,
     * distance squared}.
     */
    private static List<long[]> visibleChunks(BlockStore store, IsoProjection p, double centerX, double centerZ,
        double scale, int width, int height) {
        double u0 = p.u(centerX, centerZ), v0 = p.v(centerX, IsoProjection.REFERENCE_Y, centerZ);
        double minU = u0 - width / 2.0 / scale, maxU = u0 + width / 2.0 / scale;
        double minV = v0 - height / 2.0 / scale, maxV = v0 + height / 2.0 / scale;
        int middleX = (int) Math.floor(centerX) >> 4, middleZ = (int) Math.floor(centerZ) >> 4;
        // The ground the screen's corners reach (at the bottom and high up), at most REACH chunks away.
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
        int fromX = Math.max(middleX - REACH, (int) Math.floor(minX) >> 4) - 1;
        int toX = Math.min(middleX + REACH, (int) Math.floor(maxX) >> 4) + 1;
        int fromZ = Math.max(middleZ - REACH, (int) Math.floor(minZ) >> 4) - 1;
        int toZ = Math.min(middleZ + REACH, (int) Math.floor(maxZ) >> 4) + 1;
        List<long[]> chunks = new ArrayList<>();
        for (int rz = fromZ >> 5; rz <= toZ >> 5; rz++) {
            for (int rx = fromX >> 5; rx <= toX >> 5; rx++) {
                if (!store.anyInRegion(rx, rz)) {
                    continue;
                }
                int x0 = Math.max(fromX, rx << 5), x1 = Math.min(toX, (rx << 5) + 31);
                int z0 = Math.max(fromZ, rz << 5), z1 = Math.min(toZ, (rz << 5) + 31);
                for (int cz = z0; cz <= z1; cz++) {
                    for (int cx = x0; cx <= x1; cx++) {
                        long time = store.time(cx, cz);
                        if (time == 0) {
                            continue;
                        }
                        int top = store.top(cx, cz);
                        if (top < 0) {
                            continue;
                        }
                        int bottom = Math.max(0, store.bottom(cx, cz) - 1);
                        double[] box = p.projectBox(cx << 4, bottom, cz << 4, (cx << 4) + 16, top + 2, (cz << 4) + 16);
                        if (box[2] < minU || box[0] > maxU || box[3] < minV || box[1] > maxV) {
                            continue;
                        }
                        long dx = cx - middleX, dz = cz - middleZ;
                        chunks.add(new long[] { cx, cz, time, dx * dx + dz * dz });
                    }
                }
            }
        }
        chunks.sort((a, b) -> Long.compare(a[3], b[3]));
        // The nearest only, so what is drawn stays within the drawings kept.
        return chunks.size() > MAX_VISIBLE ? new ArrayList<>(chunks.subList(0, MAX_VISIBLE)) : chunks;
    }

    private void trim() {
        if (meshes.size() <= MAX_CHUNKS) {
            return;
        }
        Iterator<Map.Entry<Long, ChunkMesh>> it = meshes.entrySet()
            .iterator();
        while (meshes.size() > MAX_CHUNKS && it.hasNext()) {
            Map.Entry<Long, ChunkMesh> entry = it.next();
            if (drawn.contains(entry.getKey())) {
                continue;
            }
            free(entry.getValue());
            it.remove();
        }
    }

    private static long key(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    // ---------------------------------------------------------------- building

    /** Builds what the frame's time allows: outlines of everything in sight first, then sections, nearest first. */
    private void build(List<long[]> visible, double scale, long budget) {
        long deadline = System.nanoTime() + budget;
        pending = false;
        // Zoomed far out a chunk is a few pixels: its outline is all there is to see.
        int detailRadius = scale >= 1.5 ? RADIUS : scale >= 0.75 ? 16 : scale >= 0.4 ? 6 : 0;
        for (long[] chunk : visible) {
            int cx = (int) chunk[0], cz = (int) chunk[1];
            long key = key(cx, cz);
            ChunkMesh mesh = meshes.get(key);
            if (mesh == null) {
                mesh = new ChunkMesh();
                meshes.put(key, mesh);
            }
            boolean detailed = detailed(mesh);
            // A chunk drawn block by block needs no outline (it is kept to fall back on).
            if (mesh.outline < 0 || mesh.outlineTime != chunk[2] && !detailed) {
                if (System.nanoTime() >= deadline) {
                    pending = true;
                    break;
                }
                buildOutline(mesh, cx, cz, chunk[2]);
            }
            if (cut != NO_CUT
                && (mesh.cap < 0 || mesh.capCut != cut || mesh.capTime != chunk[2] || mesh.capFilled == detailed)) {
                if (System.nanoTime() >= deadline) {
                    pending = true;
                    break;
                }
                buildCap(mesh, cx, cz, chunk[2], !detailed);
            }
        }
        for (long[] chunk : visible) {
            if (chunk[3] > (long) detailRadius * detailRadius) {
                break;
            }
            int cx = (int) chunk[0], cz = (int) chunk[1];
            ChunkMesh mesh = meshes.get(key(cx, cz));
            if (mesh == null) {
                continue;
            }
            if (mesh.rangeTime != chunk[2] || mesh.rangeCut != cut) {
                if (System.nanoTime() >= deadline) {
                    pending = true;
                    return;
                }
                range(mesh, cx, cz, chunk[2]);
            }
            for (int s = mesh.sMax; s >= mesh.sMin; s--) {
                Section section = mesh.sections[s];
                if (section == null) {
                    section = mesh.sections[s] = new Section();
                }
                if (section.list >= 0) {
                    if (section.time == chunk[2]) {
                        continue;
                    }
                    // The chunk was recorded again, mostly with the same blocks: only what changed is drawn again.
                    if (section.hash == hash(cx, cz, s)) {
                        section.time = chunk[2];
                        continue;
                    }
                }
                if (System.nanoTime() >= deadline) {
                    pending = true;
                    return;
                }
                buildSection(section, cx, cz, s, chunk[2]);
            }
        }
    }

    /**
     * The sections of a chunk that can be seen from above: from the lowest of the highest whole blocks under the cut,
     * of its columns and those around it (a cliff next door shows the side), to its highest block under the cut.
     */
    private void range(ChunkMesh mesh, int cx, int cz, long time) {
        mesh.rangeTime = time;
        mesh.rangeCut = cut;
        ChunkBlocks blocks = access.chunk(cx, cz);
        if (blocks == null) {
            mesh.sMin = 0;
            mesh.sMax = -1;
            return;
        }
        int top = Math.min(blocks.yMax, cut == NO_CUT ? 255 : cut - 1);
        int low = top;
        int ox = cx << 4, oz = cz << 4;
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                low = Math.min(low, ground(ox + x, oz + z));
            }
        }
        // Cut under the blocks kept: the stone the cut opens there is drawn.
        if (cut != NO_CUT && cut - 1 < blocks.yMin) {
            low = Math.max(0, cut - 1);
            top = low;
        } else {
            low = Math.max(Math.max(0, blocks.yMin), low);
        }
        mesh.sMin = low >> 4;
        mesh.sMax = top < low ? (low >> 4) - 1 : top >> 4;
    }

    /**
     * The highest whole block of a column under the cut (what hides what is under it), its floor if none; at the edge
     * of what was explored, the bottom: the side of the map shows there down to it.
     */
    private int ground(int x, int z) {
        ChunkBlocks blocks = access.chunk(x >> 4, z >> 4);
        if (blocks == null) {
            return 0;
        }
        int from = Math.min(blocks.yMax, cut == NO_CUT ? 255 : cut - 1);
        for (int y = from; y >= blocks.yMin; y--) {
            int id = ChunkBlocks.blockId(blocks.cell(x & 15, y, z & 15));
            if (id == 0) {
                continue;
            }
            Block block = Block.getBlockById(id);
            try {
                if (block != null && block.isOpaqueCube()) {
                    return y;
                }
            } catch (RuntimeException ignored) {}
        }
        return blocks.yMin;
    }

    /**
     * What a section is drawn from: its blocks under the cut, with their light, and the layers just above and below
     * (whose blocks hide its faces or not).
     */
    private long hash(int cx, int cz, int s) {
        ChunkBlocks blocks = access.chunk(cx, cz);
        if (blocks == null) {
            return 0;
        }
        int from = Math.max((s << 4) - 1, blocks.yMin);
        int to = Math.min((s << 4) + 16, blocks.yMax);
        long h = 0xcbf29ce484222325L ^ from * 31L ^ (long) to << 20 ^ (long) blocks.yMin << 40;
        for (int y = from; y <= to; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    h = (h ^ blocks.cell(x, y, z)) * 0x100000001b3L;
                }
            }
        }
        return h;
    }

    private void buildSection(Section section, int cx, int cz, int s, long time) {
        section.time = time;
        section.hash = hash(cx, cz, s);
        ChunkBlocks blocks = access.chunk(cx, cz);
        if (section.list < 0) {
            section.list = GL11.glGenLists(2);
            if (section.list == 0) {
                section.list = -1;
                return;
            }
        }
        int y0 = s << 4;
        int yFrom = Math.max(y0, blocks == null ? 0 : blocks.yMin);
        int yTo = Math.min(y0 + 15, blocks == null ? -1 : blocks.yMax);
        int worldPass = RenderPass.world();
        Tessellator tessellator = Tessellator.instance;
        RenderBlocks renderBlocks = new RenderBlocks(access);
        int ox = cx << 4, oz = cz << 4;
        try {
            for (int pass = 0; pass < 2; pass++) {
                RenderPass.setWorld(pass);
                boolean any = false;
                GL11.glNewList(section.list + pass, GL11.GL_COMPILE);
                boolean drawing = false;
                try {
                    tessellator.startDrawingQuads();
                    drawing = true;
                    tessellator.setTranslation(-ox, 0, -oz);
                    for (int y = yFrom; y <= yTo; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                int id = ChunkBlocks.blockId(blocks.cell(x, y, z));
                                if (id == 0) {
                                    continue;
                                }
                                Block block = Block.getBlockById(id);
                                if (block == null || block == Blocks.air) {
                                    continue;
                                }
                                any |= drawBlock(renderBlocks, tessellator, block, ox + x, y, oz + z, pass);
                            }
                        }
                    }
                    drawing = false;
                    tessellator.draw();
                } catch (RuntimeException e) {
                    if (drawing) {
                        try {
                            tessellator.draw();
                        } catch (RuntimeException ignored) {}
                    }
                    WayFarMap.LOG.debug("Free 3D view: section {} {} {} failed", cx, s, cz, e);
                } finally {
                    tessellator.setTranslation(0, 0, 0);
                    GL11.glEndList();
                }
                if (pass == 0) {
                    section.opaque = any;
                } else {
                    section.translucent = any;
                }
            }
        } finally {
            RenderPass.setWorld(worldPass);
        }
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
                return pass == 0 && byTileEntity
                    && block.hasTileEntity(access.getBlockMetadata(x, y, z))
                    && drawBox(renderBlocks, tessellator, block, x, y, z);
            } catch (Throwable t) {
                broken.add(block);
                WayFarMap.LOG.debug("Free 3D view: {} is drawn as a box", block.getUnlocalizedName(), t);
            }
        }
        return pass == 0 && drawBox(renderBlocks, tessellator, block, x, y, z);
    }

    /** Shading of the sides by their direction, as the game's: bottom, top, north, south, west, east. */
    private static final float[] SHADE = { 0.5f, 1f, 0.8f, 0.8f, 0.6f, 0.6f };
    private static final int[][] NEXT = { { 0, -1, 0 }, { 0, 1, 0 }, { 0, 0, -1 }, { 0, 0, 1 }, { -1, 0, 0 },
        { 1, 0, 0 } };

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
            int nx = x + NEXT[side][0], ny = y + NEXT[side][1], nz = z + NEXT[side][2];
            try {
                if (access.getBlock(nx, ny, nz)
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
            any |= face(renderBlocks, tessellator, block, x, y, z, side, icon, 0xFFFFFF);
        }
        return any;
    }

    /** One side of a block, lit by the light of the place in front of it. */
    private boolean face(RenderBlocks renderBlocks, Tessellator tessellator, Block block, int x, int y, int z, int side,
        IIcon icon, int color) {
        float shade = SHADE[side];
        tessellator.setBrightness(
            access.getLightBrightnessForSkyBlocks(x + NEXT[side][0], y + NEXT[side][1], z + NEXT[side][2], 0));
        tessellator.setColorOpaque_F(
            (color >> 16 & 255) / 255f * shade,
            (color >> 8 & 255) / 255f * shade,
            (color & 255) / 255f * shade);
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
        return true;
    }

    /**
     * A chunk, quickly: the top block of each column under the cut, and the blocks a column shows on its sides above
     * its neighbors (cliffs, walls, the edge of what was explored). Plants, torches and the like are left out.
     */
    private void buildOutline(ChunkMesh mesh, int cx, int cz, long time) {
        mesh.outlineTime = time;
        ChunkBlocks blocks = access.chunk(cx, cz);
        if (blocks == null) {
            mesh.outlineAny = false;
            return;
        }
        if (mesh.outline < 0) {
            mesh.outline = GL11.glGenLists(1);
            if (mesh.outline == 0) {
                mesh.outline = -1;
                return;
            }
        }
        int ox = cx << 4, oz = cz << 4;
        // Heights of the chunk's columns and the ring around it; MIN_VALUE where nothing is recorded.
        int[] heights = new int[18 * 18];
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                heights[(z + 1) * 18 + x + 1] = surface(ox + x, oz + z);
            }
        }
        Tessellator tessellator = Tessellator.instance;
        RenderBlocks renderBlocks = new RenderBlocks(access);
        renderBlocks.enableAO = false;
        renderBlocks.setRenderBounds(0, 0, 0, 1, 1, 1);
        boolean any = false;
        GL11.glNewList(mesh.outline, GL11.GL_COMPILE);
        boolean drawing = false;
        try {
            tessellator.startDrawingQuads();
            drawing = true;
            tessellator.setTranslation(-ox, 0, -oz);
            int[][] next = { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int top = heights[(z + 1) * 18 + x + 1];
                    if (top == Integer.MIN_VALUE) {
                        continue;
                    }
                    int wx = ox + x, wz = oz + z;
                    any |= outlineFace(renderBlocks, tessellator, wx, top, wz, 1);
                    for (int i = 0; i < 4; i++) {
                        int beside = heights[(z + 1 + next[i][1]) * 18 + x + 1 + next[i][0]];
                        int from = beside == Integer.MIN_VALUE ? blocks.yMin : beside + 1;
                        for (int y = Math.max(from, blocks.yMin); y <= top; y++) {
                            any |= outlineFace(renderBlocks, tessellator, wx, y, wz, 2 + i);
                        }
                    }
                }
            }
            drawing = false;
            tessellator.draw();
        } catch (RuntimeException e) {
            if (drawing) {
                try {
                    tessellator.draw();
                } catch (RuntimeException ignored) {}
            }
            WayFarMap.LOG.debug("Free 3D view: outline of chunk {} {} failed", cx, cz, e);
        } finally {
            tessellator.setTranslation(0, 0, 0);
            GL11.glEndList();
        }
        mesh.outlineAny = any;
    }

    /** Height of a column's top block that shows from afar, MIN_VALUE if none is known. */
    private int surface(int x, int z) {
        ChunkBlocks blocks = access.chunk(x >> 4, z >> 4);
        if (blocks == null) {
            return Integer.MIN_VALUE;
        }
        int from = blocks.yMax;
        for (int y = from; y >= blocks.yMin; y--) {
            int id = ChunkBlocks.blockId(blocks.cell(x & 15, y, z & 15));
            if (id != 0 && shows(Block.getBlockById(id))) {
                return y;
            }
        }
        return Math.min(from, blocks.yMin - 1);
    }

    /** Whether a block is part of the outline: whole blocks, water and leaves. */
    private static boolean shows(Block block) {
        if (block == null || block == Blocks.air) {
            return false;
        }
        try {
            return block.isOpaqueCube() || block.getRenderType() == 0
                || block.getMaterial()
                    .isLiquid()
                || block.getMaterial() == Material.leaves;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** One side of the block at (x, y, z) in its own texture and tint; false if it has none to show. */
    private boolean outlineFace(RenderBlocks renderBlocks, Tessellator tessellator, int x, int y, int z, int side) {
        Block block = access.getBlock(x, y, z);
        if (!shows(block)) {
            return false;
        }
        int meta = access.getBlockMetadata(x, y, z);
        IIcon icon;
        int color = 0xFFFFFF;
        try {
            icon = block.getIcon(side, meta);
            if (side == 1 || block != Blocks.grass) {
                color = block.colorMultiplier(access, x, y, z);
            }
        } catch (Throwable t) {
            return false;
        }
        return icon != null && face(renderBlocks, tessellator, block, x, y, z, side, icon, color);
    }

    /**
     * The lid of the cut over a chunk: the tops of the blocks just under it whose tops the block over them hid, lit as
     * open sky. Filled (over an outline), every column gets one, from the highest block under the cut; else the caves
     * the cut opens stay open, the chunk's sections show them.
     */
    private void buildCap(ChunkMesh mesh, int cx, int cz, long time, boolean filled) {
        mesh.capCut = cut;
        mesh.capTime = time;
        mesh.capFilled = filled;
        mesh.capAny = false;
        ChunkBlocks blocks = access.chunk(cx, cz);
        if (blocks == null) {
            return;
        }
        if (mesh.cap < 0) {
            mesh.cap = GL11.glGenLists(1);
            if (mesh.cap == 0) {
                mesh.cap = -1;
                return;
            }
        }
        int y = cut - 1;
        int ox = cx << 4, oz = cz << 4;
        Tessellator tessellator = Tessellator.instance;
        RenderBlocks renderBlocks = new RenderBlocks(access);
        renderBlocks.enableAO = false;
        // Just under the cut, so the clip plane keeps it.
        renderBlocks.setRenderBounds(0, 0, 0, 1, 0.995, 1);
        boolean any = false;
        GL11.glNewList(mesh.cap, GL11.GL_COMPILE);
        boolean drawing = false;
        try {
            tessellator.startDrawingQuads();
            drawing = true;
            tessellator.setTranslation(-ox, 0, -oz);
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int wx = ox + x, wz = oz + z;
                    Block block = y < 0 ? null : access.getBlock(wx, y, wz);
                    int from = y;
                    if (block == null || !lid(block)) {
                        if (!filled) {
                            continue;
                        }
                        // Over an outline: the highest block under the cut, at the cut.
                        block = null;
                        for (int down = Math.min(y - 1, blocks.yMax); down >= Math.max(0, blocks.yMin - 1); down--) {
                            Block b = access.getBlock(wx, down, wz);
                            if (lid(b)) {
                                block = b;
                                from = down;
                                break;
                            }
                        }
                        if (block == null) {
                            continue;
                        }
                    } else if (!filled && !hidden(block, access.getBlock(wx, y + 1, wz))) {
                        // Its top is drawn with its section already.
                        continue;
                    }
                    any |= capFace(renderBlocks, tessellator, block, wx, from, y, wz);
                }
            }
            drawing = false;
            tessellator.draw();
        } catch (RuntimeException e) {
            if (drawing) {
                try {
                    tessellator.draw();
                } catch (RuntimeException ignored) {}
            }
            WayFarMap.LOG.debug("Free 3D view: lid of chunk {} {} failed", cx, cz, e);
        } finally {
            tessellator.setTranslation(0, 0, 0);
            GL11.glEndList();
        }
        mesh.capAny = any;
    }

    /** Whether the cut's lid shows a block's top: whole blocks and liquids. */
    private static boolean lid(Block block) {
        if (block == null || block == Blocks.air) {
            return false;
        }
        try {
            return block.isOpaqueCube() || block.getMaterial()
                .isLiquid() || block.getMaterial() == Material.leaves;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Whether a block's top is hidden by the block over it (so not drawn with its section). */
    private static boolean hidden(Block block, Block above) {
        try {
            if (above.isOpaqueCube()) {
                return true;
            }
            return block.getMaterial()
                .isLiquid() && above.getMaterial() == block.getMaterial()
                || block.getMaterial() == Material.leaves && above.getMaterial() == Material.leaves;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The top of the block found at height {@code from}, drawn at height {@code y}. */
    private boolean capFace(RenderBlocks renderBlocks, Tessellator tessellator, Block block, int x, int from, int y,
        int z) {
        IIcon icon;
        int color;
        try {
            int meta = access.getBlockMetadata(x, from, z);
            icon = block.getIcon(1, meta);
            color = block.colorMultiplier(access, x, from, z);
        } catch (Throwable t) {
            return false;
        }
        if (icon == null) {
            return false;
        }
        int light = y + 1 <= 255 ? ChunkBlocks.blockLight(Math.max(0, access.cellAt(x, y + 1, z))) : 0;
        tessellator.setBrightness(CUT_LIGHT << 20 | light << 4);
        tessellator.setColorOpaque_F((color >> 16 & 255) / 255f, (color >> 8 & 255) / 255f, (color & 255) / 255f);
        renderBlocks.renderFaceYPos(block, x, y, z, icon);
        return true;
    }

    // ---------------------------------------------------------------- ahead of time

    /** Chunks drawn ahead around the player while the map is closed (in chunks). */
    private static final int AROUND = 10;
    /** Time per game tick spent on that. */
    private static final long AROUND_NANOS = 2_000_000L;
    private List<long[]> around;
    private int aroundX = Integer.MIN_VALUE, aroundZ, aroundDimension;
    private long aroundAt;

    /**
     * Draws ahead the chunks around the player, a little each game tick while the map is closed: opened, the map
     * shows them at once. Render thread.
     */
    public void background(int dimensionId, double x, double z) {
        if (!begin(dimensionId, NO_CUT)) {
            return;
        }
        int pcx = (int) Math.floor(x) >> 4, pcz = (int) Math.floor(z) >> 4;
        long now = System.currentTimeMillis();
        if (around == null || pcx != aroundX
            || pcz != aroundZ
            || dimensionId != aroundDimension
            || now - aroundAt > 5000) {
            aroundX = pcx;
            aroundZ = pcz;
            aroundDimension = dimensionId;
            aroundAt = now;
            around = new ArrayList<>();
            for (int dz = -AROUND; dz <= AROUND; dz++) {
                for (int dx = -AROUND; dx <= AROUND; dx++) {
                    if (dx * dx + dz * dz > AROUND * AROUND) {
                        continue;
                    }
                    long time = access.store.time(pcx + dx, pcz + dz);
                    if (time != 0 && access.store.top(pcx + dx, pcz + dz) >= 0) {
                        around.add(new long[] { pcx + dx, pcz + dz, time, dx * dx + dz * dz });
                    }
                }
            }
            around.sort((a, b) -> Long.compare(a[3], b[3]));
        }
        boolean wasPending = pending;
        build(around, RADIUS_SCALE, AROUND_NANOS);
        pending = wasPending;
    }

    /** A zoom at which every chunk within {@link #RADIUS} is drawn block by block. */
    private static final double RADIUS_SCALE = 2;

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
        for (int i = 0; i < 8000 && by >= 0; i++) {
            if (by <= 255 && drawn.contains(key(bx >> 4, bz >> 4))) {
                int cell = access.cellAt(bx, by, bz);
                if (cell == Access.BELOW) {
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

    // ---------------------------------------------------------------- the recorded world

    /** The recorded blocks as a world the game's block renderers can read. */
    private static final class Access implements IBlockAccess {

        /** Below the lowest height kept: solid ground. */
        static final int BELOW = -1;
        private static final ChunkBlocks NONE = new ChunkBlocks(0, -1, new int[0], null, null, null);

        final BlockStore store;
        private final Map<Long, ChunkBlocks> chunks = new HashMap<>();
        private BiomeGenBase biome;
        private int lastX, lastZ;

        Access(BlockStore store) {
            this.store = store;
        }

        /** Chunks are read again each frame: they may have changed. */
        void forget() {
            chunks.clear();
        }

        ChunkBlocks chunk(int cx, int cz) {
            long key = key(cx, cz);
            ChunkBlocks blocks = chunks.get(key);
            if (blocks == null) {
                try {
                    blocks = store.time(cx, cz) == 0 ? null : store.chunk(cx, cz);
                } catch (RuntimeException e) {
                    blocks = null;
                }
                chunks.put(key, blocks == null ? NONE : blocks);
            }
            return blocks == NONE ? null : blocks;
        }

        /** The cell of a block as recorded ({@link ChunkBlocks}), open sky where nothing is known, BELOW under it. */
        int recorded(int x, int y, int z) {
            if (y < 0) {
                return BELOW;
            }
            if (y > 255) {
                return ChunkBlocks.OPEN_SKY;
            }
            ChunkBlocks blocks = chunk(x >> 4, z >> 4);
            if (blocks == null || y > blocks.yMax) {
                return ChunkBlocks.OPEN_SKY;
            }
            if (y < blocks.yMin) {
                return BELOW;
            }
            return blocks.cell(x & 15, y, z & 15);
        }

        int cellAt(int x, int y, int z) {
            return recorded(x, y, z);
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            int cell = cellAt(x, y, z);
            if (cell == BELOW) {
                return Blocks.stone;
            }
            Block block = Block.getBlockById(ChunkBlocks.blockId(cell));
            return block == null ? Blocks.air : block;
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return null;
        }

        @Override
        public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minBlockLight) {
            int cell = cellAt(x, y, z);
            if (cell == BELOW) {
                return minBlockLight << 4;
            }
            return ChunkBlocks.skyLight(cell) << 20 | Math.max(ChunkBlocks.blockLight(cell), minBlockLight) << 4;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            int cell = cellAt(x, y, z);
            return cell == BELOW ? 0 : ChunkBlocks.meta(cell);
        }

        @Override
        public int isBlockProvidingPowerTo(int x, int y, int z, int direction) {
            return 0;
        }

        @Override
        public boolean isAirBlock(int x, int y, int z) {
            Block block = getBlock(x, y, z);
            try {
                return block.isAir(this, x, y, z);
            } catch (RuntimeException e) {
                return block == Blocks.air;
            }
        }

        @Override
        public BiomeGenBase getBiomeGenForCoords(int x, int z) {
            lastX = x;
            lastZ = z;
            if (biome == null) {
                try {
                    biome = new ColumnBiome(this);
                } catch (Throwable t) {
                    biome = BiomeGenBase.plains;
                }
            }
            return biome;
        }

        @Override
        public int getHeight() {
            return 256;
        }

        @Override
        public boolean extendedLevelsInChunkCache() {
            return false;
        }

        @Override
        public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean otherwise) {
            if (y < 0 || y > 255) {
                return otherwise;
            }
            try {
                return getBlock(x, y, z).isSideSolid(this, x, y, z, side);
            } catch (RuntimeException e) {
                return otherwise;
            }
        }

        int color(int x, int z, int kind, int otherwise) {
            ChunkBlocks blocks = chunk(x >> 4, z >> 4);
            if (blocks == null) {
                return otherwise;
            }
            int[] colors = kind == 0 ? blocks.grass : kind == 1 ? blocks.foliage : blocks.water;
            return colors == null ? otherwise : colors[(z & 15) * 16 + (x & 15)];
        }
    }

    /** One biome for the whole recorded world: its colors are those recorded for each column. */
    private static final class ColumnBiome extends BiomeGenBase {

        private final Access access;

        ColumnBiome(Access access) {
            super(0, false);
            this.access = access;
        }

        @Override
        public int getBiomeGrassColor(int x, int y, int z) {
            return access.color(x, z, 0, 0x7FB238);
        }

        @Override
        public int getBiomeFoliageColor(int x, int y, int z) {
            return access.color(x, z, 1, 0x48B518);
        }

        @Override
        public int getWaterColorMultiplier() {
            return access.color(access.lastX, access.lastZ, 2, 0xFFFFFF);
        }
    }
}
