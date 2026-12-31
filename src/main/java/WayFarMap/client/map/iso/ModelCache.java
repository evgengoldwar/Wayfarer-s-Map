package WayFarMap.client.map.iso;

import static WayFarMap.client.map.iso.BlockModels.DEBUG;
import static WayFarMap.client.map.iso.BlockModels.QUAD;
import static WayFarMap.client.map.iso.ModelQuads.unpos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import io.netty.buffer.ByteBuf;

/** Per-world model state, invalidation listener and capture scheduling on the render thread. */
final class ModelCache {

    /** At most this many ints of models per chunk (a huge LittleTiles build is kept in part rather than not at all). */
    private static final int MAX_INTS = 16 << 20;
    private static final boolean OFF = Boolean.getBoolean("wayfarmap.noModels");
    private boolean contextFailureLogged;

    /**
     * One reusable array per calling thread. Taking it removes it from the slot before any renderer can re-enter.
     * Only the used prefix is published, and an array transferred as-is never goes back into the slot. On failure
     * the abandoned local array is simply collected.
     */
    static final class Scratch {

        private final ThreadLocal<int[]> spare = new ThreadLocal<>();
        private final int limit;

        Scratch(int limit) {
            this.limit = limit;
        }

        int[] take(int minimum) {
            int[] data = spare.get();
            if (data == null || data.length < minimum) {
                return new int[minimum];
            }
            spare.set(null);
            return data;
        }

        int[] finish(int[] data, int size) {
            if (size == data.length) {
                return data;
            }
            int[] result = Arrays.copyOf(data, size);
            if (data.length <= limit) {
                int[] idle = spare.get();
                if (idle == null || idle.length < data.length) {
                    spare.set(data);
                }
            }
            return result;
        }
    }

    /** At most 1 MiB retained for unpublished chunk quads. */
    private static final Scratch PACKING = new Scratch(256 << 10);

    /** One block's model as made: its quads, with sprite indices into its own names. */
    static final class Model {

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
        private int darkerCopies;

        private long releaseShared() {
            long weight = (1L + darkerCopies) * quads.length;
            // A chunk can still reference the base model after it leaves the shared cache.
            darker = null;
            darkerCopies = 0;
            return weight;
        }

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
    private final Map<Long, Map<Integer, Model>> madeByChunk = new java.util.LinkedHashMap<Long, Map<Integer, Model>>(
        64,
        0.75f,
        true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Map<Integer, Model>> eldest) {
            return size() > 1024;
        }
    };
    /** Places marked to be drawn again since their model was made, per chunk. */
    private final Map<Long, java.util.BitSet> dirtyByChunk = new HashMap<>();

    /** How long a block whose tile entity isn't ready is made again before what was made is taken. */
    private static final long TILE_WAIT_MS = 2000;
    /** Since when each such block (by chunk, then place in it) has waited. */
    private final Map<Long, Map<Integer, Long>> waitingCache = new HashMap<>();

    /**
     * The blocks (by chunk, then place in it) that waited their time once, with what was there then: not waited for
     * again while it stays. A tile entity may draw nothing for good (the second half of a double chest): waiting at
     * each copy of its chunk held the chunk unfinished, and the chunks after it, so the map kept old copies.
     */
    private final Map<Long, Map<Integer, Integer>> waitedCache = new HashMap<>();

    /**
     * Whether a block whose tile entity isn't ready is still to be made again: true until it has waited long enough,
     * once.
     */
    private boolean waiting(long chunk, int place, int look) {
        Map<Integer, Integer> waited = waitedCache.get(chunk);
        Integer was = waited == null ? null : waited.get(place);
        if (was != null && was == look) {
            return false;
        }
        long now = System.currentTimeMillis();
        Map<Integer, Long> places = waitingCache.computeIfAbsent(chunk, k -> new HashMap<>());
        Long since = places.putIfAbsent(place, now);
        if (since == null || now - since < TILE_WAIT_MS) {
            return true;
        }
        forget(chunk, place);
        if (waitedCache.size() > 50_000) {
            waitedCache.clear();
        }
        waitedCache.computeIfAbsent(chunk, k -> new HashMap<>())
            .put(place, look);
        return false;
    }

    private void forget(long chunk, int place) {
        Map<Integer, Long> places = waitingCache.get(chunk);
        if (places != null && places.remove(place) != null && places.isEmpty()) {
            waitingCache.remove(chunk);
        }
    }

    private World listened;
    /** Models are made for this long whatever the time left, so a chunk whose copy took it all gets on. */
    private static final long LEAST_NANOS = 1_000_000L;

    private long chunkKey(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    /**
     * How many times the game said each block (by place) changed or got its data: a tile entity whose state comes
     * after it is made (a Railcraft oven formed, a Thaumcraft furnace's parts) keeps the same saved data and blocks
     * round it, and its first model, made before, was kept for good (an oven's window on all nine blocks).
     */
    private final Map<Long, Integer> versionsCache = new HashMap<>();

    private long placeKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | y & 0xFFF;
    }

    private void bump(int x, int y, int z) {
        if (versionsCache.size() > 200_000) {
            versionsCache.clear();
        }
        versionsCache.merge(placeKey(x, y, z), 1, Integer::sum);
    }

    /** Whether GregTech is taking the overlays of a chunk being let go ({@link #overlayChanged} does nothing then). */
    private boolean unloadingOverlays;

    /** GregTech starts or ends taking the overlays of a chunk let go: not a change of how its casings look. */
    void unloadingOverlays(boolean on) {
        unloadingOverlays = on;
    }

    /**
     * GregTech put an overlay on the block, or took it off (a turbine's rotor on the casings round its controller,
     * set at the controller's first tick, after the casings' models may have been made, and again as it turns): it is
     * made again, its chunk copied again soon. Nothing about it or around it changed otherwise, so its first model,
     * without the rotor, was kept: the rotor shows on some turbines and not on others. Render thread.
     */
    void overlayChanged(World world, int x, int y, int z) {
        if (unloadingOverlays || world == null || y < 0 || y > 255) {
            return;
        }
        // Kept until its chunk is copied (it may come before the map listens to the world, or before the chunk's
        // models stored earlier are taken): those made without the rotor are made again then.
        if (overlaidByChunk.size() > 4096) {
            overlaidByChunk.clear();
        }
        overlaidByChunk.computeIfAbsent(chunkKey(x >> 4, z >> 4), k -> new java.util.BitSet())
            .set(y << 8 | (z & 15) << 4 | (x & 15));
        if (world.getChunkProvider()
            .chunkExists(x >> 4, z >> 4)) {
            world.getChunkFromChunkCoords(x >> 4, z >> 4).isModified = true;
        }
    }

    /** Places given an overlay or rid of one by GregTech since their chunk was last copied, per chunk. */
    private final Map<Long, java.util.BitSet> overlaidByChunk = new HashMap<>();

    private void markDirty(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return;
        }
        long key = chunkKey(x >> 4, z >> 4);
        if (!madeByChunk.containsKey(key)) {
            return;
        }
        dirtyByChunk.computeIfAbsent(key, k -> new java.util.BitSet())
            .set(y << 8 | (z & 15) << 4 | (x & 15));
    }

    private void forgetChunk(int cx, int cz) {
        long key = chunkKey(cx, cz);
        madeByChunk.remove(key);
        dirtyByChunk.remove(key);
    }

    void clear() {
        listened = null;
        seedsCache.clear();
        overlaidByChunk.clear();
        resetModels();
    }

    private void resetModels() {
        madeByChunk.clear();
        dirtyByChunk.clear();
        alikeCache.clear();
        sharedInts = 0;
        versionsCache.clear();
        dataHashesCache.clear();
        waitingCache.clear();
        waitedCache.clear();
    }

    /** Listens to the world for blocks the game draws again: their models are made again. */
    private void listen(World world) {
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
    void capture(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        capture(world, chunk, blocks, true, until);
    }

    /**
     * Makes more of the models of a chunk whose models are still being made, within the time for it, from its last
     * copy, without putting them in a copy (that is done when it is copied next).
     */
    void advance(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        capture(world, chunk, blocks, false, until);
    }

    private void capture(World world, Chunk chunk, ChunkBlocks blocks, boolean build, long until) {
        if (OFF || world == null || blocks == null || blocks.cells.length == 0) {
            return;
        }
        Tessellator tessellator = Tessellator.instance;
        if (!TessAccess.reflect()) {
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
        Map<Integer, Model> made = madeByChunk.get(key);
        if (made == null) {
            madeByChunk.put(key, made = new HashMap<>());
        }
        java.util.BitSet dirty = dirtyByChunk.remove(key);
        java.util.BitSet overlaid = overlaidByChunk.remove(key);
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
        BitSet chosen = build ? new BitSet() : null;
        long ints = 0;
        RenderBlocks renderBlocks = null;
        int worldPass = RenderPass.world();
        int madeNow = 0, reused = 0, shared = 0;
        long contextNanos = 0, makeNanos = 0;
        Around around = null;
        boolean capped = false;
        try {
            if (blocks.modelOrder == null) {
                blocks.modelOrder = modelOrder(blocks);
            }
            int[] order = blocks.modelOrder;
            int total = order.length;
            java.util.IdentityHashMap<Model, Boolean> counted = new java.util.IdentityHashMap<>();
            boolean outOfTime = false;
            for (int n = 0; n < total; n++) {
                int i = order[n];
                int look = FreeBlocks.key(cells[i]);
                int lx = i & 15, lz = i >> 4 & 15, y = blocks.yMin + (i >> 8);
                int place = y << 8 | lz << 4 | lx;
                // An advance works on the previous copy. Past its deadline the remaining dirty places can
                // wait as they are: no shape needs packing or cache entry pruning until the next real copy.
                if (!build && outOfTime && dirty != null) {
                    if (dirty.get(place)) {
                        stillDirty.set(place);
                    }
                    continue;
                }
                Model previous = made.get(place);
                Model model = previous;
                boolean fresh = model != null && model.lookKey == look && (dirty == null || !dirty.get(place));
                if (!fresh) {
                    if (ints >= MAX_INTS) {
                        // No room left for it: a cube, not made at all.
                        capped = true;
                        continue;
                    }
                    boolean inTime = !outOfTime && System.nanoTime() - started < time;
                    long context = 0;
                    if (inTime) {
                        long c0 = System.nanoTime();
                        if (around == null) {
                            around = new Around(world, blocks, ox, oz);
                        }
                        long surroundings = context(around, look, ox + lx, y, oz + lz);
                        context = shadingContext(surroundings, ox + lx, y, oz + lz);
                        contextNanos += System.nanoTime() - c0;
                    }
                    if (inTime && model != null && model.lookKey == look && context != 0 && model.context == context) {
                        // Marked again but nothing it is made from changed (light changing marks blocks too): kept.
                        reused++;
                    } else if (inTime) {
                        // A block like one made before, with the same blocks and data around: its model.
                        Model same = context == 0 ? null : alikeCache.get(context);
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
                                model = ModelRecorder
                                    .make(world, chunk, tessellator, renderBlocks, sprites, look, ox + lx, y, oz + lz);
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
                                model = previous != null && previous.lookKey == look ? previous : null;
                            } else {
                                forget(key, place);
                                model.context = context;
                                if (context != 0 && !model.unready && !reachesOut(model)) {
                                    remember(context, model);
                                }
                            }
                        }
                    } else {
                        outOfTime = true;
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
                if (model != previous) {
                    made.put(place, model);
                }
                if (build) kept.set(place);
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
                if (build) chosen.set(i);
            }
        } finally {
            RenderPass.setWorld(worldPass);
        }
        // Only the blocks there now are kept: removed ones are forgotten.
        if (build && made.size() > kept.cardinality()) {
            made.keySet()
                .removeIf(place -> !kept.get(place));
        }
        if (stillDirty != null) {
            dirtyByChunk.computeIfAbsent(key, k -> new java.util.BitSet())
                .or(stillDirty);
        }
        if (!build) {
            BlockModels.lastLeft = stillDirty == null ? 0 : stillDirty.cardinality();
            return;
        }
        packModels(blocks, made, chosen, (int) ints);
        // Cells left without a model (to make at the next copies, or past the size kept): drawn as cubes meanwhile.
        blocks.modelsPending = stillDirty != null || capped;
        if (stillDirty != null || shared > 0) {
            BlockModels.lastMade = madeNow;
            BlockModels.lastShared = shared;
            BlockModels.lastLeft = stillDirty == null ? 0 : stillDirty.cardinality();
            BlockModels.lastTimes = "context " + contextNanos / 1000
                + " us, make "
                + makeNanos / 1000
                + " us, all "
                + (System.nanoTime() - started) / 1000
                + " us";
        }
        if (DEBUG && blocks.modelCells.length > 0) {
            WayFarMap.LOG.info(
                "3D map models: chunk {} {}: {} models ({} made, {} kept), {} ints, {} us",
                chunk.xPosition,
                chunk.zPosition,
                blocks.modelCells.length,
                madeNow,
                reused,
                blocks.modelData.length,
                (System.nanoTime() - started) / 1000);
        }
    }

    /** Whether the live recorder can produce a model. A missing tile for a tile-bearing block must still wait. */
    static boolean mayRecord(Block block, int meta) {
        try {
            return block == null || block.hasTileEntity(meta);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // Keep the normal capture/error handling path for unusual mod blocks.
            return true;
        }
    }

    /**
     * ModelRecorder only captures blocks with tile entities. Other special blocks are still drawn by FreeViewSpecials,
     * but need no tile context, neighbour hashes or empty per-position model. Inspect full metadata (EndlessIDs).
     * Visit open cells first, enclosed ones second, in the same order within each pass as the capture budget expects.
     */
    private static int[] modelOrder(ChunkBlocks blocks) {
        int[] cells = blocks.cells;
        BitSet visible = new BitSet(), enclosed = new BitSet();
        for (int i = 0; i < cells.length; i++) {
            int cell = cells[i];
            int id = ChunkBlocks.blockId(cell);
            if (id == 0 || FreeBlocks.draw(FreeBlocks.key(cell)) != FreeBlocks.DRAW_SPECIAL
                || !mayRecord(Block.getBlockById(id), blocks.wholeMeta(i))) {
                continue;
            }
            if (!ChunkBlocks.closedIn(cells, i)) {
                visible.set(i);
            } else if (!ChunkBlocks.deep(cells, i)) {
                enclosed.set(i);
            }
        }
        int[] order = new int[visible.cardinality() + enclosed.cardinality()];
        int next = 0;
        for (int i = visible.nextSetBit(0); i >= 0; i = visible.nextSetBit(i + 1)) {
            order[next++] = i;
        }
        for (int i = enclosed.nextSetBit(0); i >= 0; i = enclosed.nextSetBit(i + 1)) {
            order[next++] = i;
        }
        return order;
    }

    /** Only full copies publish geometry. Cell indices are relative to the copy and cache keys to world Y. */
    static void packModels(ChunkBlocks blocks, Map<Integer, Model> made, BitSet chosen, int upperBound) {
        List<String> names = new ArrayList<>();
        Map<String, Integer> nameIndex = new HashMap<>();
        int[] modelCells = new int[chosen.cardinality()];
        int[] modelShapes = new int[modelCells.length];
        int[] offsets = new int[17];
        int count = 0, shapeCount = 0;
        // Blocks that look the same share one shape: by the model made, then by what its quads are.
        java.util.IdentityHashMap<Model, Integer> shapeOf = new java.util.IdentityHashMap<>();
        Map<Long, int[]> shapesByHash = new HashMap<>();
        int[] data = PACKING.take(Math.min(upperBound, 256 << 10));
        int size = 0;
        // Kept in the order of their cells.
        int[] remap = new int[16];
        for (int i = chosen.nextSetBit(0); i >= 0; i = chosen.nextSetBit(i + 1)) {
            Model model = made.get((blocks.yMin << 8) + i);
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
                    int capacity = Math.min(upperBound, Math.max(data.length * 2, size + model.quads.length));
                    data = Arrays.copyOf(data, capacity);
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
                    int[] grown = candidates == null ? new int[1] : Arrays.copyOf(candidates, candidates.length + 1);
                    grown[grown.length - 1] = shape;
                    shapesByHash.put(hash, grown);
                }
                shapeOf.put(model, shape);
            }
            modelCells[count] = i;
            modelShapes[count] = shape;
            count++;
        }
        blocks.setModels(
            modelCells,
            modelShapes,
            Arrays.copyOf(offsets, shapeCount + 1),
            PACKING.finish(data, size),
            names.toArray(new String[0]));
    }

    /** Models of blocks alike ({@link #context}), shared by the blocks that look the same. */
    private final Map<Long, Model> alikeCache = new java.util.LinkedHashMap<>(1024, 0.75f, true);
    private static final long SHARED_INTS = 16L << 20;
    private long sharedInts;

    private void remember(long context, Model model) {
        Model old = alikeCache.put(context, model);
        if (old == model) {
            return;
        }
        sharedInts += model.quads.length - (old == null ? 0 : old.releaseShared());
        trimShared();
    }

    private void trimShared() {
        if (sharedInts <= SHARED_INTS && alikeCache.size() <= 50_000) {
            return;
        }
        java.util.Iterator<Model> oldest = alikeCache.values()
            .iterator();
        while (sharedInts > SHARED_INTS || alikeCache.size() > 50_000) {
            sharedInts -= oldest.next()
                .releaseShared();
            oldest.remove();
        }
    }

    /** Stored copies whose models are taken for the chunk's (writer thread to render thread). */
    private final java.util.concurrent.ConcurrentLinkedQueue<Object[]> seedsCache = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Gives the models of a stored copy of the chunk to the ones being made (any thread). */
    void seed(int chunkX, int chunkZ, ChunkBlocks stored) {
        seedsCache.add(new Object[] { chunkKey(chunkX, chunkZ), stored });
    }

    /** The models of the stored copies given, for the places that have none made yet (render thread). */
    private void takeSeeds() {
        Object[] seed;
        while ((seed = seedsCache.poll()) != null) {
            long key = (Long) seed[0];
            ChunkBlocks stored = (ChunkBlocks) seed[1];
            Map<Integer, Model> made = madeByChunk.get(key);
            if (made == null) {
                continue;
            }
            java.util.BitSet dirty = dirtyByChunk.get(key);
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
                    dirtyByChunk.put(key, dirty);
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
    boolean pending(int chunkX, int chunkZ) {
        java.util.BitSet dirty = dirtyByChunk.get(chunkKey(chunkX, chunkZ));
        return dirty != null && !dirty.isEmpty();
    }

    /**
     * Whether all that is left of a chunk's models is blocks whose tile entities aren't ready ({@link #waiting}):
     * nothing to do for them until some time passed.
     */
    boolean onlyWaiting(int chunkX, int chunkZ) {
        long key = chunkKey(chunkX, chunkZ);
        java.util.BitSet dirty = dirtyByChunk.get(key);
        Map<Integer, Long> places = waitingCache.get(key);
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
    private final class Around {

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

        /** The lighting pass needs no block or metadata lookup beyond the edge of the copy. */
        int light(int x, int y, int z) {
            int i = index(x, y, z);
            if (i >= 0) {
                return cells[i];
            }
            int light = world.getLightBrightnessForSkyBlocks(x, y, z, 0);
            return (light >> 4 & 15) << 20 | (light >> 20 & 15) << 24;
        }

        /** Absent tiles still mix zero. An uninspectable tile disables sharing of the whole neighbourhood. */
        long mixData(long h, int x, int y, int z) {
            int i = index(x, y, z);
            if (i >= 0 && dataHashes[i] != 0) {
                return ModelTagHash.mix(h, dataHashes[i]);
            }
            TileEntity te = world.getTileEntity(x, y, z);
            if (te == null) {
                return ModelTagHash.mix(h, 0);
            }
            long hash;
            if (i < 0) {
                Long known = outside.get(te);
                if (known != null) {
                    return ModelTagHash.mix(h, known);
                }
                hash = ModelCache.this.dataHash(te, x, y, z);
                if (hash != 0) outside.put(te, hash);
            } else {
                hash = ModelCache.this.dataHash(te, x, y, z);
                dataHashes[i] = hash;
            }
            return hash == 0 ? 0 : ModelTagHash.mix(h, hash);
        }
    }

    /**
     * Renderers can bake position-dependent ambient occlusion into vertex colors. Near zero a rotation can
     * put a corner just below an integer, but adding one rounds it back onto the grid. ArchitectureCraft's
     * sampling then skips a layer at Y=1. Do not spread that shading up a whole wall through the shared cache.
     * Keep each small coordinate separate on its axis, sharing freely along the other axes. Four gives a
     * margin around the observed rounding at coordinates from -2 to 2 for rotated, block-sized shapes.
     */
    static long shadingContext(long context, int x, int y, int z) {
        if (context == 0) {
            return 0;
        }
        int position = shadingAxis(x) | shadingAxis(y) << 4 | shadingAxis(z) << 8;
        return position == 0 ? context : ModelTagHash.mix(context, position);
    }

    private static int shadingAxis(int coordinate) {
        return coordinate >= -4 && coordinate <= 4 ? coordinate + 5 : 0;
    }

    /**
     * What a block's model may depend on but light: the block, what its tile entity keeps, and the blocks and their
     * data in the 3x3x3 cells around it. Blocks alike in all that are drawn alike ({@link #lit} for the light). 0 if
     * it can't be worked out.
     */
    private long context(Around around, int look, int x, int y, int z) {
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
                        // Light is applied separately by lit(). Reading it here forced a world light lookup
                        // at every edge even for an unshared model, and read the metadata twice.
                        int i = around.index(nx, ny, nz);
                        int id = i >= 0 ? ChunkBlocks.blockId(around.cells[i])
                            : Block.getIdFromBlock(around.world.getBlock(nx, ny, nz)) & 0xFFFF;
                        int meta = i >= 0 ? around.blocks.wholeMeta(i) : around.world.getBlockMetadata(nx, ny, nz);
                        h = (h ^ (id | (long) meta << 16)) * 0x100000001B3L;
                        Block block = Block.getBlockById(id);
                        if (block != null && block.hasTileEntity(meta)) {
                            h = around.mixData(h, nx, ny, nz);
                            if (h == 0) return 0;
                        }
                        // Told changed by the game, or given an overlay by GregTech (a casing: no tile entity).
                        Integer version = versionsCache.get(placeKey(nx, ny, nz));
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
    private Model lit(Around around, Model model, int x, int y, int z) {
        int sky = 0, block = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int ny = y + dy;
                    if (ny < 0 || ny > 255) {
                        continue;
                    }
                    int cell = around.light(x + dx, ny, z + dz);
                    sky = Math.max(sky, ChunkBlocks.skyLight(cell));
                    block = Math.max(block, ChunkBlocks.blockLight(cell));
                }
            }
        }
        return lit(model, sky, block);
    }

    private Model lit(Model model, int sky, int block) {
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
        model.darkerCopies++;
        sharedInts += quads.length;
        trimShared();
        return lit;
    }

    /**
     * Whether a model reaches more than a block out of its own: drawn toward something elsewhere (the beam of Draconic
     * Evolution's stabilizer to its core), not to be given to a block that only looks alike, whose beam then pointed
     * the wrong way.
     */
    private boolean reachesOut(Model model) {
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
    static long descriptionHash(net.minecraft.network.Packet packet) {
        try {
            if (packet == null) {
                return 0;
            }
            if (packet instanceof net.minecraft.network.play.server.S35PacketUpdateTileEntity) {
                net.minecraft.nbt.NBTTagCompound tag = ((net.minecraft.network.play.server.S35PacketUpdateTileEntity) packet)
                    .func_148857_g();
                if (tag == null) {
                    return 0;
                }
                return ModelTagHash.withoutCoordinates(tag);
            }
            long hash = ModelTagHash.text(
                0xCBF29CE484222325L,
                packet.getClass()
                    .getName());
            if (packet instanceof FMLProxyPacket) {
                // Forge's writePacketData is empty. The proxy owns the buffer and its reader index.
                FMLProxyPacket proxy = (FMLProxyPacket) packet;
                return ModelTagHash.payload(ModelTagHash.text(hash, proxy.channel()), proxy.payload());
            }
            ByteBuf buffer = io.netty.buffer.Unpooled.buffer();
            try {
                packet.writePacketData(new net.minecraft.network.PacketBuffer(buffer));
                return ModelTagHash.payload(hash, buffer);
            } finally {
                buffer.release();
            }
        } catch (java.io.IOException e) {
            // Let context() decline sharing if the description cannot be inspected.
            throw new IllegalStateException("Cannot serialize tile description", e);
        }
    }

    /**
     * What a tile entity keeps hashed, the hash taken again only after {@link #DATA_HASH_MS} or once the game says the
     * block changed ({@link #versionsCache}). Writing a GregTech machine's data and its description packet takes tens
     * of
     * microseconds; each was taken again at every copy of its chunk and of the three round it (the blocks at their
     * edges), and the models of a big base waited seconds behind it.
     */
    private long dataHash(TileEntity te, int x, int y, int z) {
        long now = System.currentTimeMillis();
        Integer v = versionsCache.get(placeKey(x, y, z));
        int version = v == null ? 0 : v;
        long[] known = dataHashesCache.get(te);
        if (known != null && known[1] == version && now - known[2] < DATA_HASH_MS) {
            return known[0];
        }
        long hash = dataHash(te);
        if (dataHashesCache.size() > 200_000) {
            dataHashesCache.clear();
        }
        dataHashesCache.put(te, new long[] { hash, version, now });
        return hash;
    }

    /** How long a tile entity's data hash is taken as it is ({@link #dataHash(TileEntity, int, int, int)}). */
    private static final long DATA_HASH_MS = 3000;
    /** The hashes of tile entities' data: the hash, the block's version then, when (render thread). */
    private final Map<TileEntity, long[]> dataHashesCache = new java.util.WeakHashMap<>();

    private long dataHash(TileEntity te) {
        // OpenComputers builds a Case description from its server-only machine. On the client it logs an
        // exception internally and can return a partial packet, which cannot identify equivalent models.
        String type = te.getClass()
            .getName();
        if (type.equals("li.cil.oc.common.tileentity.Case")) return 0;
        net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
        te.writeToNBT(tag);
        long hash = ModelTagHash.text(ModelTagHash.withoutCoordinates(tag), type);
        // What the client was sent of it: the state a renderer draws from, which its saved data may not hold (a
        // Railcraft oven's place in its formed structure came after its first model, which was kept).
        hash = ModelTagHash.mix(hash, descriptionHash(te.getDescriptionPacket()));
        return hash == 0 ? 1 : hash;
    }
}
