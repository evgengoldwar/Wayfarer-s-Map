package WayFarMap.client.map.iso;

import java.nio.ByteOrder;
import java.util.Arrays;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockLiquid;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

/**
 * Builds the free 3D view's drawing of a chunk up close, off the render thread: its cubes (stone, ores, logs, leaves,
 * glass), water and snow layers, with the game's smooth light and shading of corners, into vertex arrays the render
 * thread only hands to the graphics card. Blocks the game draws in its own ways (plants, torches, stairs, machines)
 * are listed for the render thread to draw with the game's renderers.
 * <p>
 * A vertex is {@link #INTS} ints: x, y, z, u, v (floats), color (RGBA bytes), light (block, sky: shorts as the game's
 * light map coordinates). Positions are in blocks from the chunk's corner (x, z), heights as in the world.
 */
final class FreeMesher {

    static final int INTS = 7;
    static final boolean LITTLE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    /** Shading of the sides by their direction, as the game's: bottom, top, north, south, west, east. */
    static final float[] SHADE = { 0.5f, 1f, 0.8f, 0.8f, 0.6f, 0.6f };
    static final int[][] NEXT = { { 0, -1, 0 }, { 0, 1, 0 }, { 0, 0, -1 }, { 0, 0, 1 }, { -1, 0, 0 }, { 1, 0, 0 } };
    /**
     * The corners of each side in the order the game draws them, with their texture corner: x, y, z (0 or 1), u, v (0
     * for the icon's min, 1 for its max).
     */
    private static final int[][][] CORNERS = {
        { { 0, 0, 1, 0, 1 }, { 0, 0, 0, 0, 0 }, { 1, 0, 0, 1, 0 }, { 1, 0, 1, 1, 1 } },
        { { 1, 1, 1, 1, 1 }, { 1, 1, 0, 1, 0 }, { 0, 1, 0, 0, 0 }, { 0, 1, 1, 0, 1 } },
        { { 0, 1, 0, 1, 0 }, { 1, 1, 0, 0, 0 }, { 1, 0, 0, 0, 1 }, { 0, 0, 0, 1, 1 } },
        { { 0, 1, 1, 0, 0 }, { 0, 0, 1, 0, 1 }, { 1, 0, 1, 1, 1 }, { 1, 1, 1, 1, 0 } },
        { { 0, 1, 1, 1, 0 }, { 0, 1, 0, 0, 0 }, { 0, 0, 0, 0, 1 }, { 0, 0, 1, 1, 1 } },
        { { 1, 0, 1, 0, 1 }, { 1, 0, 0, 1, 1 }, { 1, 1, 0, 1, 0 }, { 1, 1, 1, 0, 0 } } };
    /** How dark a corner gets with 0..3 whole blocks around it, as the game's smooth light. */
    private static final float[] OCCLUSION = { 1f, 0.8f, 0.65f, 0.5f };

    /** A growing list of ints. */
    static final class Ints {

        int[] data = new int[4096];
        int size;

        void add(int v) {
            if (size == data.length) {
                data = Arrays.copyOf(data, size * 2);
            }
            data[size++] = v;
        }

        void clear() {
            size = 0;
        }

        int[] copy() {
            return Arrays.copyOf(data, size);
        }
    }

    /** What is built of a chunk. */
    static final class Result {

        int cx, cz;
        long time, around;
        int[] opaque, translucent;
        /** Local x | z << 4 | y << 8, plus the render-thread flags above the coordinate bits. */
        int[] specials;
        FreeColumns columns;
        /** The chunk and the ones around it as built from (x + 1 + (z + 1) * 3), for the game's renderers. */
        ChunkBlocks[] around3 = new ChunkBlocks[9];
        int generation;
        /** Quads of recorded models drawn, and left out as covered (for the log). */
        int modelQuads, hiddenQuads;
    }

    private final FreeAccess access;
    private final Ints opaque = new Ints(), translucent = new Ints(), specials = new Ints();
    private int modelQuads, hiddenQuads;
    private int ox, oz;
    /** Whether {@link #build} makes the chunk's columns too (not if they are made already as they are). */
    boolean makeColumns = true;

    FreeMesher(FreeAccess access) {
        this.access = access;
    }

    static int rgba(int r, int g, int b, int a) {
        return LITTLE ? a << 24 | b << 16 | g << 8 | r : r << 24 | g << 16 | b << 8 | a;
    }

    /** Light map coordinates of block and sky light levels (0..15, fractions for averages). */
    static int light(float block, float sky) {
        int s = Math.round(block * 16), t = Math.round(sky * 16);
        return LITTLE ? (s & 0xFFFF) | t << 16 : s << 16 | (t & 0xFFFF);
    }

    /**
     * A vertex's light (as {@link #light} or the game's tessellator gives it) with the layer of what it lies on
     * ({@link BlockModels#layerOverlays}) in the block light's coordinate, from 256 up: the map's shader takes it out
     * and draws the vertex that many hairs nearer.
     */
    static int layered(int light, int layer) {
        if (layer <= 0) {
            return light;
        }
        if (LITTLE) {
            return light & 0xFFFF0000 | Math.min(light & 0xFFFF, 255) | layer << 8;
        }
        return Math.min(light >>> 16, 255) << 16 | layer << 24 | light & 0xFFFF;
    }

    /** The light without its layer ({@link #layered}), for drawing without the map's shader. */
    static int unlayered(int light) {
        return LITTLE ? light & 0xFFFF00FF : light & 0x00FFFFFF;
    }

    /** Times of the chunks next to it, as the access reads them (strict: all known). */
    static long around(FreeAccess access, int cx, int cz) {
        long h = 17;
        h = h * 31 + access.time(cx - 1, cz);
        h = h * 31 + access.time(cx + 1, cz);
        h = h * 31 + access.time(cx, cz - 1);
        h = h * 31 + access.time(cx, cz + 1);
        return h;
    }

    /** Times of the chunks next to it: the drawing depends on them (which sides show, light). */
    static long around(BlockStore store, int cx, int cz) {
        long h = 17;
        h = h * 31 + store.time(cx - 1, cz);
        h = h * 31 + store.time(cx + 1, cz);
        h = h * 31 + store.time(cx, cz - 1);
        h = h * 31 + store.time(cx, cz + 1);
        return h;
    }

    Result build(int cx, int cz) {
        Result result = new Result();
        result.cx = cx;
        result.cz = cz;
        result.time = access.time(cx, cz);
        result.around = around(access, cx, cz);
        access.limit(48);
        ChunkBlocks blocks = access.chunk(cx, cz);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                result.around3[(dz + 1) * 3 + dx + 1] = dx == 0 && dz == 0 ? blocks : access.chunk(cx + dx, cz + dz);
            }
        }
        opaque.clear();
        modelQuads = 0;
        hiddenQuads = 0;
        translucent.clear();
        specials.clear();
        if (blocks != null) {
            ox = cx << 4;
            oz = cz << 4;
            for (int y = blocks.yMin; y <= blocks.yMax; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int cell = blocks.cell(x, y, z);
                        int key = blocks.metas == null ? FreeBlocks.key(cell)
                            : ChunkBlocks.blockId(cell)
                                | blocks.wholeMeta(ChunkBlocks.index(x, y, z, blocks.yMin)) << 16;
                        if ((key & 0xFFFF) == 0) {
                            continue;
                        }
                        switch (FreeBlocks.draw(key)) {
                            case FreeBlocks.DRAW_CUBE:
                                if (!enclosedCube(blocks, x, y, z)) {
                                    cube(key, ox + x, y, oz + z);
                                }
                                break;
                            case FreeBlocks.DRAW_LIQUID:
                                liquid(key, ox + x, y, oz + z);
                                break;
                            case FreeBlocks.DRAW_SNOW:
                                snow(key, ox + x, y, oz + z);
                                break;
                            case FreeBlocks.DRAW_SPECIAL: {
                                int index = ChunkBlocks.index(x, y, z, blocks.yMin);
                                if (ChunkBlocks.deep(blocks.cells, index)) {
                                    // Deep inside blocks: nothing of it can be seen.
                                    break;
                                }
                                // Its recorded model here; the render thread only draws what needs the game's
                                // renderers or textures of their own.
                                int model = blocks.model(index);
                                if (model >= 0) {
                                    int flags = model(blocks, model, ox + x, y, oz + z);
                                    if (flags != 0) {
                                        specials.add(x | z << 4 | y << 8 | flags);
                                    }
                                } else if (blocks.modelsPending && FreeBlocks.tileEntity(key)) {
                                    // Its model is still to be made: a cube meanwhile, not the game's renderer on
                                    // the render thread (a chunk of thousands of them stalled the game). Not one
                                    // without a tile entity, which never has a model: the top of Thaumcraft's
                                    // infusion pillar, drawn as nothing, stood there as a cube.
                                    cube(key, ox + x, y, oz + z);
                                } else {
                                    specials.add(x | z << 4 | y << 8);
                                }
                                break;
                            }
                            default:
                                break;
                        }
                    }
                }
            }
            edgeWalls(blocks, cx, cz);
            if (makeColumns) {
                result.columns = FreeColumns.build(access, blocks, cx, cz, result.time);
            }
        }
        result.opaque = opaque.copy();
        result.translucent = translucent.copy();
        result.specials = specials.copy();
        result.modelQuads = modelQuads;
        result.hiddenQuads = hiddenQuads;
        return result;
    }

    // ---------------------------------------------------------------- recorded models

    /** In {@link Result#specials}: the render thread draws the recorded model instead of the game renderer. */
    static final int SPECIAL_MODEL = 1 << 17;
    /** Of that model only the quads with their own textures are left to draw. */
    static final int SPECIAL_TEXTURES_ONLY = 1 << 16;
    private final float[] modelPos = new float[12];

    /**
     * A block's recorded model, its quads of the block atlas: lit as recorded, at least as the place each faces.
     * Returns the flags for the render thread, or zero when there is nothing left for it.
     */
    private int model(ChunkBlocks blocks, int model, int x, int y, int z) {
        IIcon[] icons = ModelQuads.icons(blocks);
        if (icons == null) {
            return SPECIAL_MODEL;
        }
        int[] data = blocks.modelData;
        float[] p = modelPos;
        boolean missingIcon = false;
        long[] covers = ModelQuads.covers(blocks, icons);
        quartered = 0;
        int end = blocks.quadsTo(model);
        for (int q = blocks.quadsFrom(model); q + BlockModels.QUAD <= end; q += BlockModels.QUAD) {
            int head = data[q];
            int index = head & 0xFFFFFF;
            if (index >= icons.length || icons[index] == null) {
                missingIcon = true;
                continue;
            }
            if (TessGuard.wild(data, q)) {
                // Drawn far from its block when it was taken: not part of it.
                continue;
            }
            int side = ModelQuads.sideOf(data, q);
            if (covers != null && hidden(blocks, covers, data, q, side, x - ox, y, z - oz) || seam(side, x, y, z)) {
                hiddenQuads++;
                continue;
            }
            modelQuads++;
            IIcon icon = connected(icons[index], side, x, y, z);
            // Recorded in the see-through pass but solid (a stone shape of a block that can also be of glass): with
            // the solid blocks. See-through quads are drawn without depth, so its far sides showed through.
            Ints target = (head >>> 24) == 1 && !solid(data, q, icon) ? translucent : opaque;
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c * 3] = ModelQuads.unpos(data[b] >> 16);
                p[c * 3 + 1] = ModelQuads.unpos(data[b]);
                p[c * 3 + 2] = ModelQuads.unpos(data[b + 1] >> 16);
            }
            float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
            float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
            float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            int fx = 0, fy = 0, fz = 0;
            if (Math.abs(nx) >= Math.abs(ny) && Math.abs(nx) >= Math.abs(nz)) {
                fx = nx > 0 ? 1 : -1;
            } else if (Math.abs(ny) >= Math.abs(nz)) {
                fy = ny > 0 ? 1 : -1;
            } else {
                fz = nz > 0 ? 1 : -1;
            }
            float cx = (p[0] + p[3] + p[6] + p[9]) / 4, cy = (p[1] + p[4] + p[7] + p[10]) / 4,
                cz = (p[2] + p[5] + p[8] + p[11]) / 4;
            // As the game reads it: the next of a row of stairs lends the light round it, not its own (none).
            int around = access.light(
                x + (int) Math.floor(cx + fx * 0.51f),
                y + (int) Math.floor(cy + fy * 0.51f),
                z + (int) Math.floor(cz + fz * 0.51f));
            int skyAround = around < 0 ? 0 : around >> 4;
            int blockAround = around < 0 ? 0 : around & 15;
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                int recorded = data[b + 2];
                int sky = Math.max(recorded >> 4 & 15, skyAround), blockLight = Math.max(recorded & 15, blockAround);
                int color = data[b + 3];
                int layer = ModelQuads.layer(recorded);
                corner(
                    c,
                    x - ox + p[c * 3],
                    y + p[c * 3 + 1],
                    z - oz + p[c * 3 + 2],
                    ModelQuads.unuv(data[b + 1]),
                    ModelQuads.unuv(data[b + 2] >>> 16),
                    rgba(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24),
                    layered(light(blockLight, sky), layer));
            }
            quad(target, icon, side, x, y, z);
            tiles = null;
        }
        // ModelQuads.icons leaves every non-atlas entry null. Atlas-only models need no second scan.
        return missingIcon && ModelQuads.hasTextures(blocks, model) ? SPECIAL_MODEL | SPECIAL_TEXTURES_ONLY : 0;
    }

    /**
     * A model quad's icon as the game draws it at x y z: joined to the glass beside it. The model was recorded for the
     * block alone, so a side of connected glass (bartworks', for one) carried its frame all round and a patch of it
     * showed a grid where the game shows one pane. Only a quad flat on a side of its block, with the block's own icon
     * or a connected-texture tile of it, is swapped.
     */
    private IIcon connected(IIcon icon, int side, int x, int y, int z) {
        if (icon == null || !ConnectedTextures.available()) {
            return icon;
        }
        if (side < 0) {
            return icon;
        }
        Block block = access.getBlock(x, y, z);
        if (block == null) {
            return icon;
        }
        IIcon own;
        try {
            own = block.getIcon(access, x, y, z, side);
        } catch (Throwable t) {
            return icon;
        }
        if (own == null || own != icon && !ConnectedTextures.isTile(icon)) {
            return icon;
        }
        IIcon joined = ConnectedTextures.icon(own, block, access, x, y, z, side, compactOut);
        tiles = compactOut[0];
        return joined;
    }

    /**
     * Whether a quad of a model lies on a side of its block against the same block, and the block says that side is not
     * drawn there (the game asks it the same): two panes of the same glass show no face between them. The models of
     * mods' glass are recorded for a block alone, with all six sides; drawn as they were, a patch of glass showed every
     * inner face through its top (a grid, and glass far hazier than in the game).
     */
    private boolean seam(int side, int x, int y, int z) {
        if (side < 0) {
            return false;
        }
        int nx = x + NEXT[side][0], ny = y + NEXT[side][1], nz = z + NEXT[side][2];
        int self = access.cell(x, y, z), next = access.cell(nx, ny, nz);
        if (self == FreeAccess.BELOW || next == FreeAccess.BELOW
            || ChunkBlocks.blockId(self) != ChunkBlocks.blockId(next)) {
            return false;
        }
        Block block = Block.getBlockById(ChunkBlocks.blockId(self));
        if (block == null) {
            return false;
        }
        int selfKey = keyAt(self, x, y, z);
        if (selfKey != keyAt(next, nx, ny, nz)) {
            return false;
        }
        if (!FreeBlocks.opaque(selfKey) && seeThroughJoins(block)) {
            return true;
        }
        try {
            return !block.shouldSideBeRendered(access, nx, ny, nz, side);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Whether two of this see-through block side by side (same block, same metadata) show no face between them, as
     * the game draws glass: its own answer ({@code shouldSideBeRendered}) is not to be trusted with Angelica, which
     * culls such faces in its own renderer (stained glass asked so still drew every face between panes). Not leaves:
     * fancy leaves show the leaves behind them.
     */
    private static boolean seeThroughJoins(Block block) {
        try {
            return !(block instanceof net.minecraft.block.BlockLeavesBase)
                && block.getMaterial() != net.minecraft.block.material.Material.leaves;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Whether a quad of a model lies on a side of its block, against a block that covers it there: a whole cube, a
     * block deep inside others, or a model whose quads on the side facing it take all the quad's place.
     */
    private boolean hidden(ChunkBlocks blocks, long[] covers, int[] data, int q, int side, int lx, int y, int lz) {
        if (side < 0) {
            return false;
        }
        int nx = lx + NEXT[side][0], ny = y + NEXT[side][1], nz = lz + NEXT[side][2];
        int cell = access.cell(ox + nx, ny, oz + nz);
        if (cell == FreeAccess.BELOW) {
            return true;
        }
        int key = keyAt(cell, ox + nx, ny, oz + nz);
        if ((key & 0xFFFF) == 0) {
            return false;
        }
        if (FreeBlocks.opaque(key)) {
            return true;
        }
        if (nx < 0 || nx > 15
            || nz < 0
            || nz > 15
            || ny < blocks.yMin
            || ny > blocks.yMax
            || FreeBlocks.draw(key) != FreeBlocks.DRAW_SPECIAL) {
            return false;
        }
        int index = ChunkBlocks.index(nx, ny, nz, blocks.yMin);
        if (ChunkBlocks.deep(blocks.cells, index)) {
            // Not drawn at all: what is behind it can't be seen either.
            return true;
        }
        int other = blocks.model(index);
        if (other < 0) {
            return false;
        }
        return ModelQuads.covered(covers, blocks.shape(other), side ^ 1, data, q);
    }

    // ---------------------------------------------------------------- cubes

    /** Full id and metadata for face comparisons, without the cell's packed lighting bits. */
    private int keyAt(int cell, int x, int y, int z) {
        int id = ChunkBlocks.blockId(cell);
        if (id == 0) {
            return 0;
        }
        ChunkBlocks blocks = access.chunk(x >> 4, z >> 4);
        return blocks == null || blocks.metas == null ? FreeBlocks.key(cell)
            : id | blocks.wholeMeta(ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin)) << 16;
    }

    private boolean opaqueAt(int x, int y, int z) {
        int cell = access.cell(x, y, z);
        return cell == FreeAccess.BELOW || FreeBlocks.opaque(keyAt(cell, x, y, z));
    }

    /** Same six opaque-neighbour tests as cube, restricted to packed metadata within a section. */
    static boolean enclosedCube(ChunkBlocks blocks, int x, int y, int z) {
        return blocks.metas == null && (y & 15) != 0
            && (y & 15) != 15
            && ChunkBlocks.closedIn(blocks.cells, ChunkBlocks.index(x, y, z, blocks.yMin));
    }

    private void cube(int key, int x, int y, int z) {
        quartered = 0;
        Block block = Block.getBlockById(key & 0xFFFF);
        if (block == null) {
            return;
        }
        boolean selfOpaque = FreeBlocks.opaque(key);
        int color;
        try {
            color = block.colorMultiplier(access, x, y, z);
        } catch (Throwable t) {
            color = 0xFFFFFF;
        }
        boolean translucentPass;
        try {
            translucentPass = block.getRenderBlockPass() == 1;
        } catch (Throwable t) {
            translucentPass = false;
        }
        Ints target = translucentPass ? translucent : opaque;
        boolean grass = block == Blocks.grass;
        for (int side = 0; side < 6; side++) {
            int nx = x + NEXT[side][0], ny = y + NEXT[side][1], nz = z + NEXT[side][2];
            int next = access.cell(nx, ny, nz);
            if (next == FreeAccess.BELOW) {
                continue;
            }
            int nextKey = keyAt(next, nx, ny, nz);
            if (FreeBlocks.opaque(nextKey)) {
                continue;
            }
            if (!selfOpaque && (ChunkBlocks.blockId(next) != (key & 0xFFFF) || nextKey == key)) {
                if (nextKey == key && seeThroughJoins(block)) {
                    continue;
                }
                try {
                    if (!block.shouldSideBeRendered(access, nx, ny, nz, side)) {
                        continue;
                    }
                } catch (Throwable ignored) {}
            }
            IIcon icon;
            try {
                icon = block.getIcon(access, x, y, z, side);
            } catch (Throwable t) {
                icon = FreeBlocks.icon(key, side);
            }
            if (icon == null) {
                continue;
            }
            // As the game draws it: glass joined to its neighbours, not framed block by block.
            icon = ConnectedTextures.icon(icon, block, access, x, y, z, side, compactOut);
            if (compactOut[0] != null) {
                tiles = compactOut[0];
                face(target, x, y, z, side, icon, color, 0, 1);
                tiles = null;
            } else if (grass && side >= 2) {
                face(target, x, y, z, side, icon, 0xFFFFFF, 0, 1);
                if (RenderBlocks.fancyGrass && "grass_side".equals(icon.getIconName())) {
                    face(target, x, y, z, side, BlockGrass.getIconSideOverlay(), color, 0, 1);
                }
            } else {
                face(target, x, y, z, side, icon, color, 0, 1);
            }
        }
    }

    /**
     * One side of the block at (x, y, z) in the world, from height {@code y0} to {@code y1} of the block (0..1, for
     * the sides of a snow layer), lit smoothly by the places in front of it.
     */
    private void face(Ints target, int x, int y, int z, int side, IIcon icon, int color, float y0, float y1) {
        int[] n = NEXT[side];
        int fx = x + n[0], fy = y + n[1], fz = z + n[2];
        int front = access.cell(fx, fy, fz);
        float frontSky = front == FreeAccess.BELOW ? 0 : ChunkBlocks.skyLight(front);
        float frontBlock = front == FreeAccess.BELOW ? 0 : ChunkBlocks.blockLight(front);
        float shade = SHADE[side];
        float r = (color >> 16 & 255) / 255f * shade, g = (color >> 8 & 255) / 255f * shade,
            b = (color & 255) / 255f * shade;
        boolean partial = y0 != 0 || y1 != 1;
        int axis = n[0] != 0 ? 0 : n[1] != 0 ? 1 : 2;
        int c = 0;
        for (int[] corner : CORNERS[side]) {
            // The places around the corner in front of the side: two beside it and the one diagonal.
            int ax = corner[0] == 0 ? -1 : 1, ay = corner[1] == 0 ? -1 : 1, az = corner[2] == 0 ? -1 : 1;
            int e1x = fx, e1y = fy, e1z = fz, e2x = fx, e2y = fy, e2z = fz;
            if (axis == 0) {
                e1y += ay;
                e2z += az;
            } else if (axis == 1) {
                e1x += ax;
                e2z += az;
            } else {
                e1x += ax;
                e2y += ay;
            }
            int c1 = access.cell(e1x, e1y, e1z), c2 = access.cell(e2x, e2y, e2z);
            boolean o1 = c1 == FreeAccess.BELOW || FreeBlocks.opaque(FreeBlocks.key(c1));
            boolean o2 = c2 == FreeAccess.BELOW || FreeBlocks.opaque(FreeBlocks.key(c2));
            int c3;
            boolean o3;
            if (o1 && o2) {
                c3 = FreeAccess.BELOW;
                o3 = true;
            } else {
                c3 = access.cell(e1x + e2x - fx, e1y + e2y - fy, e1z + e2z - fz);
                o3 = c3 == FreeAccess.BELOW || FreeBlocks.opaque(FreeBlocks.key(c3));
            }
            float sky = frontSky, blockLight = frontBlock;
            int lit = 1;
            if (!o1) {
                sky += ChunkBlocks.skyLight(c1);
                blockLight += ChunkBlocks.blockLight(c1);
                lit++;
            }
            if (!o2) {
                sky += ChunkBlocks.skyLight(c2);
                blockLight += ChunkBlocks.blockLight(c2);
                lit++;
            }
            if (!o3) {
                sky += ChunkBlocks.skyLight(c3);
                blockLight += ChunkBlocks.blockLight(c3);
                lit++;
            }
            float ao = OCCLUSION[(o1 ? 1 : 0) + (o2 ? 1 : 0) + (o3 && !(o1 && o2) ? 1 : 0) + (o1 && o2 ? 1 : 0)];
            float cy = corner[1] == 0 ? y0 : y1;
            float u = corner[3];
            float v = corner[4];
            if (partial && side >= 2) {
                // A side lower than a block: the lower part of the texture, as the game draws it.
                v = 1 - cy;
            }
            corner(
                c++,
                x - ox + corner[0],
                y + cy,
                z - oz + corner[2],
                u,
                v,
                rgba(clamp(r * ao), clamp(g * ao), clamp(b * ao), 255),
                light(blockLight / lit, sky / lit));
        }
        quad(target, icon, side, x, y, z);
    }

    // ---------------------------------------------------------------- quads, whole or in compact quarters

    /** The quad being made: corners' x y z (chunk-local), u v across the icon (0..1), color and light as packed. */
    private final float[] qPos = new float[12], qUv = new float[8];
    private final int[] qColor = new int[4], qLight = new int[4];
    /** The compact connected-texture tiles of the side being drawn (see {@link ConnectedTextures}); null if none. */
    private IIcon[] tiles;
    /**
     * The sides of the block being drawn whose face was drawn in compact quarters: the quads after it on that side
     * (GregTech's overlays on a joined casing) are drawn in the same quarters, the same triangles.
     */
    private int quartered;
    private final float[] fPos = new float[12], fUv = new float[8];
    private final int[] fColor = new int[4], fLight = new int[4];
    private final IIcon[][] compactOut = new IIcon[1][];

    private void corner(int c, float x, float y, float z, float u, float v, int color, int light) {
        qPos[c * 3] = x;
        qPos[c * 3 + 1] = y;
        qPos[c * 3 + 2] = z;
        qUv[c * 2] = u;
        qUv[c * 2 + 1] = v;
        qColor[c] = color;
        qLight[c] = light;
    }

    /**
     * The corner a quad is drawn from: the least by x, then y, then z (its winding kept). Quads with the same corners
     * then make the same two triangles: a GregTech overlay, drawn over its casing in the same place but from another
     * corner, was cut in two along the other diagonal, and half of it lost to the casing, the two sides' depths a hair
     * apart; drawn alike, the later one is on top, as in the game.
     */
    private static int firstCorner(float[] pos) {
        int first = 0;
        for (int c = 1; c < 4; c++) {
            float x = pos[c * 3], y = pos[c * 3 + 1], z = pos[c * 3 + 2];
            float fx = pos[first * 3], fy = pos[first * 3 + 1], fz = pos[first * 3 + 2];
            if (x < fx || x == fx && (y < fy || y == fy && z < fz)) {
                first = c;
            }
        }
        return first;
    }

    /**
     * The quad made by {@link #corner} on {@code side} of the block at x y z: whole on {@code icon}, or with compact
     * tiles in four quarters as the game draws it (Angelica's {@code CompactCtmQuadProcessor}). Each quarter is a
     * quarter of one tile, chosen by the same glass beside that corner of the side: none, the one across (u), the one
     * up or down (v), both and the one diagonal, or both without it. The quarters are of the quad as it lies in the
     * world, so their tiles follow the texture whatever way the side turns it.
     */
    private void quad(Ints target, IIcon icon, int side, int x, int y, int z) {
        boolean overQuarters = tiles == null && side >= 0 && (quartered & 1 << side) != 0;
        if (tiles == null && !overQuarters) {
            int first = firstCorner(qPos);
            for (int k = 0; k < 4; k++) {
                int c = (first + k) & 3;
                emit(
                    target,
                    icon,
                    qPos[c * 3],
                    qPos[c * 3 + 1],
                    qPos[c * 3 + 2],
                    qUv[c * 2],
                    qUv[c * 2 + 1],
                    qColor[c],
                    qLight[c]);
            }
            return;
        }
        if (overQuarters) {
            // Over a face drawn in quarters: in the same quarters, whole on its icon.
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 2; j++) {
                    quarter(target, icon, i * 0.5f, j * 0.5f);
                }
            }
            return;
        }
        quartered |= 1 << side;
        int[] n = NEXT[side];
        int normal = n[0] != 0 ? 0 : n[1] != 0 ? 1 : 2;
        int a = normal == 0 ? 1 : 0, b = normal == 2 ? 1 : 2;
        // Which of the side's two axes the texture runs across (u).
        float meanU = (qUv[0] + qUv[2] + qUv[4] + qUv[6]) / 4;
        float meanA = (qPos[a] + qPos[3 + a] + qPos[6 + a] + qPos[9 + a]) / 4;
        float meanB = (qPos[b] + qPos[3 + b] + qPos[6 + b] + qPos[9 + b]) / 4;
        float ca = 0, cb = 0;
        for (int c = 0; c < 4; c++) {
            ca += (qUv[c * 2] - meanU) * (qPos[c * 3 + a] - meanA);
            cb += (qUv[c * 2] - meanU) * (qPos[c * 3 + b] - meanB);
        }
        int across = Math.abs(ca) >= Math.abs(cb) ? a : b, upDown = across == a ? b : a;
        int self = keyAt(access.cell(x, y, z), x, y, z);
        float[] local = { x - ox, y, z - oz };
        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 2; j++) {
                float s0 = i * 0.5f, s1 = s0 + 0.5f, t0 = j * 0.5f, t1 = t0 + 0.5f;
                // The quarter's middle, in the block, gives the corner of the side it is at.
                float mid0 = lerp(qPos, 3, 0, (s0 + s1) / 2, (t0 + t1) / 2) - local[0];
                float mid1 = lerp(qPos, 3, 1, (s0 + s1) / 2, (t0 + t1) / 2) - local[1];
                float mid2 = lerp(qPos, 3, 2, (s0 + s1) / 2, (t0 + t1) / 2) - local[2];
                float[] mid = { mid0, mid1, mid2 };
                int[] dAcross = new int[3], dUp = new int[3];
                dAcross[across] = mid[across] < 0.5f ? -1 : 1;
                dUp[upDown] = mid[upDown] < 0.5f ? -1 : 1;
                boolean h = joins(self, x + dAcross[0], y + dAcross[1], z + dAcross[2], n);
                boolean v = joins(self, x + dUp[0], y + dUp[1], z + dUp[2], n);
                int tile;
                if (h && v) {
                    tile = joins(self, x + dAcross[0] + dUp[0], y + dAcross[1] + dUp[1], z + dAcross[2] + dUp[2], n) ? 1
                        : 4;
                } else {
                    tile = h ? 3 : v ? 2 : 0;
                }
                quarter(target, tiles[tile] != null ? tiles[tile] : icon, s0, t0);
            }
        }
    }

    /**
     * Whether the block beside (at nx ny nz) joins the side's texture: the same block of the same metadata, its own
     * side this way not covered by more of it (MCPatcher's default, no inner seams).
     */
    private boolean joins(int self, int nx, int ny, int nz, int[] n) {
        int next = access.cell(nx, ny, nz);
        if (next == FreeAccess.BELOW || keyAt(next, nx, ny, nz) != self) {
            return false;
        }
        int front = access.cell(nx + n[0], ny + n[1], nz + n[2]);
        return front == FreeAccess.BELOW || keyAt(front, nx + n[0], ny + n[1], nz + n[2]) != self;
    }

    /** Component {@code k} of corners {@code stride} apart, at s (corner 0 to 1) and t (corner 0 to 3). */
    /** The quarter of the quad made by {@link #corner} from s0 t0 (each 0 or 0.5), from its least corner. */
    private void quarter(Ints target, IIcon icon, float s0, float t0) {
        float s1 = s0 + 0.5f, t1 = t0 + 0.5f;
        float[] ss = { s0, s1, s1, s0 }, ts = { t0, t0, t1, t1 };
        for (int c = 0; c < 4; c++) {
            for (int k = 0; k < 3; k++) {
                fPos[c * 3 + k] = lerp(qPos, 3, k, ss[c], ts[c]);
            }
            fUv[c * 2] = lerp(qUv, 2, 0, ss[c], ts[c]);
            fUv[c * 2 + 1] = lerp(qUv, 2, 1, ss[c], ts[c]);
            fColor[c] = lerpPacked(qColor, ss[c], ts[c], 8);
            fLight[c] = lerpPacked(qLight, ss[c], ts[c], 16);
        }
        int first = firstCorner(fPos);
        for (int k = 0; k < 4; k++) {
            int c = (first + k) & 3;
            emit(
                target,
                icon,
                fPos[c * 3],
                fPos[c * 3 + 1],
                fPos[c * 3 + 2],
                fUv[c * 2],
                fUv[c * 2 + 1],
                fColor[c],
                fLight[c]);
        }
    }

    private static float lerp(float[] v, int stride, int k, float s, float t) {
        return (1 - s) * (1 - t) * v[k] + s * (1 - t) * v[stride + k]
            + s * t * v[2 * stride + k]
            + (1 - s) * t * v[3 * stride + k];
    }

    /** Packed values (fields {@code bits} wide) at s and t, each field on its own. */
    private static int lerpPacked(int[] v, float s, float t, int bits) {
        int mask = (1 << bits) - 1, out = 0;
        for (int shift = 0; shift < 32; shift += bits) {
            float f = (1 - s) * (1 - t) * (v[0] >>> shift & mask) + s * (1 - t) * (v[1] >>> shift & mask)
                + s * t * (v[2] >>> shift & mask)
                + (1 - s) * t * (v[3] >>> shift & mask);
            out |= (Math.round(f) & mask) << shift;
        }
        return out;
    }

    private static void emit(Ints target, IIcon icon, float x, float y, float z, float u, float v, int color,
        int light) {
        float u0 = icon.getMinU(), v0 = icon.getMinV();
        vertex(target, x, y, z, u0 + (icon.getMaxU() - u0) * u, v0 + (icon.getMaxV() - v0) * v, color, light);
    }

    private static int clamp(float f) {
        return Math.max(0, Math.min(255, Math.round(f * 255)));
    }

    private static void vertex(Ints target, float x, float y, float z, float u, float v, int color, int light) {
        target.add(Float.floatToRawIntBits(x));
        target.add(Float.floatToRawIntBits(y));
        target.add(Float.floatToRawIntBits(z));
        target.add(Float.floatToRawIntBits(u));
        target.add(Float.floatToRawIntBits(v));
        target.add(color);
        target.add(light);
    }

    // ---------------------------------------------------------------- snow layers

    private void snow(int key, int x, int y, int z) {
        quartered = 0;
        Block block = Block.getBlockById(key & 0xFFFF);
        if (block == null) {
            return;
        }
        float height = ((key >>> 16 & 7) + 1) / 8f;
        for (int side = 0; side < 6; side++) {
            if (side != 1 && opaqueAt(x + NEXT[side][0], y + NEXT[side][1], z + NEXT[side][2])) {
                continue;
            }
            IIcon icon = FreeBlocks.icon(key, side);
            if (icon == null) {
                continue;
            }
            if (side == 1) {
                // The top, lit by the place it is in.
                flat(opaque, x, y, z, icon, height, block, x, y, z);
            } else if (side == 0) {
                face(opaque, x, y, z, side, icon, 0xFFFFFF, 0, height);
            } else {
                face(opaque, x, y, z, side, icon, 0xFFFFFF, 0, height);
            }
        }
    }

    /** A top at {@code height} of the block, lit by the place (lx, ly, lz). */
    private void flat(Ints target, int x, int y, int z, IIcon icon, float height, Block block, int lx, int ly, int lz) {
        int cell = access.cell(lx, ly, lz);
        float sky = cell == FreeAccess.BELOW ? 0 : ChunkBlocks.skyLight(cell);
        float blockLight = cell == FreeAccess.BELOW ? 0 : ChunkBlocks.blockLight(cell);
        int above = access.cell(lx, ly + 1, lz);
        if (above != FreeAccess.BELOW && !FreeBlocks.opaque(FreeBlocks.key(above))) {
            sky = Math.max(sky, ChunkBlocks.skyLight(above));
            blockLight = Math.max(blockLight, ChunkBlocks.blockLight(above));
        }
        int color = rgba(255, 255, 255, 255);
        int light = light(blockLight, sky);
        float u0 = icon.getMinU(), u1 = icon.getMaxU(), v0 = icon.getMinV(), v1 = icon.getMaxV();
        float px = x - ox, pz = z - oz, py = y + height;
        vertex(target, px + 1, py, pz + 1, u1, v1, color, light);
        vertex(target, px + 1, py, pz, u1, v0, color, light);
        vertex(target, px, py, pz, u0, v0, color, light);
        vertex(target, px, py, pz + 1, u0, v1, color, light);
    }

    // ---------------------------------------------------------------- water and lava

    private int liquidKey(int x, int y, int z) {
        int cell = access.cell(x, y, z);
        return cell == FreeAccess.BELOW ? -1 : FreeBlocks.key(cell);
    }

    private void liquid(int key, int x, int y, int z) {
        quartered = 0;
        Block block = Block.getBlockById(key & 0xFFFF);
        if (!(block instanceof BlockLiquid)) {
            return;
        }
        int color;
        try {
            color = block.colorMultiplier(access, x, y, z);
        } catch (Throwable t) {
            color = 0xFFFFFF;
        }
        boolean water = FreeBlocks.look(key) == FreeBlocks.LOOK_WATER;
        Ints target = water ? translucent : opaque;
        Block above = Block.getBlockById(liquidKey(x, y + 1, z) & 0xFFFF);
        boolean filled = above != null && above.getMaterial() == block.getMaterial();
        int meta = key >>> 16 & 15;
        float height = filled ? 1f : 1f - BlockLiquid.getLiquidHeightPercent(meta);
        int cell = access.cell(x, y, z);
        float sky = ChunkBlocks.skyLight(cell), blockLight = ChunkBlocks.blockLight(cell);
        int up = access.cell(x, y + 1, z);
        if (up != FreeAccess.BELOW) {
            sky = Math.max(sky, ChunkBlocks.skyLight(up));
            blockLight = Math.max(blockLight, ChunkBlocks.blockLight(up));
        }
        int light = light(blockLight, sky);
        float px = x - ox, pz = z - oz;
        for (int side = 0; side < 6; side++) {
            int nx = x + NEXT[side][0], ny = y + NEXT[side][1], nz = z + NEXT[side][2];
            int next = access.cell(nx, ny, nz);
            if (next == FreeAccess.BELOW || FreeBlocks.opaque(keyAt(next, nx, ny, nz))) {
                continue;
            }
            Block beside = Block.getBlockById(ChunkBlocks.blockId(next));
            if (beside != null && beside.getMaterial() == block.getMaterial()) {
                continue;
            }
            IIcon icon = FreeBlocks.icon(key, side == 0 || side == 1 ? 1 : 2);
            if (icon == null) {
                continue;
            }
            float shade = SHADE[side];
            int c = rgba(
                clamp((color >> 16 & 255) / 255f * shade),
                clamp((color >> 8 & 255) / 255f * shade),
                clamp((color & 255) / 255f * shade),
                255);
            float u0 = icon.getMinU(), u1 = icon.getMaxU(), v0 = icon.getMinV(), v1 = icon.getMaxV();
            if (side == 1) {
                float py = y + height;
                vertex(target, px + 1, py, pz + 1, u1, v1, c, light);
                vertex(target, px + 1, py, pz, u1, v0, c, light);
                vertex(target, px, py, pz, u0, v0, c, light);
                vertex(target, px, py, pz + 1, u0, v1, c, light);
            } else if (side == 0) {
                vertex(target, px, y, pz + 1, u0, v1, c, light);
                vertex(target, px, y, pz, u0, v0, c, light);
                vertex(target, px + 1, y, pz, u1, v0, c, light);
                vertex(target, px + 1, y, pz + 1, u1, v1, c, light);
            } else {
                // The flowing texture's half, as the game draws a liquid's sides.
                float uA = u0, uB = u0 + (u1 - u0) * 0.5f;
                float vTop = v0 + (v1 - v0) * (1 - height) * 0.5f, vBottom = v0 + (v1 - v0) * 0.5f;
                float ty = y + height;
                float ax, az, bx, bz;
                switch (side) {
                    case 2:
                        ax = px;
                        az = pz;
                        bx = px + 1;
                        bz = pz;
                        break;
                    case 3:
                        ax = px + 1;
                        az = pz + 1;
                        bx = px;
                        bz = pz + 1;
                        break;
                    case 4:
                        ax = px;
                        az = pz + 1;
                        bx = px;
                        bz = pz;
                        break;
                    default:
                        ax = px + 1;
                        az = pz;
                        bx = px + 1;
                        bz = pz + 1;
                        break;
                }
                vertex(target, ax, ty, az, uA, vTop, c, light);
                vertex(target, bx, ty, bz, uB, vTop, c, light);
                vertex(target, bx, y, bz, uB, vBottom, c, light);
                vertex(target, ax, y, az, uA, vBottom, c, light);
            }
        }
    }

    // ---------------------------------------------------------------- the edge of the map

    /**
     * Where the chunk is at the edge of what was recorded, its side shows down to the bottom of the world: under the
     * height kept, the ground it was recorded on.
     */
    private void edgeWalls(ChunkBlocks blocks, int cx, int cz) {
        if (blocks.yMin <= 0) {
            return;
        }
        int sky = 15;
        int lightValue = light(0, sky);
        for (int side = 2; side < 6; side++) {
            int ncx = cx + NEXT[side][0], ncz = cz + NEXT[side][2];
            if (access.recordedChunk(ncx, ncz)) {
                continue;
            }
            for (int i = 0; i < 16; i++) {
                int x = side == 4 ? 0 : side == 5 ? 15 : i;
                int z = side == 2 ? 0 : side == 3 ? 15 : i;
                int filler = FreeAccess.filler(blocks, x, z);
                IIcon icon = FreeBlocks.icon(filler, side);
                if (icon == null) {
                    continue;
                }
                float shade = SHADE[side];
                int c = rgba(clamp(shade), clamp(shade), clamp(shade), 255);
                float u0 = icon.getMinU(), u1 = icon.getMaxU(), v0 = icon.getMinV(), v1 = icon.getMaxV();
                for (int y = 0; y < blocks.yMin; y++) {
                    for (int[] corner : CORNERS[side]) {
                        vertex(
                            opaque,
                            x + corner[0],
                            y + corner[1],
                            z + corner[2],
                            corner[3] == 0 ? u0 : u1,
                            corner[4] == 0 ? v0 : v1,
                            c,
                            lightValue);
                    }
                }
            }
        }
    }

    /** Whether a model's quad is solid: its texture without see-through pixels, its corners not faded. */
    static boolean solid(int[] data, int q, IIcon icon) {
        if (FreeBlocks.average(icon) >>> 24 != 255) {
            return false;
        }
        for (int c = 0; c < 4; c++) {
            if (data[q + 1 + c * 4 + 3] >>> 24 != 255) {
                return false;
            }
        }
        return true;
    }

}
