package WayFarMap.client.map.iso;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.world.IBlockAccess;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;

/** Captures the blocks that require game renderers, in bounded steps on the render thread. */
final class FreeViewSpecials {

    /** Quads of the blocks for the game's renderers handed to the card at once (a list each). */
    private static final int SPECIAL_PART_INTS = 8192 * 4 * FreeMesher.INTS;
    /** The lists of a chunk's blocks drawn their own way: recorded models (2 passes), the game's renderers (2). */
    private static final int SPECIAL_LISTS = 4;

    private final FreeView owner;

    FreeViewSpecials(FreeView owner) {
        this.owner = owner;
    }

    Job start(FreeView.Near near) {
        return new Job(near);
    }

    /** Recorded models and game renderers each have two passes over the same immutable build. */
    static boolean inList(int cell, int list) {
        return ((cell & FreeMesher.SPECIAL_MODEL) != 0) == (list < 2);
    }

    static IBlockAccess accessFor(IBlockAccess original, Block block, int x, int y, int z) {
        if (block != Blocks.lever) return original;
        return new LeverAccess(original, x, y, z, "vazkii.botania.common.block.BlockFloatingSpecialFlower", Blocks.air);
    }

    /** What one part's blocks drew, taken from the tessellator by texture (0: the block atlas). */
    private static final class Taken implements ModelQuads.Sink {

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
            if (!ModelRecorder.take(tessellator, target) && !failed) {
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

    /**
     * The blocks the game draws in its own ways, drawn by its renderers on the render thread: as many each frame as
     * its time allows, going on the next frame where it stopped (a chunk of thousands of them took whole seconds of
     * one frame).
     */
    final class Job {

        final FreeView.Near near;
        final FreeView.Build build;
        final FreeAccess own;
        final Taken[] taken = new Taken[SPECIAL_LISTS];
        final RenderBlocks renderBlocks;
        final int ox, oz;
        /** The part being drawn and the next of its blocks. */
        int list, next;
        boolean texturesLoaded;
        /** All its blocks drawn: their lists being made. */
        boolean drawn;

        Job(FreeView.Near near) {
            this.near = near;
            this.build = near.pending;
            // Read from the chunks the drawing was made from: nothing read from the store here.
            own = new FreeAccess(owner.session.store, owner.session.pipeline.inMemory, false);
            if (build.around3 != null) {
                for (int i = 0; i < 9; i++) {
                    own.preset(near.cx + i % 3 - 1, near.cz + i / 3 - 1, build.around3[i]);
                }
                build.around3 = null;
            }
            // Their tile entities from the game's world where it has the same blocks (see FreeAccess#live).
            net.minecraft.world.World game = Minecraft.getMinecraft().theWorld;
            own.live = game != null && game.provider.dimensionId == owner.session.dimension ? game : null;
            renderBlocks = new RenderBlocks(own);
            ox = near.cx << 4;
            oz = near.cz << 4;
            for (int i = 0; i < SPECIAL_LISTS; i++) {
                taken[i] = new Taken();
            }
        }

        /** Still wanted: not dropped nor drawn again meanwhile. */
        boolean wanted() {
            return near.pending == build && owner.session.nears.get(FreeView.key(near.cx, near.cz)) == near;
        }

        /** Draws blocks until the deadline (one at least); true once all are. */
        boolean step(long deadline) {
            FreeAccess saved = owner.session.access;
            owner.session.access = own;
            int worldPass = RenderPass.world();
            Tessellator tessellator = Tessellator.instance;
            try {
                if (!texturesLoaded) {
                    texturesLoaded = true;
                    ModelQuads.loadTextures(own.chunk(near.cx, near.cz));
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
                            int cell = build.specials[next];
                            if (!inList(cell, list)) {
                                continue;
                            }
                            if (!first && System.nanoTime() > deadline) {
                                return false;
                            }
                            first = false;
                            drawSpecial(cell, pass, models, recorded, into, tessellator);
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
                owner.session.access = saved;
            }
        }

        private void drawSpecial(int cell, int pass, boolean models, ChunkBlocks recorded, Taken into,
            Tessellator tessellator) {
            int x = ox + (cell & 15), z = oz + (cell >> 4 & 15), y = cell >> 8 & 255;
            boolean texturesOnly = (cell & FreeMesher.SPECIAL_TEXTURES_ONLY) != 0;
            Block block = own.getBlock(x, y, z);
            if (block == null || block == Blocks.air || FreeViewDiagnostics.hiddenKinds.contains(block)) {
                return;
            }
            // Drawn from its tile entity: the model the game made of it, if it was recorded.
            int model = !models || recorded == null || y < recorded.yMin || y > recorded.yMax ? -1
                : recorded.model(ChunkBlocks.index(cell & 15, y, cell >> 4 & 15, recorded.yMin));
            if (models && model < 0) {
                return;
            }
            if (pass == 0) {
                FreeViewDiagnostics.seen(block, models, x, y, z);
            }
            if (!TessGuard.drawing(tessellator)) {
                tessellator.startDrawingQuads();
            }
            // As the chunk's drawing has it, whatever the block before left: a renderer that moved the translation
            // shifted every block after it (buildings floating where nothing is).
            tessellator.setTranslation(-ox, 0, -oz);
            if (model >= 0) {
                try {
                    ModelQuads.draw(tessellator, recorded, model, pass, x, y, z, own, texturesOnly, into);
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
            int brokenBefore = owner.session.broken.size();
            drawWithMatrix(tessellator, block, x, y, z, pass);
            if (owner.session.broken.size() != brokenBefore) {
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
            IBlockAccess previous = renderBlocks.blockAccess;
            GL11.glPushMatrix();
            try {
                renderBlocks.blockAccess = accessFor(previous, block, x, y, z);
                drawBlock(renderBlocks, tessellator, block, x, y, z, pass);
            } finally {
                renderBlocks.blockAccess = previous;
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
                        int list = owner.compile(ints.data, listsFrom, to, FreeMesher.INTS, true);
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
                int mesh = owner.compile(all, 0, all.length, FreeMesher.INTS, true);
                if (mesh >= 0) {
                    FreeView.deleteList(build.translucent);
                    build.translucent = mesh;
                    build.keptTranslucent = all;
                }
            }
            int parts = 0;
            for (int i = 0; i < SPECIAL_LISTS; i++) {
                parts |= special[i] != null ? 1 << i : 0;
            }
            owner.finish(near, special, parts, listsBytes + 256);
            return true;
        }

        /** Its lists made so far, when it is dropped before shown. */
        void drop() {
            FreeView.deleteSpecials(special);
        }
    }

    /** Ends the tessellator's drawing, nothing in it drawn. */
    private static void discardAll(Tessellator tessellator) {
        if (TessGuard.drawing(tessellator)) {
            ModelRecorder.end(tessellator);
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
        if (!owner.session.broken.contains(block)) {
            try {
                int type = block.getRenderType();
                if (type >= 0 && renderBlocks.renderBlockByRenderType(block, x, y, z)) {
                    return true;
                }
                // Nothing drawn: on purpose, or the block is drawn by its tile entity, which the map doesn't have.
                boolean byTileEntity = type == 22 || type < 0 || type > 41;
                boolean box = pass == 0 && byTileEntity
                    && FreeBlocks.makesTileEntity(block, owner.session.access.getBlockMetadata(x, y, z));
                if (box) {
                    // Its tile entity there and drawing nothing of its own (a formed multiblock's hidden part, as
                    // Thaumcraft's alchemical furnace's, whose box hid the model): nothing, as the game draws it.
                    net.minecraft.tileentity.TileEntity te = owner.session.access.getTileEntity(x, y, z);
                    if (te != null && !net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance
                        .hasSpecialRenderer(te)) {
                        box = false;
                    }
                }
                if (box) {
                    ViewLog.once(
                        "box " + block,
                        "AS_BOX",
                        ViewLog.block(block, owner.session.access.getBlockMetadata(x, y, z)) + " at "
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
                owner.session.broken.add(block);
                WayFarMap.LOG.debug("Free 3D view: {} is drawn as a box", block.getUnlocalizedName(), t);
                ViewLog.once(
                    "failed " + block,
                    "RENDERER_FAILED",
                    ViewLog.block(block, owner.session.access.getBlockMetadata(x, y, z)) + " at "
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
        int meta = owner.session.access.getBlockMetadata(x, y, z);
        renderBlocks.enableAO = false;
        try {
            block.setBlockBoundsBasedOnState(owner.session.access, x, y, z);
            renderBlocks.setRenderBoundsFromBlock(block);
        } catch (Throwable t) {
            renderBlocks.setRenderBounds(0, 0, 0, 1, 1, 1);
        }
        boolean any = false;
        for (int side = 0; side < 6; side++) {
            int[] n = FreeMesher.NEXT[side];
            try {
                if (owner.session.access.getBlock(x + n[0], y + n[1], z + n[2])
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
            tessellator
                .setBrightness(owner.session.access.getLightBrightnessForSkyBlocks(x + n[0], y + n[1], z + n[2], 0));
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

}
