package WayFarMap.client.map.iso;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.WayFarMap;

/**
 * The 3D models of the blocks whose look the map can't work out from its recorded blocks alone: those drawn from their
 * tile entity's data (Carpenter's Blocks, ArchitectureCraft shapes, LittleTiles, pipes and cables), which the map
 * doesn't have once the chunk is gone. While the chunk is loaded, each such block is drawn by the game's own block
 * renderer, with the real world and tile entity, and the quads it makes are kept with the chunk: the 3D map draws them
 * at any angle, cut or not, exactly as the game drew them.
 * <p>
 * Kept per quad ({@link #QUAD} ints): the sprite (index into the chunk's sprite names) and render pass, then per corner
 * x and y, z and u, v and light (see {@link #vertex}), the color (ARGB). Positions are in 1/256 of a block from the
 * block's corner, texture coordinates relative to the sprite (so a changed texture atlas doesn't matter).
 */
public final class BlockModels {

    private BlockModels() {}

    /** Ints per quad: the sprite and pass, then 4 corners of 4 ints. */
    static final int QUAD = 17;
    /** At most this many ints of models per chunk (a huge LittleTiles build is kept in part rather than not at all). */
    private static final int MAX_INTS = 16 << 20;
    /** Units of texture coordinates relative to the sprite: 1 is 16384, 0 is stored as 32768. */
    private static final float UV_SCALE = 16384, UV_BIAS = 32768;

    // ---------------------------------------------------------------- packing

    static int pos(float v) {
        return Math.max(-32768, Math.min(32767, Math.round(v * 256)));
    }

    static float unpos(int v) {
        return (short) v / 256f;
    }

    static int uv(float relative) {
        return Math.max(0, Math.min(65535, Math.round(relative * UV_SCALE + UV_BIAS)));
    }

    static float unuv(int v) {
        return ((v & 0xFFFF) - UV_BIAS) / UV_SCALE;
    }

    // ---------------------------------------------------------------- capturing (render thread)

    private static final boolean DEBUG = Boolean.getBoolean("wayfarmap.debugModels");
    private static final boolean OFF = Boolean.getBoolean("wayfarmap.noModels");
    private static Field isDrawing, vertexCount, rawBuffer, rawIndex, hasTexture, hasColor, hasBrightness;

    /** Snapshot in submission order. getVertexState sorts by distance, losing the order of overlays. */
    private static final class RawQuads {

        final int[] data;
        final boolean colored, lit;

        RawQuads(Tessellator t) throws IllegalAccessException {
            int[] buffer = (int[]) rawBuffer.get(t);
            int ints = Math.min(buffer.length, Math.min(rawIndex.getInt(t), vertexCount.getInt(t) * 8));
            data = Arrays.copyOf(buffer, ints);
            colored = hasColor.getBoolean(t);
            lit = hasBrightness.getBoolean(t);
        }
    }

    private static RawQuads snapshot(Tessellator t) throws IllegalAccessException {
        return hasTexture.getBoolean(t) ? new RawQuads(t) : null;
    }

    private static int vertexCount(Tessellator tessellator) {
        try {
            return vertexCount.getInt(tessellator);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static Method reset;
    private static boolean reflected, reflectionFailed;
    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static boolean failedLogged;
    private static boolean contextFailureLogged;
    /** Whether a {@link #draw} of the block being made failed (threw), not drew nothing. */
    private static boolean drawFailed;

    /** One block's model as made: its quads, with sprite indices into its own names. */
    private static final class Model {

        final int lookKey;
        final int[] quads;
        final String[] sprites;
        /** What it was made in ({@link #context}), 0 if not known. */
        long context;
        /**
         * No quads on purpose: its tile entity's renderer drew nothing at all (the second half of a double chest, which
         * the first draws). Kept as an empty model, so the map draws nothing there, not a box of the block's icon.
         */
        boolean nothing;
        /**
         * Made before its tile entity was ready: the client had no tile entity there yet, or had one whose renderer
         * drew
         * nothing (its data from the server not come yet: BiblioCraft's lamps, shelves, seats). Made again in the next
         * ticks, for {@link #TILE_WAIT_MS} at most, else a box of the block's icon or nothing was drawn there for good.
         */
        boolean unready;
        /**
         * Its copies lit no brighter than a light (sky << 4 | block), made when first needed: the blocks alike that
         * are as dark share one, not a copy each (a chunk of them took more than a gigabyte).
         */
        Model[] darker;

        Model(int lookKey, int[] quads, String[] sprites) {
            this.lookKey = lookKey;
            this.quads = quads;
            this.sprites = sprites;
        }
    }

    /**
     * The models made in each loaded chunk, by place in the chunk ({@code y << 8 | z << 4 | x}): made again only
     * when the game marks the block (or one next to it) to be drawn again, as it does when its tile entity's data
     * changes. Copies of a chunk every few seconds then cost next to nothing.
     */
    private static final Map<Long, Map<Integer, Model>> MADE = new java.util.LinkedHashMap<Long, Map<Integer, Model>>(
        64,
        0.75f,
        true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Map<Integer, Model>> eldest) {
            return size() > 1024;
        }
    };
    /** Places marked to be drawn again since their model was made, per chunk. */
    private static final Map<Long, java.util.BitSet> DIRTY = new HashMap<>();

    /** How long a block whose tile entity isn't ready is made again before what was made is taken. */
    private static final long TILE_WAIT_MS = 2000;
    /** Since when each such block (by chunk, then place in it) has waited. */
    private static final Map<Long, Map<Integer, Long>> WAITING = new HashMap<>();

    /**
     * The blocks (by chunk, then place in it) that waited their time once, with what was there then: not waited for
     * again while it stays. A tile entity may draw nothing for good (the second half of a double chest): waiting at
     * each copy of its chunk held the chunk unfinished, and the chunks after it, so the map kept old copies.
     */
    private static final Map<Long, Map<Integer, Integer>> WAITED = new HashMap<>();

    /**
     * Whether a block whose tile entity isn't ready is still to be made again: true until it has waited long enough,
     * once.
     */
    private static boolean waiting(long chunk, int place, int look) {
        Map<Integer, Integer> waited = WAITED.get(chunk);
        Integer was = waited == null ? null : waited.get(place);
        if (was != null && was == look) {
            return false;
        }
        long now = System.currentTimeMillis();
        Map<Integer, Long> places = WAITING.computeIfAbsent(chunk, k -> new HashMap<>());
        Long since = places.putIfAbsent(place, now);
        if (since == null || now - since < TILE_WAIT_MS) {
            return true;
        }
        forget(chunk, place);
        if (WAITED.size() > 50_000) {
            WAITED.clear();
        }
        WAITED.computeIfAbsent(chunk, k -> new HashMap<>())
            .put(place, look);
        return false;
    }

    private static void forget(long chunk, int place) {
        Map<Integer, Long> places = WAITING.get(chunk);
        if (places != null && places.remove(place) != null && places.isEmpty()) {
            WAITING.remove(chunk);
        }
    }

    private static World listened;
    /** Time for making models per chunk copy, at most: the rest is made at the next copies. */
    static final long BUDGET_NANOS = 6_000_000L;
    /** Models are made for this long whatever the time left, so a chunk whose copy took it all gets on. */
    private static final long LEAST_NANOS = 1_000_000L;

    private static long chunkKey(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    /**
     * How many times the game said each block (by place) changed or got its data: a tile entity whose state comes
     * after it is made (a Railcraft oven formed, a Thaumcraft furnace's parts) keeps the same saved data and blocks
     * round it, and its first model, made before, was kept for good (an oven's window on all nine blocks).
     */
    private static final Map<Long, Integer> VERSIONS = new HashMap<>();

    private static long placeKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | y & 0xFFF;
    }

    private static void bump(int x, int y, int z) {
        if (VERSIONS.size() > 200_000) {
            VERSIONS.clear();
        }
        VERSIONS.merge(placeKey(x, y, z), 1, Integer::sum);
    }

    /** Whether GregTech is taking the overlays of a chunk being let go ({@link #overlayChanged} does nothing then). */
    private static boolean unloadingOverlays;

    /** GregTech starts or ends taking the overlays of a chunk let go: not a change of how its casings look. */
    static void unloadingOverlays(boolean on) {
        unloadingOverlays = on;
    }

    /**
     * GregTech put an overlay on the block, or took it off (a turbine's rotor on the casings round its controller,
     * set at the controller's first tick, after the casings' models may have been made, and again as it turns): it is
     * made again, its chunk copied again soon. Nothing about it or around it changed otherwise, so its first model,
     * without the rotor, was kept: the rotor shows on some turbines and not on others. Render thread.
     */
    static void overlayChanged(World world, int x, int y, int z) {
        if (unloadingOverlays || world == null || y < 0 || y > 255) {
            return;
        }
        // Kept until its chunk is copied (it may come before the map listens to the world, or before the chunk's
        // models stored earlier are taken): those made without the rotor are made again then.
        if (OVERLAID.size() > 4096) {
            OVERLAID.clear();
        }
        OVERLAID.computeIfAbsent(chunkKey(x >> 4, z >> 4), k -> new java.util.BitSet())
            .set(y << 8 | (z & 15) << 4 | (x & 15));
        if (world.getChunkProvider()
            .chunkExists(x >> 4, z >> 4)) {
            world.getChunkFromChunkCoords(x >> 4, z >> 4).isModified = true;
        }
    }

    /** Places given an overlay or rid of one by GregTech since their chunk was last copied, per chunk. */
    private static final Map<Long, java.util.BitSet> OVERLAID = new HashMap<>();

    private static void markDirty(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return;
        }
        long key = chunkKey(x >> 4, z >> 4);
        if (!MADE.containsKey(key)) {
            return;
        }
        DIRTY.computeIfAbsent(key, k -> new java.util.BitSet())
            .set(y << 8 | (z & 15) << 4 | (x & 15));
    }

    private static void forgetChunk(int cx, int cz) {
        long key = chunkKey(cx, cz);
        MADE.remove(key);
        DIRTY.remove(key);
    }

    public static void clear() {
        listened = null;
        SEEDS.clear();
        OVERLAID.clear();
        resetModels();
    }

    private static void resetModels() {
        MADE.clear();
        DIRTY.clear();
        ALIKE.clear();
        sharedInts = 0;
        VERSIONS.clear();
        DATA_HASHES.clear();
        WAITING.clear();
        WAITED.clear();
    }

    /** Listens to the world for blocks the game draws again: their models are made again. */
    private static void listen(World world) {
        if (world == listened) {
            return;
        }
        resetModels();
        listened = world;
        world.addWorldAccess(new net.minecraft.world.IWorldAccess() {

            @Override
            public void markBlockForUpdate(int x, int y, int z) {
                if (listened != world) {
                    return;
                }
                // Told by the game (its data came, it changed): whatever it was made from, made again.
                bump(x, y, z);
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            markDirty(x + dx, y + dy, z + dz);
                        }
                    }
                }
            }

            @Override
            public void markBlockForRenderUpdate(int x, int y, int z) {
                // Light changing comes this way too: marked, not made again if nothing it is made from changed.
                if (listened != world) {
                    return;
                }
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            markDirty(x + dx, y + dy, z + dz);
                        }
                    }
                }
            }

            @Override
            public void markBlockRangeForRenderUpdate(int x0, int y0, int z0, int x1, int y1, int z1) {
                if (listened != world) {
                    return;
                }
                if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 4096) {
                    // A whole chunk (it came, or much of it changed): all of it is made again.
                    for (int cx = (x0 - 1) >> 4; cx <= (x1 + 1) >> 4; cx++) {
                        for (int cz = (z0 - 1) >> 4; cz <= (z1 + 1) >> 4; cz++) {
                            forgetChunk(cx, cz);
                        }
                    }
                    return;
                }
                for (int y = y0 - 1; y <= y1 + 1; y++) {
                    for (int z = z0 - 1; z <= z1 + 1; z++) {
                        for (int x = x0 - 1; x <= x1 + 1; x++) {
                            markDirty(x, y, z);
                        }
                    }
                }
            }

            @Override
            public void playSound(String a, double b, double c, double d, float e, float f) {}

            @Override
            public void playSoundToNearExcept(net.minecraft.entity.player.EntityPlayer a, String b, double c, double d,
                double e, float f, float g) {}

            @Override
            public void spawnParticle(String a, double b, double c, double d, double e, double f, double g) {}

            @Override
            public void onEntityCreate(net.minecraft.entity.Entity entity) {}

            @Override
            public void onEntityDestroy(net.minecraft.entity.Entity entity) {}

            @Override
            public void playRecord(String a, int b, int c, int d) {}

            @Override
            public void broadcastSound(int a, int b, int c, int d, int e) {}

            @Override
            public void playAuxSFX(net.minecraft.entity.player.EntityPlayer a, int b, int c, int d, int e, int f) {}

            @Override
            public void destroyBlockPartially(int a, int b, int c, int d, int e) {}

            @Override
            public void onStaticEntitiesChanged() {}
        });
    }

    /**
     * Records the models of the chunk's blocks drawn from their tile entities into {@code blocks} (render thread,
     * the chunk loaded).
     *
     * @param until {@link System#nanoTime()} after which no more are made
     */
    static void capture(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        capture(world, chunk, blocks, true, until);
    }

    /**
     * Makes more of the models of a chunk whose models are still being made, within the time for it, from its last
     * copy, without putting them in a copy (that is done when it is copied next).
     */
    static void advance(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        capture(world, chunk, blocks, false, until);
    }

    private static void capture(World world, Chunk chunk, ChunkBlocks blocks, boolean build, long until) {
        if (OFF || world == null || blocks == null || blocks.cells.length == 0) {
            return;
        }
        Tessellator tessellator = Tessellator.instance;
        if (!reflect()) {
            return;
        }
        SpriteIndex sprites = SpriteIndex.get();
        if (sprites == null) {
            return;
        }
        listen(world);
        takeSeeds();
        long started = System.nanoTime();
        long time = Math.max(LEAST_NANOS, until - started);
        long key = chunkKey(chunk.xPosition, chunk.zPosition);
        Map<Integer, Model> made = MADE.get(key);
        if (made == null) {
            MADE.put(key, made = new HashMap<>());
        }
        java.util.BitSet dirty = DIRTY.remove(key);
        java.util.BitSet overlaid = OVERLAID.remove(key);
        if (overlaid != null) {
            // Given an overlay since: made again, and not like what it was made from before.
            for (int place = overlaid.nextSetBit(0); place >= 0; place = overlaid.nextSetBit(place + 1)) {
                bump(chunk.xPosition << 4 | place & 15, place >> 8, chunk.zPosition << 4 | place >> 4 & 15);
            }
            if (dirty == null) {
                dirty = overlaid;
            } else {
                dirty.or(overlaid);
            }
        }
        java.util.BitSet stillDirty = null;
        // Models of the places in this copy; the others are forgotten after.
        java.util.BitSet kept = new java.util.BitSet();
        int ox = chunk.xPosition << 4, oz = chunk.zPosition << 4;
        int[] cells = blocks.cells;
        List<String> names = new ArrayList<>();
        Map<String, Integer> nameIndex = new HashMap<>();
        int[] modelCells = new int[16];
        int[] modelShapes = new int[16];
        int[] offsets = new int[17];
        int count = 0, shapeCount = 0;
        // Blocks that look the same share one shape: by the model made, then by what its quads are.
        java.util.IdentityHashMap<Model, Integer> shapeOf = new java.util.IdentityHashMap<>();
        Map<Long, int[]> shapesByHash = new HashMap<>();
        int[] data = new int[1024];
        int size = 0;
        RenderBlocks renderBlocks = null;
        int worldPass = RenderPass.world();
        int madeNow = 0, reused = 0, shared = 0;
        long contextNanos = 0, makeNanos = 0;
        Around around = null;
        boolean capped = false;
        try {
            // Blocks seen from outside first, then the ones closed in on every side (seen only in a cut): when a
            // chunk has more models than are kept, the closed-in ones are left out (drawn as cubes), and a chunk of
            // such blocks no longer waits for models that can't be kept.
            // Worked out once per copy: a chunk whose models are made over many ticks goes through the same copy.
            int[] order = blocks.modelOrder;
            if (order == null) {
                order = new int[cells.length];
                int total = 0;
                for (int pass = 0; pass < 2; pass++) {
                    for (int i = 0; i < cells.length; i++) {
                        int cell = cells[i];
                        if (ChunkBlocks.blockId(cell) == 0
                            || FreeBlocks.draw(FreeBlocks.key(cell)) != FreeBlocks.DRAW_SPECIAL) {
                            continue;
                        }
                        if (ChunkBlocks.deep(cells, i)) {
                            // Can't be seen: left out of the map, not made.
                            continue;
                        }
                        if (ChunkBlocks.closedIn(cells, i) == (pass == 1)) {
                            order[total++] = i;
                        }
                    }
                }
                order = Arrays.copyOf(order, total);
                blocks.modelOrder = order;
            }
            int total = order.length;
            Model[] chosen = new Model[cells.length];
            java.util.IdentityHashMap<Model, Boolean> counted = new java.util.IdentityHashMap<>();
            long ints = 0;
            for (int n = 0; n < total; n++) {
                int i = order[n];
                int look = FreeBlocks.key(cells[i]);
                int lx = i & 15, lz = i >> 4 & 15, y = blocks.yMin + (i >> 8);
                int place = y << 8 | lz << 4 | lx;
                Model model = made.get(place);
                boolean fresh = model != null && model.lookKey == look && (dirty == null || !dirty.get(place));
                if (!fresh) {
                    if (ints >= MAX_INTS) {
                        // No room left for it: a cube, not made at all.
                        capped = true;
                        continue;
                    }
                    boolean inTime = System.nanoTime() - started < time;
                    long context = 0;
                    if (inTime) {
                        long c0 = System.nanoTime();
                        if (around == null) {
                            around = new Around(world, blocks, ox, oz);
                        }
                        context = context(around, look, ox + lx, y, oz + lz);
                        contextNanos += System.nanoTime() - c0;
                    }
                    if (inTime && model != null && model.lookKey == look && context != 0 && model.context == context) {
                        // Marked again but nothing it is made from changed (light changing marks blocks too): kept.
                        reused++;
                    } else if (inTime) {
                        // A block like one made before, with the same blocks and data around: its model.
                        Model same = context == 0 ? null : ALIKE.get(context);
                        if (same != null && same.lookKey == look) {
                            model = lit(around, same, ox + lx, y, oz + lz);
                            shared++;
                        } else {
                            if (renderBlocks == null) {
                                renderBlocks = new RenderBlocks(world);
                            }
                            long m0 = System.nanoTime();
                            ModelCapture.makingStarts();
                            try {
                                model = make(
                                    world,
                                    chunk,
                                    tessellator,
                                    renderBlocks,
                                    sprites,
                                    look,
                                    ox + lx,
                                    y,
                                    oz + lz);
                            } finally {
                                ModelCapture.makingEnds();
                            }
                            makeNanos += System.nanoTime() - m0;
                            madeNow++;
                            if (model.unready && waiting(key, place, look)) {
                                // Its tile entity not ready: made again at the next copies; meanwhile the one before.
                                if (stillDirty == null) {
                                    stillDirty = new java.util.BitSet();
                                }
                                stillDirty.set(place);
                                Model before = made.get(place);
                                model = before != null && before.lookKey == look ? before : null;
                            } else {
                                forget(key, place);
                                model.context = context;
                                if (context != 0 && !model.unready && !reachesOut(model)) {
                                    remember(context, model);
                                }
                            }
                        }
                    } else {
                        // Made at the next copy; meanwhile the one before, if it is of the same block.
                        if (stillDirty == null) {
                            stillDirty = new java.util.BitSet();
                        }
                        stillDirty.set(place);
                        if (model != null && model.lookKey != look) {
                            model = null;
                        }
                    }
                } else {
                    reused++;
                }
                if (model == null) {
                    continue;
                }
                if (model != made.get(place)) {
                    made.put(place, model);
                }
                kept.set(place);
                if (model.quads.length == 0 && !model.nothing) {
                    continue;
                }
                if (!counted.containsKey(model)) {
                    // Only the shapes take room: blocks that look the same share one.
                    if (ints + model.quads.length > MAX_INTS) {
                        capped = true;
                        continue;
                    }
                    counted.put(model, Boolean.TRUE);
                    ints += model.quads.length;
                }
                chosen[i] = model;
            }
            // Kept in the order of their cells.
            int[] remap = new int[16];
            for (int i = 0; build && i < cells.length; i++) {
                Model model = chosen[i];
                if (model == null) {
                    continue;
                }
                Integer known = shapeOf.get(model);
                int shape;
                if (known != null) {
                    shape = known;
                } else {
                    if (remap.length < model.sprites.length) {
                        remap = new int[model.sprites.length * 2];
                    }
                    for (int n = 0; n < model.sprites.length; n++) {
                        Integer index = nameIndex.get(model.sprites[n]);
                        if (index == null) {
                            index = names.size();
                            names.add(model.sprites[n]);
                            nameIndex.put(model.sprites[n], index);
                        }
                        remap[n] = index;
                    }
                    if (size + model.quads.length > data.length) {
                        data = Arrays.copyOf(data, Math.max(data.length * 2, size + model.quads.length));
                    }
                    int start = size;
                    long hash = 0xCBF29CE484222325L;
                    for (int q = 0; q < model.quads.length; q += QUAD) {
                        int head = model.quads[q];
                        data[size] = (head & 0xFF000000) | remap[head & 0xFFFFFF];
                        System.arraycopy(model.quads, q + 1, data, size + 1, QUAD - 1);
                        for (int k = 0; k < QUAD; k++) {
                            hash = (hash ^ data[size + k]) * 0x100000001B3L;
                        }
                        size += QUAD;
                    }
                    // The same quads as a shape kept before (made apart, or lit alike): that one.
                    shape = -1;
                    int[] candidates = shapesByHash.get(hash);
                    if (candidates != null) {
                        for (int candidate : candidates) {
                            if (ChunkBlocks
                                .sameRange(data, start, size, data, offsets[candidate], offsets[candidate + 1])) {
                                shape = candidate;
                                break;
                            }
                        }
                    }
                    if (shape >= 0) {
                        size = start;
                    } else {
                        shape = shapeCount++;
                        if (shapeCount + 1 > offsets.length) {
                            offsets = Arrays.copyOf(offsets, offsets.length * 2);
                        }
                        offsets[shape] = start;
                        offsets[shape + 1] = size;
                        int[] grown = candidates == null ? new int[1]
                            : Arrays.copyOf(candidates, candidates.length + 1);
                        grown[grown.length - 1] = shape;
                        shapesByHash.put(hash, grown);
                    }
                    shapeOf.put(model, shape);
                }
                if (count == modelCells.length) {
                    modelCells = Arrays.copyOf(modelCells, count * 2);
                    modelShapes = Arrays.copyOf(modelShapes, count * 2);
                }
                modelCells[count] = i;
                modelShapes[count] = shape;
                count++;
            }
        } finally {
            RenderPass.setWorld(worldPass);
        }
        // Only the blocks there now are kept: removed ones are forgotten.
        if (made.size() > kept.cardinality()) {
            made.keySet()
                .removeIf(place -> !kept.get(place));
        }
        if (stillDirty != null) {
            DIRTY.computeIfAbsent(key, k -> new java.util.BitSet())
                .or(stillDirty);
        }
        if (!build) {
            lastLeft = stillDirty == null ? 0 : stillDirty.cardinality();
            return;
        }
        // Cells left without a model (to make at the next copies, or past the size kept): drawn as cubes meanwhile.
        blocks.modelsPending = stillDirty != null || capped;
        if (stillDirty != null || shared > 0) {
            lastMade = madeNow;
            lastShared = shared;
            lastLeft = stillDirty == null ? 0 : stillDirty.cardinality();
            lastTimes = "context " + contextNanos / 1000
                + " us, make "
                + makeNanos / 1000
                + " us, all "
                + (System.nanoTime() - started) / 1000
                + " us";
        }
        if (DEBUG && count > 0) {
            WayFarMap.LOG.info(
                "3D map models: chunk {} {}: {} models ({} made, {} kept), {} ints, {} us",
                chunk.xPosition,
                chunk.zPosition,
                count,
                madeNow,
                reused,
                size,
                (System.nanoTime() - started) / 1000);
        }
        blocks.setModels(
            Arrays.copyOf(modelCells, count),
            Arrays.copyOf(modelShapes, count),
            Arrays.copyOf(offsets, shapeCount + 1),
            Arrays.copyOf(data, size),
            names.toArray(new String[0]));
    }

    /** Models of blocks alike ({@link #context}), shared by the blocks that look the same. */
    private static final Map<Long, Model> ALIKE = new java.util.LinkedHashMap<>(1024, 0.75f, true);
    private static final long SHARED_INTS = 16L << 20;
    private static long sharedInts;

    private static void remember(long context, Model model) {
        Model old = ALIKE.put(context, model);
        sharedInts += model.quads.length - (old == null ? 0 : old.quads.length);
        java.util.Iterator<Model> oldest = ALIKE.values().iterator();
        while (sharedInts > SHARED_INTS || ALIKE.size() > 50_000) {
            sharedInts -= oldest.next().quads.length;
            oldest.remove();
        }
    }
    /** Made and shared at the last copy that made any, for the log. */
    static int lastMade, lastShared, lastLeft;
    static String lastTimes = "";

    /** Stored copies whose models are taken for the chunk's (writer thread to render thread). */
    private static final java.util.concurrent.ConcurrentLinkedQueue<Object[]> SEEDS = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Gives the models of a stored copy of the chunk to the ones being made (any thread). */
    static void seed(int chunkX, int chunkZ, ChunkBlocks stored) {
        SEEDS.add(new Object[] { chunkKey(chunkX, chunkZ), stored });
    }

    /** The models of the stored copies given, for the places that have none made yet (render thread). */
    private static void takeSeeds() {
        Object[] seed;
        while ((seed = SEEDS.poll()) != null) {
            long key = (Long) seed[0];
            ChunkBlocks stored = (ChunkBlocks) seed[1];
            Map<Integer, Model> made = MADE.get(key);
            if (made == null) {
                continue;
            }
            java.util.BitSet dirty = DIRTY.get(key);
            int taken = 0;
            Model[] byShape = new Model[stored.shapes()];
            for (int n = 0; n < stored.modelCells.length; n++) {
                int i = stored.modelCells[n];
                int place = (stored.yMin + (i >> 8)) << 8 | i & 255;
                int look = FreeBlocks.key(stored.cells[i]);
                Model have = made.get(place);
                if (have != null && have.lookKey == look) {
                    continue;
                }
                Model shaped = byShape[stored.shape(n)];
                if (shaped == null || shaped.lookKey != look) {
                    shaped = new Model(
                        look,
                        Arrays.copyOfRange(stored.modelData, stored.quadsFrom(n), stored.quadsTo(n)),
                        stored.modelSprites);
                    byShape[stored.shape(n)] = shaped;
                }
                made.put(place, shaped);
                // A saved shape has no current tile context. It can stand in only until we record it.
                if (dirty == null) {
                    dirty = new java.util.BitSet();
                    DIRTY.put(key, dirty);
                }
                dirty.set(place);
                taken++;
            }
            if (DEBUG) {
                WayFarMap.LOG.info("3D map models: {} taken from the stored copy", taken);
            }
        }
    }

    /** Whether some models of a chunk are still to be made: it is to be copied again soon. */
    static boolean pending(int chunkX, int chunkZ) {
        java.util.BitSet dirty = DIRTY.get(chunkKey(chunkX, chunkZ));
        return dirty != null && !dirty.isEmpty();
    }

    /**
     * Whether all that is left of a chunk's models is blocks whose tile entities aren't ready ({@link #waiting}):
     * nothing to do for them until some time passed.
     */
    static boolean onlyWaiting(int chunkX, int chunkZ) {
        long key = chunkKey(chunkX, chunkZ);
        java.util.BitSet dirty = DIRTY.get(key);
        Map<Integer, Long> places = WAITING.get(key);
        if (dirty == null || dirty.isEmpty() || places == null) {
            return false;
        }
        for (int place = dirty.nextSetBit(0); place >= 0; place = dirty.nextSetBit(place + 1)) {
            if (!places.containsKey(place)) {
                return false;
            }
        }
        return true;
    }

    /** What a block's model is worked out from: the chunk's copy, and the world past its edges. */
    private static final class Around {

        final World world;
        final ChunkBlocks blocks;
        final int[] cells;
        final int yMin, layers, ox, oz;
        /** Hashes of what the tile entities keep, by cell (0: not yet), each written once per copy. */
        final long[] dataHashes;
        final Map<TileEntity, Long> outside = new java.util.IdentityHashMap<>();

        Around(World world, ChunkBlocks blocks, int ox, int oz) {
            this.world = world;
            this.blocks = blocks;
            cells = blocks.cells;
            yMin = blocks.yMin;
            layers = cells.length >> 8;
            this.ox = ox;
            this.oz = oz;
            if (blocks.modelDataHashes == null || blocks.modelDataHashes.length != cells.length) {
                blocks.modelDataHashes = new long[cells.length];
            }
            dataHashes = blocks.modelDataHashes;
        }

        /** The cell's index in the copy, or -1 if it is outside it. */
        int index(int x, int y, int z) {
            int lx = x - ox, lz = z - oz, layer = y - yMin;
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || layer < 0 || layer >= layers) {
                return -1;
            }
            return layer << 8 | lz << 4 | lx;
        }

        /** Block, data and light of a cell as {@link ChunkBlocks} keeps them. */
        int cell(int x, int y, int z) {
            int i = index(x, y, z);
            if (i >= 0) {
                return cells[i];
            }
            Block block = world.getBlock(x, y, z);
            int light = world.getLightBrightnessForSkyBlocks(x, y, z, 0);
            return Block.getIdFromBlock(block) & 0xFFFF | (world.getBlockMetadata(x, y, z) & 15) << 16
                | (light >> 4 & 15) << 20
                | (light >> 20 & 15) << 24;
        }

        /** A cell's metadata whole (over 15 with EndlessIDs: a GregTech frame box's material). */
        int meta(int x, int y, int z) {
            int i = index(x, y, z);
            return i >= 0 ? blocks.wholeMeta(i) : world.getBlockMetadata(x, y, z);
        }

        long dataHash(int x, int y, int z) {
            int i = index(x, y, z);
            if (i >= 0 && dataHashes[i] != 0) {
                return dataHashes[i];
            }
            TileEntity te = world.getTileEntity(x, y, z);
            if (te == null) {
                return 0;
            }
            long hash;
            if (i < 0) {
                Long known = outside.get(te);
                if (known != null) {
                    return known;
                }
                hash = BlockModels.dataHash(te, x, y, z);
                outside.put(te, hash);
            } else {
                hash = BlockModels.dataHash(te, x, y, z);
                dataHashes[i] = hash;
            }
            return hash;
        }
    }

    /**
     * What a block's model may depend on but light: the block, what its tile entity keeps, and the blocks and their
     * data in the 3x3x3 cells around it. Blocks alike in all that are drawn alike ({@link #lit} for the light). 0 if
     * it can't be worked out.
     */
    private static long context(Around around, int look, int x, int y, int z) {
        try {
            long h = 0xCBF29CE484222325L ^ look;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy, nz = z + dz;
                        if (ny < 0 || ny > 255) {
                            h = (h ^ -1) * 0x100000001B3L;
                            continue;
                        }
                        int cell = around.cell(nx, ny, nz);
                        int id = ChunkBlocks.blockId(cell), meta = around.meta(nx, ny, nz);
                        h = (h ^ (id | (long) meta << 16)) * 0x100000001B3L;
                        Block block = Block.getBlockById(id);
                        if (block != null && block.hasTileEntity(meta)) {
                            h = (h ^ around.dataHash(nx, ny, nz)) * 0x100000001B3L;
                        }
                        // Told changed by the game, or given an overlay by GregTech (a casing: no tile entity).
                        Integer version = VERSIONS.get(placeKey(nx, ny, nz));
                        if (version != null) {
                            h = (h ^ version) * 0x100000001B3L;
                        }
                    }
                }
            }
            return h == 0 ? 1 : h;
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            if (!contextFailureLogged) {
                contextFailureLogged = true;
                WayFarMap.LOG.warn("Could not inspect a mod block for model sharing", e);
            }
            return 0;
        }
    }

    /**
     * A model made elsewhere, for a block alike here: its light no brighter than the brightest around this block (the
     * map makes it at least that of the cell each face looks at).
     */
    private static Model lit(Around around, Model model, int x, int y, int z) {
        int sky = 0, block = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int ny = y + dy;
                    if (ny < 0 || ny > 255) {
                        continue;
                    }
                    int cell = around.cell(x + dx, ny, z + dz);
                    sky = Math.max(sky, ChunkBlocks.skyLight(cell));
                    block = Math.max(block, ChunkBlocks.blockLight(cell));
                }
            }
        }
        if (sky == 15 && block == 15) {
            return model;
        }
        int light = sky << 4 | block;
        Model[] known = model.darker;
        if (known != null && known[light] != null) {
            return known[light];
        }
        boolean darker = false;
        for (int q = 0; q + QUAD <= model.quads.length && !darker; q += QUAD) {
            for (int c = 0; c < 4; c++) {
                int v = model.quads[q + 1 + c * 4 + 2];
                if ((v >> 4 & 15) > sky || (v & 15) > block) {
                    darker = true;
                    break;
                }
            }
        }
        if (!darker) {
            if (known == null) {
                model.darker = known = new Model[256];
            }
            known[light] = model;
            return model;
        }
        int[] quads = model.quads.clone();
        for (int q = 0; q + QUAD <= quads.length; q += QUAD) {
            for (int c = 0; c < 4; c++) {
                int at = q + 1 + c * 4 + 2;
                int v = quads[at];
                int s = Math.min(v >> 4 & 15, sky), b = Math.min(v & 15, block);
                quads[at] = v & ~0xFF | s << 4 | b;
            }
        }
        Model lit = new Model(model.lookKey, quads, model.sprites);
        lit.context = model.context;
        if (known == null) {
            model.darker = known = new Model[256];
        }
        known[light] = lit;
        return lit;
    }

    /**
     * Whether a model reaches more than a block out of its own: drawn toward something elsewhere (the beam of Draconic
     * Evolution's stabilizer to its core), not to be given to a block that only looks alike, whose beam then pointed
     * the wrong way.
     */
    private static boolean reachesOut(Model model) {
        int[] q = model.quads;
        for (int i = 0; i + QUAD <= q.length; i += QUAD) {
            for (int c = 0; c < 4; c++) {
                int b = i + 1 + c * 4;
                float x = unpos(q[b] >> 16), y = unpos(q[b]), z = unpos(q[b + 1] >> 16);
                if (x < -1 || x > 2 || y < -1 || y > 2 || z < -1 || z > 2) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A hash of the packet the tile entity describes itself with, but where it is; 0 if none. */
    private static long descriptionHash(TileEntity te) {
        try {
            net.minecraft.network.Packet packet = te.getDescriptionPacket();
            if (packet == null) {
                return 0;
            }
            if (packet instanceof net.minecraft.network.play.server.S35PacketUpdateTileEntity) {
                net.minecraft.nbt.NBTTagCompound tag = ((net.minecraft.network.play.server.S35PacketUpdateTileEntity) packet)
                    .func_148857_g();
                if (tag == null) {
                    return 0;
                }
                tag = (net.minecraft.nbt.NBTTagCompound) tag.copy();
                tag.removeTag("x");
                tag.removeTag("y");
                tag.removeTag("z");
                return ModelTagHash.hash(tag);
            }
            io.netty.buffer.ByteBuf buffer = io.netty.buffer.Unpooled.buffer();
            try {
                packet.writePacketData(new net.minecraft.network.PacketBuffer(buffer));
                byte[] bytes = new byte[buffer.readableBytes()];
                buffer.readBytes(bytes);
                return ModelTagHash.bytes(ModelTagHash.text(0xCBF29CE484222325L, packet.getClass().getName()), bytes);
            } finally {
                buffer.release();
            }
        } catch (Throwable t) {
            return 0;
        }
    }

    /** A hash of what a tile entity keeps, but where it is. */
    /**
     * What a tile entity keeps hashed, the hash taken again only after {@link #DATA_HASH_MS} or once the game says the
     * block changed ({@link #VERSIONS}). Writing a GregTech machine's data and its description packet takes tens of
     * microseconds; each was taken again at every copy of its chunk and of the three round it (the blocks at their
     * edges), and the models of a big base waited seconds behind it.
     */
    private static long dataHash(TileEntity te, int x, int y, int z) {
        long now = System.currentTimeMillis();
        Integer v = VERSIONS.get(placeKey(x, y, z));
        int version = v == null ? 0 : v;
        long[] known = DATA_HASHES.get(te);
        if (known != null && known[1] == version && now - known[2] < DATA_HASH_MS) {
            return known[0];
        }
        long hash = dataHash(te);
        if (DATA_HASHES.size() > 200_000) {
            DATA_HASHES.clear();
        }
        DATA_HASHES.put(te, new long[] { hash, version, now });
        return hash;
    }

    /** How long a tile entity's data hash is taken as it is ({@link #dataHash(TileEntity, int, int, int)}). */
    private static final long DATA_HASH_MS = 3000;
    /** The hashes of tile entities' data: the hash, the block's version then, when (render thread). */
    private static final Map<TileEntity, long[]> DATA_HASHES = new java.util.WeakHashMap<>();

    private static long dataHash(TileEntity te) {
        net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
        te.writeToNBT(tag);
        tag.removeTag("x");
        tag.removeTag("y");
        tag.removeTag("z");
        long hash = ModelTagHash.text(ModelTagHash.hash(tag), te.getClass().getName());
        // What the client was sent of it: the state a renderer draws from, which its saved data may not hold (a
        // Railcraft oven's place in its formed structure came after its first model, which was kept).
        hash = ModelTagHash.mix(hash, descriptionHash(te));
        return hash == 0 ? 1 : hash;
    }

    /** Makes a block's model by its renderer; null if it isn't drawn from its tile entity. */
    private static Model make(World world, Chunk chunk, Tessellator tessellator, RenderBlocks renderBlocks,
        SpriteIndex sprites, int look, int x, int y, int z) {
        Block block = chunk.getBlock(x & 15, y, z & 15);
        // Whole: over 15 with EndlessIDs.
        int meta = chunk.getBlockMetadata(x & 15, y, z & 15);
        boolean hasTileEntity, byTileEntity;
        try {
            hasTileEntity = block.hasTileEntity(meta);
            byTileEntity = hasTileEntity && world.getTileEntity(x, y, z) != null;
        } catch (RuntimeException e) {
            hasTileEntity = byTileEntity = false;
        }
        if (!byTileEntity) {
            Model empty = new Model(look, new int[0], new String[0]);
            // Its tile entity not come yet, for a block it draws (not one the block's own renderer draws whole).
            int type;
            try {
                type = block.getRenderType();
            } catch (RuntimeException e) {
                type = 0;
            }
            empty.unready = hasTileEntity && (type == 22 || type < 0 || type > 41)
                && FreeBlocks.makesTileEntity(block, meta);
            return empty;
        }
        drawFailed = false;
        List<String> names = new ArrayList<>();
        Map<String, Integer> nameIndex = new HashMap<>();
        int[] data = new int[QUAD * 8];
        int size = 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean inPass;
            try {
                inPass = block.canRenderInPass(pass);
            } catch (RuntimeException e) {
                inPass = pass == 0;
            }
            if (!inPass) {
                continue;
            }
            RenderPass.setWorld(pass);
            RawQuads state = draw(tessellator, renderBlocks, block, x, y, z);
            if (state == null) {
                continue;
            }
            int[] raw = state.data;
            int vertices = raw.length / 8;
            for (int v = 0; v + 4 <= vertices; v += 4) {
                int at = v * 8;
                float cu = 0, cv = 0;
                for (int c = 0; c < 4; c++) {
                    cu += Float.intBitsToFloat(raw[at + c * 8 + 3]);
                    cv += Float.intBitsToFloat(raw[at + c * 8 + 4]);
                }
                TextureAtlasSprite sprite = sprites.find(cu / 4, cv / 4);
                if (sprite == null) {
                    continue;
                }
                Integer index = nameIndex.get(sprite.getIconName());
                if (index == null) {
                    index = names.size();
                    names.add(sprite.getIconName());
                    nameIndex.put(sprite.getIconName(), index);
                }
                if (size + QUAD > data.length) {
                    data = Arrays.copyOf(data, data.length * 2);
                }
                data[size++] = pass << 24 | index;
                float u0 = sprite.getMinU(), du = sprite.getMaxU() - u0;
                float v0 = sprite.getMinV(), dv = sprite.getMaxV() - v0;
                for (int c = 0; c < 4; c++) {
                    int b = at + c * 8;
                    float px = Float.intBitsToFloat(raw[b]), py = Float.intBitsToFloat(raw[b + 1]),
                        pz = Float.intBitsToFloat(raw[b + 2]);
                    float u = Float.intBitsToFloat(raw[b + 3]), w = Float.intBitsToFloat(raw[b + 4]);
                    int light = state.lit ? raw[b + 7] : 0xF000F0;
                    int sky = light >> 20 & 15, blockLight = light >> 4 & 15;
                    int color = state.colored ? argb(raw[b + 5]) : 0xFFFFFFFF;
                    data[size++] = pos(px) << 16 | pos(py) & 0xFFFF;
                    data[size++] = pos(pz) << 16 | uv(du == 0 ? 0 : (u - u0) / du);
                    data[size++] = uv(dv == 0 ? 0 : (w - v0) / dv) << 16 | sky << 4 | blockLight;
                    data[size++] = color;
                }
            }
        }
        size = dropUndersides(data, 0, size);
        layerOverlays(data, 0, size);
        // What its tile entity's own renderer draws (chests, signs, modded models), taken from the graphics card.
        boolean triedSpecial = false, drewNothing = true;
        // Whether the tile entity has no renderer of its own: what the block's renderer left empty stays empty.
        boolean noRenderer = false;
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        StringBuilder why = new StringBuilder();
        if (tileEntity != null && !feedbackFailed) {
            boolean special;
            try {
                special = TileEntityRendererDispatcher.instance.hasSpecialRenderer(tileEntity);
            } catch (RuntimeException e) {
                special = false;
            }
            noRenderer = !special;
            why.append(" special renderer ")
                .append(special);
            if (special) {
                for (int pass = 0; pass < 2; pass++) {
                    boolean inPass;
                    try {
                        inPass = tileEntity.shouldRenderInPass(pass);
                    } catch (RuntimeException e) {
                        inPass = pass == 0;
                    }
                    if (inPass) {
                        int[] made = feedback(tileEntity, pass, sprites, names, nameIndex);
                        triedSpecial = true;
                        drewNothing &= made == NOTHING;
                        why.append(", pass ")
                            .append(pass)
                            .append(
                                made == null ? " failed" : made == NOTHING ? " drew nothing" : made.length + " ints")
                            .append(" (")
                            .append(lastFeedback)
                            .append(')');
                        if (made != null && made.length > 0) {
                            if (size + made.length > data.length) {
                                data = Arrays.copyOf(data, Math.max(data.length * 2, size + made.length));
                            }
                            System.arraycopy(made, 0, data, size, made.length);
                            size += made.length;
                        }
                    }
                }
            }
        }
        if (size == 0) {
            // Why a block drawn by its tile entity has no model (drawn as a box or as nothing), once a kind.
            ViewLog.once(
                "empty " + block + "@" + meta,
                "MODEL_EMPTY",
                ViewLog.block(block, meta) + " at "
                    + x
                    + " "
                    + y
                    + " "
                    + z
                    + ": tile entity "
                    + (tileEntity == null ? "none"
                        : tileEntity.getClass()
                            .getSimpleName())
                    + (feedbackFailed ? ", feedback off" : "")
                    + why);
        }
        Model result = new Model(look, Arrays.copyOf(data, size), names.toArray(new String[0]));
        // Nothing on purpose: its renderer drew nothing, or it has none and the block's own drew nothing (the hidden
        // blocks of a formed multiblock: a stargate's ring, an energy core's, Galacticraft's pads), not a box.
        result.nothing = size == 0 && (triedSpecial ? drewNothing : noRenderer && !drawFailed);
        // Nothing drawn may be its data not come yet: tried again a while before it is taken as nothing.
        result.unready = result.nothing && triedSpecial;
        return result;
    }

    /**
     * A block's model without the undersides that lie back to back with a face looking up in the same plane: the
     * game leaves out the backs, so from above it shows only the face looking up; the map draws models with both sides
     * (mods draw parts one-sided), and the two fought: a hopper's inner floor and the dark underside of its rim, both
     * 0.625 up, came out as a striped dark patch in its bowl. The map always looks down (15 degrees at least), so such
     * an underside is never seen from its front. Which way a quad faces is told from its winding, the game's
     * (counter-clockwise seen from the front). The quads from {@code from} to {@code to}; gives where they end now.
     */
    private static int dropUndersides(int[] data, int from, int to) {
        int n = (to - from) / QUAD;
        if (n < 2) {
            return to;
        }
        // Per quad lying flat: its height (-1 if not flat), whether it looks up, and its extent in x and z.
        int[] height = new int[n];
        boolean[] up = new boolean[n], drop = new boolean[n];
        int[][] box = new int[n][4];
        Map<Long, List<Integer>> planes = new HashMap<>();
        boolean undersides = false;
        for (int i = 0; i < n; i++) {
            int q = from + i * QUAD;
            height[i] = -1;
            int[] x = new int[4], y = new int[4], z = new int[4];
            for (int k = 0; k < 4; k++) {
                int b = q + 1 + k * 4;
                x[k] = (short) (data[b] >> 16);
                y[k] = (short) data[b];
                z[k] = (short) (data[b + 1] >> 16);
            }
            if (y[0] != y[1] || y[0] != y[2] || y[0] != y[3]) {
                continue;
            }
            // The normal's y: (p1 - p0) x (p2 - p0), or of the other three corners if those are in a line.
            long ny = (long) (z[1] - z[0]) * (x[2] - x[0]) - (long) (x[1] - x[0]) * (z[2] - z[0]);
            if (ny == 0) {
                ny = (long) (z[2] - z[0]) * (x[3] - x[0]) - (long) (x[2] - x[0]) * (z[3] - z[0]);
            }
            if (ny == 0) {
                continue;
            }
            height[i] = y[0];
            up[i] = ny > 0;
            undersides |= !up[i];
            box[i][0] = Math.min(Math.min(x[0], x[1]), Math.min(x[2], x[3]));
            box[i][1] = Math.max(Math.max(x[0], x[1]), Math.max(x[2], x[3]));
            box[i][2] = Math.min(Math.min(z[0], z[1]), Math.min(z[2], z[3]));
            box[i][3] = Math.max(Math.max(z[0], z[1]), Math.max(z[2], z[3]));
            // Per pass: a see-through face over a solid one is not the same thing.
            planes.computeIfAbsent((long) (data[q] >>> 24) << 32 | (y[0] & 0xFFFFL), k -> new ArrayList<>())
                .add(i);
        }
        if (!undersides) {
            return to;
        }
        boolean any = false;
        for (List<Integer> group : planes.values()) {
            for (int a = 0; a < group.size(); a++) {
                for (int b = a + 1; b < group.size(); b++) {
                    int i = group.get(a), j = group.get(b);
                    if (up[i] != up[j] && box[i][0] < box[j][1]
                        && box[j][0] < box[i][1]
                        && box[i][2] < box[j][3]
                        && box[j][2] < box[i][3]) {
                        drop[up[i] ? j : i] = true;
                        any = true;
                    }
                }
            }
        }
        if (!any) {
            return to;
        }
        int size = from;
        for (int i = 0; i < n; i++) {
            if (!drop[i]) {
                System.arraycopy(data, from + i * QUAD, data, size, QUAD);
                size += QUAD;
            }
        }
        return size;
    }

    /** Where a corner's layer is kept in its light ({@code v << 16 | layer << 8 | sky << 4 | block}). */
    static final int LAYER_SHIFT = 8;
    /** The most layers told apart; more are drawn in the last. */
    static final int LAYERS = 15;

    /** A model corner's layer ({@link #layerOverlays}): 0 for what lies on nothing. */
    static int layer(int lightInt) {
        return lightInt >> LAYER_SHIFT & 15;
    }

    /**
     * Tells which quads of a model lie over others in their plane, facing the same way: an overlay (GregTech's on a
     * controller or hatch, the rotor on a turbine's casings) over its casing, its glow over it. The game draws the
     * later one on top; the map, its quads made into triangles otherwise (a casing joined by MyCTMLib or MCPatcher's
     * compact method comes in four quarters, the overlay whole), had the two fight over each pixel, the overlay
     * speckled with the casing or cut along a diagonal. Each corner keeps its quad's layer ({@link #LAYER_SHIFT}), and
     * the map's shader draws a layer a hair nearer than the one under it: the quads stay where the game drew them
     * (one put in front of its casing by a step the vertices keep, 1/128 of a block, stood out of the block's side
     * and showed a seam at its edge close up).
     * <p>
     * The layers go by sprite, not by order: a sprite is a layer of the plane from its first quad there, over the
     * layers it covers, and all its quads in that plane are in that layer. MyCTMLib draws two quarters of the casing,
     * the overlay, then the other two: taken in order, those two came over the overlay and hid half of it.
     * <p>
     * Quads up to {@code same} steps of {@link #pos} apart count as in one plane, and are put in it (where its first
     * quad, the casing, lies): models of earlier versions, their overlays moved out of the plane, are put back. The
     * quads from {@code from} to {@code to}.
     */
    static void layerOverlays(int[] data, int from, int to) {
        layerOverlays(data, from, to, 1);
    }

    static void layerOverlays(int[] data, int from, int to, int same) {
        int n = (to - from) / QUAD;
        if (n < 1) {
            return;
        }
        for (int q = from; q + QUAD <= to; q += QUAD) {
            for (int c = 0; c < 4; c++) {
                data[q + 1 + c * 4 + 2] &= ~(15 << LAYER_SHIFT);
            }
        }
        if (n < 2 || n > 512) {
            return;
        }
        int[] axis = new int[n], sprite = new int[n];
        float[] plane = new float[n];
        int[] facing = new int[n];
        float[][] box = new float[n][4];
        float[][] p = new float[4][3];
        for (int i = 0; i < n; i++) {
            int q = from + i * QUAD;
            sprite[i] = data[q] & 0xFFFFFF;
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c][0] = (short) (data[b] >> 16);
                p[c][1] = (short) data[b];
                p[c][2] = (short) (data[b + 1] >> 16);
            }
            flat(p, i, axis, plane, facing, box, 0);
        }
        int[] layer = new int[n];
        float[] base = new float[n];
        if (!layers(n, axis, plane, facing, box, sprite, same, layer, base)) {
            return;
        }
        for (int i = 0; i < n; i++) {
            if (axis[i] < 0) {
                continue;
            }
            int q = from + i * QUAD;
            int at = clampPos(Math.round(base[i])), l = Math.min(layer[i], LAYERS);
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                data[b + 2] |= l << LAYER_SHIFT;
                if (at == (int) plane[i]) {
                    continue;
                }
                int x = (short) (data[b] >> 16), y = (short) data[b], z = (short) (data[b + 1] >> 16);
                if (axis[i] == 0) {
                    x = at;
                } else if (axis[i] == 1) {
                    y = at;
                } else {
                    z = at;
                }
                data[b] = x << 16 | y & 0xFFFF;
                data[b + 1] = z << 16 | data[b + 1] & 0xFFFF;
            }
        }
    }

    private static int clampPos(int v) {
        return Math.max(-32768, Math.min(32767, v));
    }

    /**
     * Quad {@code i} of corners {@code p}: if flat on an axis, that axis, its place on it, which way it faces (by its
     * winding, the game's counter-clockwise from the front) and its extent on the other two axes; else axis -1.
     * Corners within {@code eps} on the axis count as level.
     */
    private static void flat(float[][] p, int i, int[] axis, float[] plane, int[] facing, float[][] box, float eps) {
        axis[i] = -1;
        int a = -1;
        for (int k = 0; k < 3 && a < 0; k++) {
            if (Math.abs(p[1][k] - p[0][k]) <= eps && Math.abs(p[2][k] - p[0][k]) <= eps
                && Math.abs(p[3][k] - p[0][k]) <= eps) {
                a = k;
            }
        }
        if (a < 0) {
            return;
        }
        int u = (a + 1) % 3, w = (a + 2) % 3;
        double cross = (double) (p[1][u] - p[0][u]) * (p[2][w] - p[0][w])
            - (double) (p[1][w] - p[0][w]) * (p[2][u] - p[0][u]);
        if (cross == 0) {
            cross = (double) (p[2][u] - p[0][u]) * (p[3][w] - p[0][w])
                - (double) (p[2][w] - p[0][w]) * (p[3][u] - p[0][u]);
        }
        if (cross == 0) {
            return;
        }
        axis[i] = a;
        plane[i] = p[0][a];
        facing[i] = cross > 0 ? 1 : -1;
        box[i][0] = Math.min(Math.min(p[0][u], p[1][u]), Math.min(p[2][u], p[3][u]));
        box[i][1] = Math.max(Math.max(p[0][u], p[1][u]), Math.max(p[2][u], p[3][u]));
        box[i][2] = Math.min(Math.min(p[0][w], p[1][w]), Math.min(p[2][w], p[3][w]));
        box[i][3] = Math.max(Math.max(p[0][w], p[1][w]), Math.max(p[2][w], p[3][w]));
    }

    /**
     * The layer of each flat quad over the plane it lies in ({@link #layerOverlays(int[], int, int, int)}), and that
     * plane's place ({@code base}): its sprite's layer if the sprite is already in the plane, else one over the
     * layers of the quads before it that it covers. False if every quad is in layer 0.
     */
    private static boolean layers(int n, int[] axis, float[] plane, int[] facing, float[][] box, int[] sprite,
        float same, int[] layer, float[] base) {
        boolean any = false;
        // Overlapping, not only touching: the quarters of a face are side by side, not over each other.
        float touch = same / 4;
        for (int i = 0; i < n; i++) {
            base[i] = plane[i];
            int a = axis[i];
            if (a < 0) {
                continue;
            }
            boolean known = false;
            for (int j = 0; j < i && !known; j++) {
                if (axis[j] == a && facing[j] == facing[i]
                    && Math.abs(plane[j] - plane[i]) <= same
                    && sprite[j] == sprite[i]) {
                    layer[i] = layer[j];
                    base[i] = base[j];
                    known = true;
                }
            }
            if (!known) {
                for (int j = 0; j < i; j++) {
                    if (axis[j] == a && facing[j] == facing[i]
                        && Math.abs(plane[j] - plane[i]) <= same
                        && layer[j] + 1 > layer[i]
                        && box[j][0] < box[i][1] - touch
                        && box[i][0] < box[j][1] - touch
                        && box[j][2] < box[i][3] - touch
                        && box[i][2] < box[j][3] - touch) {
                        layer[i] = layer[j] + 1;
                        base[i] = base[j];
                    }
                }
            }
            any |= layer[i] > 0 || base[i] != plane[i];
        }
        return any;
    }

    /**
     * As {@link #layerOverlays(int[], int, int)}, for what a block's renderer drew as the game draws it (vertices of
     * {@code stride} ints from {@code from} to {@code to}: x y z, u v as floats first, the light last, its layer put
     * in with {@link FreeMesher#layered}): GregTech's casings, drawn so,
     * carry overlays too (the rotor on the eight casings round an industrial centrifuge's controller), and those
     * fought with their casing as the controllers' did, showing and gone in other places as the map moved. Sprites are
     * told by where their texture coordinates fall in the block atlas. Blocks of many quads are left as they are.
     */
    static void layerOverlays(int[] data, int from, int to, int stride, boolean floats) {
        int quad = stride * 4, n = (to - from) / quad;
        if (n < 2 || n > 512) {
            return;
        }
        SpriteIndex sprites = SpriteIndex.get();
        int[] axis = new int[n], facing = new int[n], sprite = new int[n];
        float[] plane = new float[n];
        float[][] box = new float[n][4];
        float[][] p = new float[4][3];
        Map<TextureAtlasSprite, Integer> ids = new HashMap<>();
        for (int i = 0; i < n; i++) {
            int q = from + i * quad;
            float cu = 0, cv = 0;
            for (int c = 0; c < 4; c++) {
                for (int k = 0; k < 3; k++) {
                    p[c][k] = Float.intBitsToFloat(data[q + c * stride + k]);
                }
                cu += Float.intBitsToFloat(data[q + c * stride + 3]);
                cv += Float.intBitsToFloat(data[q + c * stride + 4]);
            }
            TextureAtlasSprite found = sprites == null ? null : sprites.find(cu / 4, cv / 4);
            if (found == null) {
                sprite[i] = -1 - i;
            } else {
                Integer id = ids.get(found);
                if (id == null) {
                    id = ids.size();
                    ids.put(found, id);
                }
                sprite[i] = id;
            }
            flat(p, i, axis, plane, facing, box, 1e-5f);
        }
        int[] layer = new int[n];
        float[] base = new float[n];
        if (!layers(n, axis, plane, facing, box, sprite, 1f / 512, layer, base)) {
            return;
        }
        for (int i = 0; i < n; i++) {
            if (axis[i] < 0 || layer[i] == 0 && base[i] == plane[i]) {
                continue;
            }
            int at = Float.floatToRawIntBits(base[i]), l = Math.min(layer[i], LAYERS);
            int q = from + i * quad;
            for (int c = 0; c < 4; c++) {
                int v = q + c * stride;
                data[v + axis[i]] = at;
                data[v + stride - 1] = FreeMesher.layered(data[v + stride - 1], l);
            }
        }
    }

    /**
     * Half the box a tile entity's model is taken in: what its render bounds reach from the block's corner, at least 4
     * blocks (a tighter box keeps small models fine), at most {@link #MAX_BOX}. The biggest energy core of Draconic
     * Evolution was cut to pieces in a box of 4.
     */
    private static float boxFor(TileEntity te) {
        try {
            net.minecraft.util.AxisAlignedBB bb = te.getRenderBoundingBox();
            if (bb == null) {
                return 4;
            }
            double reach = Math.max(
                Math.max(Math.abs(bb.minX - te.xCoord), Math.abs(bb.maxX - te.xCoord)),
                Math.max(
                    Math.max(Math.abs(bb.minY - te.yCoord), Math.abs(bb.maxY - te.yCoord)),
                    Math.max(Math.abs(bb.minZ - te.zCoord), Math.abs(bb.maxZ - te.zCoord))));
            if (Double.isNaN(reach) || reach > MAX_BOX) {
                return MAX_BOX;
            }
            return (float) Math.max(4, Math.ceil(reach));
        } catch (Throwable t) {
            return 4;
        }
    }

    /** What {@link #feedback} gives back when the renderer drew nothing at all and bound no texture. */
    private static final int[] NOTHING = new int[0];

    /** Sprite names of textures not in the block atlas: this, then the texture's resource location. */
    static final String TEXTURE = "#tex:";
    /**
     * Half the size of the box a tile entity's model is taken in, in blocks, around the block's corner: as its renderer
     * says it reaches ({@link #boxFor}), from 4 to {@link #MAX_BOX}. Render thread only.
     */
    private static float BOX = 4;
    static final float MAX_BOX = 16;
    private static final int VIEWPORT = 1024;
    private static java.nio.FloatBuffer feedbackBuffer;
    private static boolean feedbackFailed, feedbackLogged;
    /** What the last feedback() got back, for the log. */
    private static String lastFeedback = "";

    /** The texture manager while a model is taken: marks in the feedback which texture is bound from there on. */
    private static final class Recording extends net.minecraft.client.renderer.texture.TextureManager {

        final net.minecraft.client.renderer.texture.TextureManager real;
        final List<net.minecraft.util.ResourceLocation> bound = new ArrayList<>();
        /** The textures of {@link #bound} bound with blending on: their see-through pixels are drawn see-through. */
        final java.util.BitSet blended = new java.util.BitSet();

        Recording(net.minecraft.client.renderer.texture.TextureManager real) {
            super(
                Minecraft.getMinecraft()
                    .getResourceManager());
            this.real = real;
        }

        @Override
        public void bindTexture(net.minecraft.util.ResourceLocation location) {
            int index = bound.indexOf(location);
            if (index < 0) {
                index = bound.size();
                bound.add(location);
            }
            if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_BLEND)) {
                blended.set(index);
            }
            org.lwjgl.opengl.GL11.glPassThrough(index);
            ModelCapture.bound(TextureMap.locationBlocksTexture.equals(location) ? -1 : index);
            real.bindTexture(location);
        }

        @Override
        public net.minecraft.util.ResourceLocation getResourceLocation(int id) {
            return real.getResourceLocation(id);
        }

        @Override
        public boolean loadTextureMap(net.minecraft.util.ResourceLocation location,
            net.minecraft.client.renderer.texture.TextureMap map) {
            return real.loadTextureMap(location, map);
        }

        @Override
        public boolean loadTickableTexture(net.minecraft.util.ResourceLocation location,
            net.minecraft.client.renderer.texture.ITickableTextureObject texture) {
            return real.loadTickableTexture(location, texture);
        }

        @Override
        public boolean loadTexture(net.minecraft.util.ResourceLocation location,
            net.minecraft.client.renderer.texture.ITextureObject texture) {
            return real.loadTexture(location, texture);
        }

        @Override
        public net.minecraft.client.renderer.texture.ITextureObject getTexture(
            net.minecraft.util.ResourceLocation location) {
            return real.getTexture(location);
        }

        @Override
        public net.minecraft.util.ResourceLocation getDynamicTextureLocation(String name,
            net.minecraft.client.renderer.texture.DynamicTexture texture) {
            return real.getDynamicTextureLocation(name, texture);
        }

        @Override
        public void deleteTexture(net.minecraft.util.ResourceLocation location) {
            real.deleteTexture(location);
        }
    }

    /**
     * What the tile entity's own renderer draws in a pass, as quads: drawn in OpenGL's feedback mode, which gives
     * back every polygon instead of drawing it, from no particular side (nothing is culled), lit as tile entities
     * are in the world. Null if it failed.
     */
    private static int[] feedback(TileEntity tileEntity, int pass, SpriteIndex sprites, List<String> names,
        Map<String, Integer> nameIndex) {
        Minecraft mc = Minecraft.getMinecraft();
        TileEntityRendererDispatcher dispatcher = TileEntityRendererDispatcher.instance;
        net.minecraft.client.renderer.texture.TextureManager real = dispatcher.field_147553_e != null
            ? dispatcher.field_147553_e
            : mc.getTextureManager();
        if (real == null) {
            return null;
        }
        if (feedbackBuffer == null) {
            feedbackBuffer = org.lwjgl.BufferUtils.createFloatBuffer(1 << 20);
        }
        Recording recording = new Recording(real);
        net.minecraft.client.renderer.texture.TextureManager realEngine = mc.renderEngine;
        int entityPass = RenderPass.entity();
        int rendered;
        float[] parts = new float[0];
        org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ALL_ATTRIB_BITS);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
        org.lwjgl.opengl.GL11.glPushMatrix();
        org.lwjgl.opengl.GL11.glLoadIdentity();
        BOX = boxFor(tileEntity);
        org.lwjgl.opengl.GL11.glOrtho(-BOX, BOX, -BOX, BOX, -BOX, BOX);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        org.lwjgl.opengl.GL11.glPushMatrix();
        org.lwjgl.opengl.GL11.glLoadIdentity();
        int[] stacks = TessGuard.stacks();
        try {
            org.lwjgl.opengl.GL11.glViewport(0, 0, VIEWPORT, VIEWPORT);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_CULL_FACE);
            real.bindTexture(TextureMap.locationBlocksTexture);
            feedbackBuffer.clear();
            org.lwjgl.opengl.GL11.glFeedbackBuffer(org.lwjgl.opengl.GL11.GL_3D_COLOR_TEXTURE, feedbackBuffer);
            org.lwjgl.opengl.GL11.glRenderMode(org.lwjgl.opengl.GL11.GL_FEEDBACK);
            try {
                dispatcher.field_147553_e = recording;
                mc.renderEngine = recording;
                ModelCapture.begin();
                RenderPass.setEntity(pass);
                net.minecraft.client.renderer.RenderHelper.enableStandardItemLighting();
                net.minecraft.client.renderer.OpenGlHelper
                    .setLightmapTextureCoords(net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit, 240f, 240f);
                org.lwjgl.opengl.GL11.glColor4f(1, 1, 1, 1);
                dispatcher.renderTileEntityAt(tileEntity, 0, 0, 0, 0f);
            } finally {
                parts = ModelCapture.end();
                dispatcher.field_147553_e = real;
                mc.renderEngine = realEngine;
                RenderPass.setEntity(entityPass);
                net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
                rendered = org.lwjgl.opengl.GL11.glRenderMode(org.lwjgl.opengl.GL11.GL_RENDER);
            }
        } catch (Throwable t) {
            lastFeedback = "error " + t;
            if (!feedbackLogged) {
                feedbackLogged = true;
                WayFarMap.LOG.debug(
                    "3D map: the model of {} could not be taken",
                    tileEntity.getClass()
                        .getName(),
                    t);
            }
            return null;
        } finally {
            // A TESR can return normally or throw while still building a batch.
            Tessellator tessellator = Tessellator.instance;
            if (TessGuard.drawing(tessellator)) {
                discard(tessellator);
            }
            tessellator.setTranslation(0, 0, 0);
            // A renderer that failed half way: what it pushed is not taken for ours.
            TessGuard.restore(
                stacks,
                tileEntity.getClass()
                    .getName());
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glPopMatrix();
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glPopMatrix();
            org.lwjgl.opengl.GL11.glPopAttrib();
            real.bindTexture(TextureMap.locationBlocksTexture);
        }
        if (DEBUG) {
            WayFarMap.LOG.info(
                "3D map models: tile entity {} pass {}: feedback {} floats, textures {}",
                tileEntity.getClass()
                    .getSimpleName(),
                pass,
                rendered,
                recording.bound);
        }
        lastFeedback = rendered + " floats, " + parts.length + " parts, textures " + recording.bound;
        if (rendered < 0) {
            // More than the buffer holds: a model that big is left out.
            return new int[0];
        }
        if (rendered == 0 && parts.length == 0 && recording.bound.isEmpty()) {
            return NOTHING;
        }
        int[] out = new int[1024];
        // The flat quads written so far, to put a later one in front of an earlier one it sits just before.
        List<float[]> planes = new ArrayList<>();
        // The corners the feedback gave, to leave out a part taken again of what it gave already (with the hook in
        // Angelica's feedback, an OBJ model comes both ways).
        java.util.Set<Long> given = new java.util.HashSet<>();
        java.util.Set<String> seenParts = new java.util.HashSet<>();
        int size = 0;
        int texture = -1;
        float[] v = new float[11 * 64];
        int i = 0;
        while (i < rendered) {
            int token = Math.round(feedbackBuffer.get(i++));
            switch (token) {
                case 0x0700: // pass through
                    texture = Math.round(feedbackBuffer.get(i++));
                    break;
                case 0x0701: // point
                case 0x0704: // bitmap
                case 0x0705: // draw pixel
                case 0x0706: // copy pixel
                    i += 11;
                    break;
                case 0x0702: // line
                case 0x0707: // line reset
                    i += 22;
                    break;
                case 0x0703: { // polygon
                    int n = Math.round(feedbackBuffer.get(i++));
                    if (n < 3 || n > 64 || i + n * 11 > rendered) {
                        i += Math.max(0, n) * 11;
                        break;
                    }
                    for (int k = 0; k < n * 11; k++) {
                        v[k] = feedbackBuffer.get(i + k);
                    }
                    i += n * 11;
                    if (ModelCapture.NEEDED && noTexture(v, n)) {
                        // Angelica's: no texture coordinates came (a part taken below, or nothing to tell).
                        break;
                    }
                    if (ModelCapture.NEEDED) {
                        // Angelica's feedback is not lit: shaded by the way the polygon faces, as the parts are.
                        shadeFeedback(v, n);
                    }
                    if (DEBUG && size == 0) {
                        WayFarMap.LOG
                            .info("3D map models: first polygon {}", Arrays.toString(Arrays.copyOf(v, n * 11)));
                    }
                    for (int c = 0; c < n; c++) {
                        given.add(corner(v, c));
                    }
                    // The polygon as a fan of quads (a triangle: a quad with its last corner twice).
                    for (int f = 1; f + 1 < n; f += 2) {
                        int c2 = Math.min(f + 2, n - 1);
                        int[] corners = { 0, f, f + 1, c2 };
                        size = quad(out, size, v, corners, texture, recording, sprites, names, nameIndex, pass, planes);
                        if (size < 0) {
                            return new int[0];
                        }
                        out = ensure(out, size);
                    }
                    break;
                }
                default:
                    // Not understood: the rest can't be read.
                    i = rendered;
            }
        }
        // The model's parts as they told themselves (with Angelica), laid out as the feedback would have them.
        float half = VIEWPORT / 2f;
        int[] corners = { 0, 1, 2, 3 };
        for (int q = 0; q + ModelCapture.QUAD <= parts.length; q += ModelCapture.QUAD) {
            int tex = Math.round(parts[q]);
            float shade = parts[q + 21];
            for (int c = 0; c < 4; c++) {
                int from = q + 1 + c * 5, b = c * 11;
                v[b] = (parts[from] / BOX + 1) * half;
                v[b + 1] = (parts[from + 1] / BOX + 1) * half;
                v[b + 2] = (1 - parts[from + 2] / BOX) / 2;
                v[b + 3] = shade * parts[q + 22];
                v[b + 4] = shade * parts[q + 23];
                v[b + 5] = shade * parts[q + 24];
                v[b + 6] = parts[q + 25];
                v[b + 7] = parts[from + 3];
                v[b + 8] = parts[from + 4];
                v[b + 9] = 0;
                v[b + 10] = 1;
            }
            if (given.contains(corner(v, 0)) && given.contains(corner(v, 1))
                && given.contains(corner(v, 2))
                && given.contains(corner(v, 3))) {
                continue;
            }
            // The same quad taken twice (an OBJ model's group, then as the tessellator draws it): once.
            long[] four = { corner(v, 0), corner(v, 1), corner(v, 2), corner(v, 3) };
            Arrays.sort(four);
            if (!seenParts.add(Arrays.toString(four))) {
                continue;
            }
            size = quad(out, size, v, corners, tex, recording, sprites, names, nameIndex, pass, planes);
            if (size < 0) {
                return new int[0];
            }
            out = ensure(out, size);
        }
        if (DEBUG) {
            WayFarMap.LOG
                .info("3D map models: {} parts' quads taken from the model itself", parts.length / ModelCapture.QUAD);
        }
        return Arrays.copyOf(out, size);
    }

    /**
     * A polygon of the feedback shaded as the game shades a block's faces by the way they face (up and down full,
     * the sides less): its corners' colors multiplied. Which way is up can't be told from the winding here, so down
     * is as light as up; the map looks from above.
     */
    private static void shadeFeedback(float[] v, int n) {
        float half = VIEWPORT / 2f;
        float[] p = new float[9];
        for (int c = 0; c < 3; c++) {
            p[c * 3] = (v[c * 11] / half - 1) * BOX;
            p[c * 3 + 1] = (v[c * 11 + 1] / half - 1) * BOX;
            p[c * 3 + 2] = BOX * (1 - 2 * v[c * 11 + 2]);
        }
        float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
        float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len == 0) {
            return;
        }
        nx /= len;
        ny /= len;
        nz /= len;
        float shade = Math.min(1, ny * ny + nz * nz * 0.8F + nx * nx * 0.6F);
        for (int c = 0; c < n; c++) {
            v[c * 11 + 3] *= shade;
            v[c * 11 + 4] *= shade;
            v[c * 11 + 5] *= shade;
        }
    }

    /** A corner of a polygon as the feedback lays it out (window x, y, depth), to a 1/128 of a block. */
    private static long corner(float[] v, int c) {
        int b = c * 11;
        return (Math.round(v[b]) & 0xFFFFFL) << 40 | (Math.round(v[b + 1]) & 0xFFFFFL) << 20
            | Math.round(v[b + 2] * VIEWPORT) & 0xFFFFFL;
    }

    /** Whether no corner of the polygon has a texture coordinate (Angelica's feedback). */
    private static boolean noTexture(float[] v, int n) {
        for (int c = 0; c < n; c++) {
            if (v[c * 11 + 7] != 0 || v[c * 11 + 8] != 0) {
                return false;
            }
        }
        return true;
    }

    private static int[] ensure(int[] out, int size) {
        return size + QUAD > out.length ? Arrays.copyOf(out, out.length * 2) : out;
    }

    /** One quad of a polygon given back by the feedback, appended; -1 if it can't be. */
    private static int quad(int[] out, int size, float[] v, int[] corners, int texture, Recording recording,
        SpriteIndex sprites, List<String> names, Map<String, Integer> nameIndex, int pass, List<float[]> planes) {
        float[] us = new float[4], vs = new float[4];
        float cu = 0, cv = 0;
        for (int c = 0; c < 4; c++) {
            int b = corners[c] * 11;
            float q = v[b + 10] == 0 ? 1 : v[b + 10];
            us[c] = v[b + 7] / q;
            vs[c] = v[b + 8] / q;
            cu += us[c];
            cv += vs[c];
        }
        String name;
        float u0 = 0, du = 1, v0 = 0, dv = 1;
        if (texture < 0 || texture >= recording.bound.size()
            || TextureMap.locationBlocksTexture.equals(recording.bound.get(texture))) {
            TextureAtlasSprite sprite = sprites.find(cu / 4, cv / 4);
            if (sprite == null) {
                return size;
            }
            name = sprite.getIconName();
            u0 = sprite.getMinU();
            du = sprite.getMaxU() - u0;
            v0 = sprite.getMinV();
            dv = sprite.getMaxV() - v0;
        } else {
            name = TEXTURE + recording.bound.get(texture);
            // Shift the whole quad together, preserving endpoints exactly one repeat apart.
            u0 = (float) Math.floor(Math.min(Math.min(us[0], us[1]), Math.min(us[2], us[3])));
            v0 = (float) Math.floor(Math.min(Math.min(vs[0], vs[1]), Math.min(vs[2], vs[3])));
        }
        Integer index = nameIndex.get(name);
        if (index == null) {
            index = names.size();
            names.add(name);
            nameIndex.put(name, index);
        }
        // Drawn faded (a see-through shell, as Draconic Evolution's energy core's): with the see-through quads, even
        // when the renderer drew it in the solid pass with blending on.
        boolean faded = false;
        for (int c = 0; c < 4; c++) {
            faded |= v[corners[c] * 11 + 6] < 0.99f;
        }
        // See-through by its texture, drawn with blending on (Thaumic Tinkerer's restorer's glass, in the solid
        // pass): with the see-through quads too, or the map drew the glass solid.
        if (!faded && pass == 0 && name.startsWith(TEXTURE) && recording.blended.get(texture)) {
            faded = seeThrough(recording.bound.get(texture), us, vs);
        }
        out[size++] = (faded ? 1 : pass) << 24 | index;
        float half = VIEWPORT / 2f;
        float[][] p = new float[4][3];
        for (int c = 0; c < 4; c++) {
            int b = corners[c] * 11;
            p[c][0] = (v[b] / half - 1) * BOX;
            p[c][1] = (v[b + 1] / half - 1) * BOX;
            p[c][2] = BOX * (1 - 2 * v[b + 2]);
        }
        int[] shift = inFront(p, planes);
        for (int c = 0; c < 4; c++) {
            int b = corners[c] * 11;
            int color = Math.round(clamp(v[b + 6]) * 255) << 24 | Math.round(clamp(v[b + 3]) * 255) << 16
                | Math.round(clamp(v[b + 4]) * 255) << 8
                | Math.round(clamp(v[b + 5]) * 255);
            out[size++] = pos(p[c][0]) + shift[0] << 16 | pos(p[c][1]) + shift[1] & 0xFFFF;
            out[size++] = pos(p[c][2]) + shift[2] << 16 | uv(du == 0 ? 0 : (us[c] - u0) / du);
            // No light of its own: the light of the place, as the game lights tile entities.
            out[size++] = uv(dv == 0 ? 0 : (vs[c] - v0) / dv) << 16;
            out[size++] = color;
        }
        return size;
    }

    /** The alpha of textures not in the block atlas, by location (a 0 x 0 image if it can't be read). */
    private static final Map<net.minecraft.util.ResourceLocation, java.awt.image.BufferedImage> ALPHAS = new HashMap<>();

    /**
     * Whether the part of a texture a quad shows (its texture coordinates' box) is partly see-through: a tenth of its
     * pixels at least neither clear nor solid. Render thread only.
     */
    private static boolean seeThrough(net.minecraft.util.ResourceLocation location, float[] us, float[] vs) {
        java.awt.image.BufferedImage image = ALPHAS.get(location);
        if (image == null) {
            try (java.io.InputStream in = Minecraft.getMinecraft()
                .getResourceManager()
                .getResource(location)
                .getInputStream()) {
                image = javax.imageio.ImageIO.read(in);
            } catch (Exception e) {
                image = null;
            }
            if (image == null) {
                image = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
            }
            ALPHAS.put(location, image);
        }
        if (!image.getColorModel()
            .hasAlpha()) {
            return false;
        }
        int w = image.getWidth(), h = image.getHeight();
        float uMin = Math.min(Math.min(us[0], us[1]), Math.min(us[2], us[3]));
        float uMax = Math.max(Math.max(us[0], us[1]), Math.max(us[2], us[3]));
        float vMin = Math.min(Math.min(vs[0], vs[1]), Math.min(vs[2], vs[3]));
        float vMax = Math.max(Math.max(vs[0], vs[1]), Math.max(vs[2], vs[3]));
        int x0 = Math.max(0, (int) Math.floor(uMin * w)), x1 = Math.min(w, (int) Math.ceil(uMax * w));
        int y0 = Math.max(0, (int) Math.floor(vMin * h)), y1 = Math.min(h, (int) Math.ceil(vMax * h));
        int all = 0, partly = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int alpha = image.getRGB(x, y) >>> 24;
                all++;
                if (alpha > 12 && alpha < 243) {
                    partly++;
                }
            }
        }
        return all > 0 && partly * 10 >= all;
    }

    /**
     * How far (in steps of {@link #pos}) to move a flat quad along its axis so that it stays in front of an earlier one
     * it was drawn just before: the paper face of BiblioCraft's signs sits 0.0026 of a block before the board, less
     * than a step, and once rounded was in the board's plane, which then hid it. A quad drawn later and truly in front
     * of an earlier one facing the same way, rounded into its plane where they overlap, is put one step before it, as
     * the game shows it. {x, y, z} steps; notes the quad's plane among those of the model.
     */
    private static int[] inFront(float[][] p, List<float[]> planes) {
        int[] shift = new int[3];
        if (planes.size() >= 512) {
            return shift;
        }
        int axis = -1;
        for (int a = 0; a < 3 && axis < 0; a++) {
            if (Math.abs(p[0][a] - p[1][a]) < 1e-4f && Math.abs(p[0][a] - p[2][a]) < 1e-4f
                && Math.abs(p[0][a] - p[3][a]) < 1e-4f) {
                axis = a;
            }
        }
        if (axis < 0) {
            return shift;
        }
        // Which way it faces along the axis, from its winding.
        int u = (axis + 1) % 3, w = (axis + 2) % 3;
        float cross = (p[1][u] - p[0][u]) * (p[2][w] - p[0][w]) - (p[1][w] - p[0][w]) * (p[2][u] - p[0][u]);
        if (cross == 0) {
            return shift;
        }
        float facing = Math.signum(cross);
        float d = p[0][axis];
        float minU = Math.min(Math.min(p[0][u], p[1][u]), Math.min(p[2][u], p[3][u]));
        float maxU = Math.max(Math.max(p[0][u], p[1][u]), Math.max(p[2][u], p[3][u]));
        float minW = Math.min(Math.min(p[0][w], p[1][w]), Math.min(p[2][w], p[3][w]));
        float maxW = Math.max(Math.max(p[0][w], p[1][w]), Math.max(p[2][w], p[3][w]));
        int steps = pos(d);
        for (float[] e : planes) {
            if (e[0] != axis || e[2] != facing || pos(e[1]) + (int) e[7] != steps) {
                continue;
            }
            boolean overlap = minU < e[4] && e[3] < maxU && minW < e[6] && e[5] < maxW;
            if (overlap && (d - e[1]) * facing > 1e-5f) {
                steps += (int) facing;
                shift[axis] = steps - pos(d);
            }
        }
        planes.add(new float[] { axis, d, facing, minU, maxU, minW, maxW, steps - pos(d) });
        return shift;
    }

    private static float clamp(float f) {
        return Math.max(0, Math.min(1, f));
    }

    /** The tessellator's color (bytes in memory order R, G, B, A) as ARGB. */
    private static int argb(int c) {
        int r, g, b, a;
        if (LITTLE_ENDIAN) {
            r = c & 255;
            g = c >> 8 & 255;
            b = c >> 16 & 255;
            a = c >>> 24;
        } else {
            r = c >>> 24;
            g = c >> 16 & 255;
            b = c >> 8 & 255;
            a = c & 255;
        }
        return a << 24 | r << 16 | g << 8 | b;
    }

    /** What the block's renderer makes in the pass set, relative to the block's corner; null if it failed. */
    private static RawQuads draw(Tessellator tessellator, RenderBlocks renderBlocks, Block block, int x,
        int y, int z) {
        boolean started = false;
        int[] stacks = TessGuard.stacks();
        try {
            tessellator.startDrawingQuads();
            started = true;
            tessellator.setTranslation(-x, -y, -z);
            int start = TessGuard.start(tessellator);
            renderBlocks.renderBlockByRenderType(block, x, y, z);
            // Not what a renderer drew far from the block (or after moving the translation): not part of it.
            TessGuard.keepNear(tessellator, start, 0, 0, 0);
            if (DEBUG) {
                WayFarMap.LOG.info(
                    "3D map models: {} at {} {} {} pass {}: {} vertices",
                    block.getUnlocalizedName(),
                    x,
                    y,
                    z,
                    RenderPass.world(),
                    vertexCount(tessellator));
            }
            if (vertexCount(tessellator) < 4) {
                return null;
            }
            return snapshot(tessellator);
        } catch (Throwable t) {
            drawFailed = true;
            if (!failedLogged) {
                failedLogged = true;
                WayFarMap.LOG.debug("3D map: the model of {} could not be recorded", block.getUnlocalizedName(), t);
            }
            return null;
        } finally {
            TessGuard.restore(stacks, block.getUnlocalizedName());
            tessellator.setTranslation(0, 0, 0);
            if (started) {
                discard(tessellator);
            }
        }
    }

    /**
     * Takes what the tessellator holds into {@code target} as {@link FreeMesher} vertices with textures (x, y, z, u, v,
     * color, light), and starts it again empty: nothing drawn. False if it couldn't be read.
     */
    static boolean take(Tessellator tessellator, FreeMesher.Ints target) {
        if (!reflect()) {
            return false;
        }
        try {
            if (!isDrawing.getBoolean(tessellator)) {
                tessellator.startDrawingQuads();
                return true;
            }
            int vertices = vertexCount(tessellator);
            if (vertices >= 4) {
                RawQuads state = snapshot(tessellator);
                if (state != null) {
                    int[] raw = state.data;
                    int count = raw.length / 8 & ~3;
                    boolean colored = state.colored, lit = state.lit;
                    int from = target.size;
                    for (int v = 0; v < count; v++) {
                        int b = v * 8;
                        target.add(raw[b]);
                        target.add(raw[b + 1]);
                        target.add(raw[b + 2]);
                        target.add(raw[b + 3]);
                        target.add(raw[b + 4]);
                        target.add(colored ? raw[b + 5] : -1);
                        target.add(lit ? raw[b + 7] : FreeMesher.light(15, 15));
                    }
                    layerOverlays(target.data, from, target.size, 7, true);
                }
            }
            discard(tessellator);
            tessellator.startDrawingQuads();
            return true;
        } catch (Throwable t) {
            WayFarMap.LOG.debug("3D map: the tessellator's vertices could not be taken", t);
            return false;
        }
    }

    /** Ends the tessellator's drawing without drawing anything (render thread). */
    static void end(Tessellator tessellator) {
        if (reflect()) {
            discard(tessellator);
        } else {
            tessellator.draw();
        }
    }

    /** Ends the tessellator's drawing without drawing anything. */
    private static void discard(Tessellator tessellator) {
        try {
            reset.invoke(tessellator);
            isDrawing.setBoolean(tessellator, false);
        } catch (Throwable t) {
            reflectionFailed = true;
            try {
                tessellator.draw();
            } catch (RuntimeException ignored) {}
        }
    }

    private static boolean reflect() {
        if (!reflected) {
            reflected = true;
            try {
                isDrawing = field("isDrawing", "field_78415_z");
                rawBuffer = field("rawBuffer", "field_78405_h");
                rawIndex = field("rawBufferIndex", "field_147569_p");
                hasTexture = field("hasTexture", "field_78400_o");
                hasColor = field("hasColor", "field_78399_n");
                hasBrightness = field("hasBrightness", "field_78414_p");
                vertexCount = field("vertexCount", "field_78406_i");
                reset = method("reset", "func_78379_d");
            } catch (Throwable t) {
                reflectionFailed = true;
                WayFarMap.LOG.warn("3D map: block models can't be recorded (the tessellator is not as expected)", t);
            }
        }
        return !reflectionFailed;
    }

    private static Field field(String... names) throws NoSuchFieldException {
        for (String name : names) {
            try {
                Field f = Tessellator.class.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(names[0]);
    }

    private static Method method(String... names) throws NoSuchMethodException {
        for (String name : names) {
            try {
                Method m = Tessellator.class.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(names[0]);
    }

    // ---------------------------------------------------------------- drawing (render thread)

    /**
     * Draws a block's recorded model of one pass into the tessellator (drawing, translated to the chunk). Light is
     * the recorded one, but at least what the map has next to each face (light recorded while unlit is not kept).
     */
    /** Where the drawing goes: the tessellator's vertices taken by texture, not drawn. */
    interface Sink {

        /** What the tessellator holds goes with the texture before; from now on with this one (0: the atlas). */
        void texture(Tessellator tessellator, int glTexture);
    }

    static boolean draw(Tessellator tessellator, ChunkBlocks blocks, int model, int pass, int x, int y, int z,
        FreeAccess access, boolean texturesOnly, Sink sink) {
        int[] data = blocks.modelData;
        int from = blocks.quadsFrom(model), to = blocks.quadsTo(model);
        TextureMap atlas = atlas();
        if (atlas == null) {
            return false;
        }
        String[] names = blocks.modelSprites;
        IIcon[] icons = new IIcon[names.length];
        boolean any = false;
        java.util.BitSet textures = null;
        // The block atlas first (the tessellator draws with it bound), then each texture of its own.
        for (int q = from; q + QUAD <= to; q += QUAD) {
            int head = data[q];
            int index = head & 0xFFFFFF;
            if ((head >>> 24) != pass || index >= names.length || TessGuard.wild(data, q)) {
                continue;
            }
            if (names[index].startsWith(TEXTURE)) {
                if (textures == null) {
                    textures = new java.util.BitSet();
                }
                textures.set(index);
                continue;
            }
            if (texturesOnly) {
                // Its atlas quads are in the chunk's drawing already.
                continue;
            }
            IIcon icon = icons[index];
            if (icon == null) {
                icon = icons[index] = atlas.getAtlasSprite(names[index]);
            }
            emit(
                tessellator,
                data,
                q,
                icon.getMinU(),
                icon.getMaxU() - icon.getMinU(),
                icon.getMinV(),
                icon.getMaxV() - icon.getMinV(),
                x,
                y,
                z,
                access);
            any = true;
        }
        if (textures != null) {
            net.minecraft.client.renderer.texture.TextureManager manager = Minecraft.getMinecraft()
                .getTextureManager();
            for (int t = textures.nextSetBit(0); t >= 0; t = textures.nextSetBit(t + 1)) {
                // Only with its own texture: drawn with another one bound (the block atlas), a quad showed all of
                // it, a square of many colors where nothing like it is.
                net.minecraft.client.renderer.texture.ITextureObject texture;
                try {
                    net.minecraft.util.ResourceLocation location = new net.minecraft.util.ResourceLocation(
                        names[t].substring(TEXTURE.length()));
                    texture = manager.getTexture(location);
                } catch (RuntimeException e) {
                    texture = null;
                }
                if (texture == null || texture == net.minecraft.client.renderer.texture.TextureUtil.missingTexture
                    || texture.getGlTextureId()
                        == net.minecraft.client.renderer.texture.TextureUtil.missingTexture.getGlTextureId()) {
                    continue;
                }
                sink.texture(tessellator, texture.getGlTextureId());
                for (int q = from; q + QUAD <= to; q += QUAD) {
                    int head = data[q];
                    if ((head >>> 24) == pass && (head & 0xFFFFFF) == t && !TessGuard.wild(data, q)) {
                        emit(tessellator, data, q, 0, 1, 0, 1, x, y, z, access);
                        any = true;
                    }
                }
                sink.texture(tessellator, 0);
            }
        }
        return any;
    }

    /**
     * Loads the textures of a chunk's models that aren't yet: call it before compiling a display list, as a texture
     * loaded while one is compiled is uploaded into the list, not onto the card.
     */
    static void loadTextures(ChunkBlocks blocks) {
        if (blocks == null || blocks.modelSprites == null) {
            return;
        }
        net.minecraft.client.renderer.texture.TextureManager manager = Minecraft.getMinecraft()
            .getTextureManager();
        boolean loaded = false;
        for (String name : blocks.modelSprites) {
            if (!name.startsWith(TEXTURE)) {
                continue;
            }
            try {
                net.minecraft.util.ResourceLocation location = new net.minecraft.util.ResourceLocation(
                    name.substring(TEXTURE.length()));
                if (manager.getTexture(location) == null) {
                    manager.bindTexture(location);
                    loaded = true;
                }
            } catch (RuntimeException e) {
                // Not a texture the game has: drawn with whatever is bound.
            }
        }
        if (loaded) {
            manager.bindTexture(TextureMap.locationBlocksTexture);
        }
    }

    /** One quad, its texture coordinates in the box given, lit at least as the place it faces. */
    private static void emit(Tessellator tessellator, int[] data, int q, float u0, float du, float v0, float dv, int x,
        int y, int z, FreeAccess access) {
        float[] p = new float[12];
        for (int c = 0; c < 4; c++) {
            int b = q + 1 + c * 4;
            p[c * 3] = unpos(data[b] >> 16);
            p[c * 3 + 1] = unpos(data[b]);
            p[c * 3 + 2] = unpos(data[b + 1] >> 16);
        }
        // The face's outward side: the light of the place it faces.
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
        int lx = x + (int) Math.floor(cx + fx * 0.51f), ly = y + (int) Math.floor(cy + fy * 0.51f),
            lz = z + (int) Math.floor(cz + fz * 0.51f);
        int around = access.getLightBrightnessForSkyBlocks(lx, ly, lz, 0);
        int skyAround = around >> 20 & 15, blockAround = around >> 4 & 15;
        for (int c = 0; c < 4; c++) {
            int b = q + 1 + c * 4;
            int light = data[b + 2];
            int sky = Math.max(light >> 4 & 15, skyAround), blockLight = Math.max(light & 15, blockAround);
            int color = data[b + 3];
            tessellator.setBrightness(sky << 20 | blockLight << 4);
            tessellator.setColorRGBA(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24);
            tessellator.addVertexWithUV(
                x + p[c * 3],
                y + p[c * 3 + 1],
                z + p[c * 3 + 2],
                u0 + unuv(data[b + 1]) * du,
                v0 + unuv(data[b + 2] >>> 16) * dv);
        }
    }

    // ---------------------------------------------------------------- the models on builder threads

    /** The atlas icons of a chunk's models' sprites (null for textures of their own); null if not ready. */
    static IIcon[] icons(ChunkBlocks blocks) {
        TextureMap atlas = FreeBlocks.atlasMap();
        if (atlas == null) {
            return null;
        }
        Object cached = blocks.modelIcons;
        if (cached instanceof Object[] && ((Object[]) cached)[0] == atlas) {
            return (IIcon[]) ((Object[]) cached)[1];
        }
        String[] names = blocks.modelSprites;
        IIcon[] icons = new IIcon[names.length];
        for (int i = 0; i < names.length; i++) {
            if (!names[i].startsWith(TEXTURE)) {
                icons[i] = atlas.getAtlasSprite(names[i]);
            }
        }
        blocks.modelIcons = new Object[] { atlas, icons };
        return icons;
    }

    /** Whether the model has quads of textures of their own (a tile entity's renderer): drawn on the render thread. */
    static boolean hasTextures(ChunkBlocks blocks, int model) {
        int[] data = blocks.modelData;
        String[] names = blocks.modelSprites;
        for (int q = blocks.quadsFrom(model); q + QUAD <= blocks.quadsTo(model); q += QUAD) {
            int index = data[q] & 0xFFFFFF;
            if (index < names.length && names[index].startsWith(TEXTURE)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- sides covered

    /** Within this much (of a block) a corner is on a side of its block. */
    private static final float ON_SIDE = 1f / 512;

    /**
     * The side of its block (0 below, 1 above, 2 north, 3 south, 4 west, 5 east) a quad lies flat on and faces out
     * of, -1 if none.
     */
    static int sideOf(int[] data, int q) {
        float x0 = unpos(data[q + 1] >> 16), y0 = unpos(data[q + 1]), z0 = unpos(data[q + 2] >> 16);
        float x1 = unpos(data[q + 5] >> 16), y1 = unpos(data[q + 5]), z1 = unpos(data[q + 6] >> 16);
        float x2 = unpos(data[q + 9] >> 16), y2 = unpos(data[q + 9]), z2 = unpos(data[q + 10] >> 16);
        float ax = x1 - x0, ay = y1 - y0, az = z1 - z0, bx = x2 - x0, by = y2 - y0, bz = z2 - z0;
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        int axis, side;
        if (Math.abs(nx) >= Math.abs(ny) && Math.abs(nx) >= Math.abs(nz)) {
            axis = 0;
            side = nx > 0 ? 5 : 4;
        } else if (Math.abs(ny) >= Math.abs(nz)) {
            axis = 1;
            side = ny > 0 ? 1 : 0;
        } else {
            axis = 2;
            side = nz > 0 ? 3 : 2;
        }
        float plane = (side & 1) == 1 ? 1 : 0;
        for (int c = 0; c < 4; c++) {
            int b = q + 1 + c * 4;
            float v = axis == 0 ? unpos(data[b] >> 16) : axis == 1 ? unpos(data[b]) : unpos(data[b + 1] >> 16);
            if (Math.abs(v - plane) > ON_SIDE) {
                return -1;
            }
        }
        return side;
    }

    /** The quad's place on its side, in sixteenths: {u min, u max, v min, v max, area in sixteenths squared}. */
    private static float[] spread(int[] data, int q, int side) {
        float uMin = 2, uMax = -1, vMin = 2, vMax = -1;
        float[] u = new float[4], v = new float[4];
        for (int c = 0; c < 4; c++) {
            int b = q + 1 + c * 4;
            float x = unpos(data[b] >> 16), y = unpos(data[b]), z = unpos(data[b + 1] >> 16);
            u[c] = (side >> 1 == 2 ? z : x) * 16;
            v[c] = (side >> 1 == 0 ? z : y) * 16;
            uMin = Math.min(uMin, u[c]);
            uMax = Math.max(uMax, u[c]);
            vMin = Math.min(vMin, v[c]);
            vMax = Math.max(vMax, v[c]);
        }
        // Shoelace: a quad that is its box (not a triangle or a slant) has the box's area.
        float area = 0;
        for (int c = 0; c < 4; c++) {
            int d = (c + 1) & 3;
            area += u[c] * v[d] - u[d] * v[c];
        }
        return new float[] { uMin, uMax, vMin, vMax, Math.abs(area) / 2 };
    }

    /**
     * Per shape of the chunk's models, 6 sides of 256 bits (4 longs each, a sixteenth of a block per bit): where its
     * opaque quads lie flat on that side, facing out. Null if the atlas isn't read yet (nothing is left out then).
     * Any thread; worked out once per copy.
     */
    static long[] covers(ChunkBlocks blocks, IIcon[] icons) {
        long[] covers = blocks.modelCovers;
        int shapes = blocks.shapes();
        if (covers != null && covers.length == shapes * 24) {
            return covers;
        }
        if (icons == null || !FreeBlocks.colorsReady()) {
            return null;
        }
        covers = new long[shapes * 24];
        int[] data = blocks.modelData;
        for (int shape = 0; shape < shapes; shape++) {
            for (int q = blocks.modelOffsets[shape]; q + QUAD <= blocks.modelOffsets[shape + 1]; q += QUAD) {
                int head = data[q];
                int index = head & 0xFFFFFF;
                if (index >= icons.length || icons[index] == null || FreeBlocks.average(icons[index]) >>> 24 != 255) {
                    // See-through, or a texture of its own: covers nothing.
                    continue;
                }
                boolean solid = true;
                for (int c = 0; c < 4; c++) {
                    solid &= data[q + 1 + c * 4 + 3] >>> 24 == 255;
                }
                int side = solid ? sideOf(data, q) : -1;
                if (side < 0) {
                    continue;
                }
                float[] at = spread(data, q, side);
                if (Math.abs(at[4] - (at[1] - at[0]) * (at[3] - at[2])) > 0.05f) {
                    continue;
                }
                int u0 = Math.max(0, (int) Math.ceil(at[0] - 0.01f)),
                    u1 = Math.min(16, (int) Math.floor(at[1] + 0.01f));
                int v0 = Math.max(0, (int) Math.ceil(at[2] - 0.01f)),
                    v1 = Math.min(16, (int) Math.floor(at[3] + 0.01f));
                int base = shape * 24 + side * 4;
                for (int v = v0; v < v1; v++) {
                    for (int u = u0; u < u1; u++) {
                        int bit = v << 4 | u;
                        covers[base + (bit >> 6)] |= 1L << (bit & 63);
                    }
                }
            }
        }
        blocks.modelCovers = covers;
        return covers;
    }

    /** Whether the quad (lying on a side) is all against what the shape covers on its side {@code side}. */
    static boolean covered(long[] covers, int shape, int side, int[] data, int q) {
        float[] at = spread(data, q, side);
        int u0 = Math.max(0, (int) Math.floor(at[0] + 0.01f)), u1 = Math.min(16, (int) Math.ceil(at[1] - 0.01f));
        int v0 = Math.max(0, (int) Math.floor(at[2] + 0.01f)), v1 = Math.min(16, (int) Math.ceil(at[3] - 0.01f));
        if (u1 <= u0 || v1 <= v0) {
            return false;
        }
        int base = shape * 24 + side * 4;
        for (int v = v0; v < v1; v++) {
            for (int u = u0; u < u1; u++) {
                int bit = v << 4 | u;
                if ((covers[base + (bit >> 6)] & 1L << (bit & 63)) == 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Average colors (ARGB) of textures of their own, by resource name; read once. */
    private static final ConcurrentHashMap<String, Integer> TEXTURE_COLORS = new ConcurrentHashMap<>();

    private static int textureColor(String name) {
        Integer known = TEXTURE_COLORS.get(name);
        if (known != null) {
            return known;
        }
        int value = 0xFF808080;
        try (java.io.InputStream in = Minecraft.getMinecraft()
            .getResourceManager()
            .getResource(new net.minecraft.util.ResourceLocation(name.substring(TEXTURE.length())))
            .getInputStream()) {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(in);
            if (image != null) {
                long r = 0, g = 0, b = 0, n = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int p = image.getRGB(x, y);
                        if (p >>> 24 < 128) {
                            continue;
                        }
                        r += p >> 16 & 255;
                        g += p >> 8 & 255;
                        b += p & 255;
                        n++;
                    }
                }
                if (n > 0) {
                    value = 0xFF000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
                }
            }
        } catch (Throwable t) {
            // Grey.
        }
        TEXTURE_COLORS.put(name, value);
        return value;
    }

    /** Colors from afar of models, by id: {top, side} ARGB; the id is kept in a palette key's high bits. */
    private static final ConcurrentHashMap<Long, Integer> LOD_IDS = new ConcurrentHashMap<>();
    private static volatile int[][] lodColors = new int[1][];
    private static final int MAX_LOD_IDS = 2047;

    /** A key from afar's colors, if it is a model's ({@link #lodKey}): {top, side}, else null. */
    static int[] lodColors(int key) {
        int id = key >>> 20;
        int[][] colors = lodColors;
        return id == 0 || id >= colors.length ? null : colors[id];
    }

    /**
     * The key a block drawn from its model has from afar: the block's key with its model's colors (top, sides, as
     * the model's textures and shades average) in the high bits; 0 if the model is small and thin (a rod, a lamp):
     * left out from afar rather than shown as a whole cube. -1 if not known yet (the atlas isn't read). Any thread.
     */
    static int lodKey(ChunkBlocks blocks, int model, int key) {
        int[] cache = blocks.modelLod;
        if (cache == null || cache.length != blocks.shapes()) {
            cache = new int[blocks.shapes()];
            blocks.modelLod = cache;
        }
        int shape = blocks.shape(model);
        int cached = cache[shape];
        if (cached != 0) {
            // Kept per shape: another block of the same shape has its own key, the same colors.
            return cached == Integer.MIN_VALUE ? 0 : cached >>> 20 == 0 ? key : (key & 0xFFFFF) | cached & ~0xFFFFF;
        }
        IIcon[] icons = icons(blocks);
        if (icons == null || !FreeBlocks.colorsReady()) {
            return -1;
        }
        int[] data = blocks.modelData;
        String[] names = blocks.modelSprites;
        float minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        float[] p = new float[12];
        for (int q = blocks.quadsFrom(model); q + QUAD <= blocks.quadsTo(model); q += QUAD) {
            int index = data[q] & 0xFFFFFF;
            if (index >= names.length || TessGuard.wild(data, q)) {
                continue;
            }
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c * 3] = unpos(data[b] >> 16);
                p[c * 3 + 1] = unpos(data[b]);
                p[c * 3 + 2] = unpos(data[b + 1] >> 16);
                minX = Math.min(minX, p[c * 3]);
                maxX = Math.max(maxX, p[c * 3]);
                minY = Math.min(minY, p[c * 3 + 1]);
                maxY = Math.max(maxY, p[c * 3 + 1]);
                minZ = Math.min(minZ, p[c * 3 + 2]);
                maxZ = Math.max(maxZ, p[c * 3 + 2]);
            }
        }
        // The colors as seen from outside, as up close: the quads on the outside of the model first (a tower of
        // hoppers shows their outer walls, not the dark insides). From afar the sides are shaded 0.6 and 0.8: the
        // sides' color is as bright as they are up close on average (as the game shades them, or as the model did).
        double[] top = new double[4], topIn = new double[4], sideIn = new double[4];
        // Per side (-x, +x, -z, +z): its outer quads.
        double[][] sides = new double[4][4];
        for (int q = blocks.quadsFrom(model); q + QUAD <= blocks.quadsTo(model); q += QUAD) {
            int index = data[q] & 0xFFFFFF;
            if (index >= names.length || TessGuard.wild(data, q)) {
                continue;
            }
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c * 3] = unpos(data[b] >> 16);
                p[c * 3 + 1] = unpos(data[b]);
                p[c * 3 + 2] = unpos(data[b + 1] >> 16);
            }
            float ax = p[6] - p[0], ay = p[7] - p[1], az = p[8] - p[2];
            float bx = p[9] - p[3], by = p[10] - p[4], bz = p[11] - p[5];
            float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            double area = Math.sqrt(nx * nx + ny * ny + nz * nz) / 2;
            if (area < 1e-6) {
                continue;
            }
            double up = ny / (area * 2);
            float mx = (p[0] + p[3] + p[6] + p[9]) / 4, my = (p[1] + p[4] + p[7] + p[10]) / 4,
                mz = (p[2] + p[5] + p[8] + p[11]) / 4;
            boolean outer;
            int direction = -1;
            final float edge = 1 / 16f;
            if (Math.abs(nx) >= Math.abs(ny) && Math.abs(nx) >= Math.abs(nz)) {
                outer = nx > 0 ? mx >= maxX - edge : mx <= minX + edge;
                direction = nx > 0 ? 1 : 0;
            } else if (Math.abs(ny) >= Math.abs(nz)) {
                outer = ny > 0 ? my >= maxY - edge : my <= minY + edge;
            } else {
                outer = nz > 0 ? mz >= maxZ - edge : mz <= minZ + edge;
                direction = nz > 0 ? 3 : 2;
            }
            int texture = icons[index] != null ? FreeBlocks.average(icons[index]) : textureColor(names[index]);
            int r = 0, g = 0, bl = 0;
            for (int c = 0; c < 4; c++) {
                int color = data[q + 1 + c * 4 + 3];
                r += color >> 16 & 255;
                g += color >> 8 & 255;
                bl += color & 255;
            }
            if (data[q] >>> 24 == 1 && !(icons[index] != null ? FreeMesher.solid(data, q, icons[index])
                : textureColor(names[index]) >>> 24 == 255)) {
                // See-through (glass over a slope): from afar what is behind shows, as up close.
                continue;
            }
            double[] sum = up > 0.5 ? (outer ? top : topIn)
                : up < -0.5 ? null : outer && direction >= 0 ? sides[direction] : sideIn;
            if (sum == null) {
                continue;
            }
            // The corners' color as a tint only, without its brightness (the light and the shading at the corners,
            // which differ block by block): blocks of one look have one color from afar, which shades it itself.
            int brightest = Math.max(r, Math.max(g, bl));
            double unshade = brightest <= 0 ? 0 : 1.0 / brightest;
            sum[0] += (texture >> 16 & 255) * r * unshade * area;
            sum[1] += (texture >> 8 & 255) * g * unshade * area;
            sum[2] += (texture & 255) * bl * unshade * area;
            sum[3] += area;
        }
        if (top[3] <= 0) {
            top = topIn;
        }
        // The brightest side: the one seen from outside. The game darkens the sides against other blocks (a tower
        // of hoppers has dark sides against each other, hidden), not the ones in the open.
        double[] side = sideIn;
        double brightest = -1;
        for (double[] candidate : sides) {
            if (candidate[3] > 0) {
                double light = (candidate[0] + candidate[1] + candidate[2]) / candidate[3];
                if (light > brightest) {
                    brightest = light;
                    side = candidate;
                }
            }
        }
        int result;
        float ex = Math.max(0, Math.min(1, maxX) - Math.max(0, minX));
        float ey = Math.max(0, Math.min(1, maxY) - Math.max(0, minY));
        float ez = Math.max(0, Math.min(1, maxZ) - Math.max(0, minZ));
        // Long ones (a microblock strip or post, a pipe) are kept: lines of them show from afar, as up close.
        boolean thin = ex * ey * ez < 0.2f && Math.max(ex * ez, Math.max(ex * ey, ey * ez)) < 0.7f
            && (Math.max(ex, Math.max(ey, ez)) < 0.9f || ex * ey * ez < 1 / 80f);
        if (top[3] + side[3] <= 0 || thin) {
            result = Integer.MIN_VALUE;
        } else {
            double[] t = top[3] > 0 ? top : side, sd = side[3] > 0 ? side : top;
            int topColor = 0xFF000000 | (int) Math.min(255, t[0] / t[3]) << 16
                | (int) Math.min(255, t[1] / t[3]) << 8
                | (int) Math.min(255, t[2] / t[3]);
            int sideColor = 0xFF000000 | (int) Math.min(255, sd[0] / sd[3]) << 16
                | (int) Math.min(255, sd[1] / sd[3]) << 8
                | (int) Math.min(255, sd[2] / sd[3]);
            int id = lodId(topColor, sideColor);
            result = id == 0 ? key : (key & 0xFFFFF) | id << 20;
        }
        cache[shape] = result;
        return result == Integer.MIN_VALUE ? 0 : result;
    }

    private static int to444(int argb) {
        return (argb >> 20 & 15) << 8 | (argb >> 12 & 15) << 4 | (argb >> 4 & 15);
    }

    private static int nearestLodId(int top, int side) {
        int[][] colors = lodColors;
        int best = 0;
        long bestDistance = Long.MAX_VALUE;
        for (int id = 1; id < colors.length; id++) {
            long distance = distance(colors[id][0], top) + distance(colors[id][1], side);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = id;
            }
        }
        return best;
    }

    private static long distance(int a, int b) {
        long r = (a >> 16 & 255) - (b >> 16 & 255), g = (a >> 8 & 255) - (b >> 8 & 255), bl = (a & 255) - (b & 255);
        return r * r + g * g + bl * bl;
    }

    /** The id of a model's look from afar by its colors (top, sides). Any thread. */
    static int lodId(int top, int side) {
        // 4 bits a channel: colors only the light or the shading at the corners sets apart are one from afar (else
        // a big base fills the ids within seconds).
        long pair = (long) to444(top) << 12 | to444(side);
        Integer known = LOD_IDS.get(pair);
        if (known != null) {
            return known;
        }
        synchronized (LOD_IDS) {
            known = LOD_IDS.get(pair);
            if (known != null) {
                return known;
            }
            int id = lodColors.length;
            if (id > MAX_LOD_IDS) {
                // No room for more (lit models give many colors): the nearest kept, not the block's icon (a
                // machine's model then turned into its gray hull from afar, like stone).
                id = nearestLodId(top, side);
                LOD_IDS.put(pair, id);
                ViewLog.once("lodFull", "LOD_FULL", "colors from afar full (" + MAX_LOD_IDS + "): nearest ones used");
                return id;
            }
            int[][] grown = Arrays.copyOf(lodColors, id + 1);
            grown[id] = new int[] { top, side };
            lodColors = grown;
            LOD_IDS.put(pair, id);
            return id;
        }
    }

    private static TextureMap atlas() {
        try {
            return (TextureMap) Minecraft.getMinecraft()
                .getTextureManager()
                .getTexture(TextureMap.locationBlocksTexture);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- texture coordinates to sprites

    /** Finds the sprite of the block atlas a texture coordinate is in. Render thread. */
    static final class SpriteIndex {

        private static final int GRID = 512;
        private static SpriteIndex current;
        private static Field uploaded;

        private final Object map;
        private final int signature;
        private final TextureAtlasSprite[][] grid = new TextureAtlasSprite[GRID * GRID][];

        private SpriteIndex(Object map, int signature, Iterable<TextureAtlasSprite> sprites) {
            this.map = map;
            this.signature = signature;
            List<List<TextureAtlasSprite>> lists = new ArrayList<>(GRID * GRID);
            for (int i = 0; i < GRID * GRID; i++) {
                lists.add(null);
            }
            for (TextureAtlasSprite sprite : sprites) {
                int x0 = cell(sprite.getMinU()), x1 = cell(sprite.getMaxU());
                int y0 = cell(sprite.getMinV()), y1 = cell(sprite.getMaxV());
                for (int gy = y0; gy <= y1; gy++) {
                    for (int gx = x0; gx <= x1; gx++) {
                        List<TextureAtlasSprite> list = lists.get(gy * GRID + gx);
                        if (list == null) {
                            lists.set(gy * GRID + gx, list = new ArrayList<>(2));
                        }
                        list.add(sprite);
                    }
                }
            }
            for (int i = 0; i < grid.length; i++) {
                List<TextureAtlasSprite> list = lists.get(i);
                if (list != null) {
                    grid[i] = list.toArray(new TextureAtlasSprite[0]);
                }
            }
        }

        private static int cell(float f) {
            return Math.max(0, Math.min(GRID - 1, (int) Math.floor(f * GRID)));
        }

        TextureAtlasSprite find(float u, float v) {
            TextureAtlasSprite[] list = grid[cell(v) * GRID + cell(u)];
            if (list == null) {
                return null;
            }
            for (TextureAtlasSprite sprite : list) {
                if (u >= sprite.getMinU() && u <= sprite.getMaxU() && v >= sprite.getMinV() && v <= sprite.getMaxV()) {
                    return sprite;
                }
            }
            return null;
        }

        @SuppressWarnings("unchecked")
        static SpriteIndex get() {
            TextureMap atlas = atlas();
            if (atlas == null) {
                return null;
            }
            try {
                if (uploaded == null) {
                    for (String name : new String[] { "mapUploadedSprites", "field_94252_e" }) {
                        try {
                            uploaded = TextureMap.class.getDeclaredField(name);
                            uploaded.setAccessible(true);
                            break;
                        } catch (NoSuchFieldException ignored) {}
                    }
                    if (uploaded == null) {
                        return null;
                    }
                }
                Map<String, TextureAtlasSprite> map = (Map<String, TextureAtlasSprite>) uploaded.get(atlas);
                if (map == null || map.isEmpty()) {
                    return null;
                }
                // Laid out anew when the resources are reloaded: worked out again then.
                int signature = map.size();
                TextureAtlasSprite any = map.values()
                    .iterator()
                    .next();
                signature = signature * 31 + any.getOriginX() * 7
                    + any.getOriginY()
                    + Float.floatToIntBits(any.getMinU());
                SpriteIndex index = current;
                if (index == null || index.map != map || index.signature != signature) {
                    current = index = new SpriteIndex(map, signature, map.values());
                }
                return index;
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
