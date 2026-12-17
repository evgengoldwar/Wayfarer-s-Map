package WayFarMap.client.map.iso;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.shader.TesselatorVertexState;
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
final class BlockModels {

    private BlockModels() {}

    /** Ints per quad: the sprite and pass, then 4 corners of 4 ints. */
    static final int QUAD = 17;
    /** At most this many ints of models per chunk (a huge LittleTiles build is kept in part rather than not at all). */
    private static final int MAX_INTS = 4 << 20;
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
    private static Field isDrawing, vertexCount;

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

    /** One block's model as made: its quads, with sprite indices into its own names. */
    private static final class Model {

        final int lookKey;
        final int[] quads;
        final String[] sprites;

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
    private static final Map<Long, java.util.Set<Integer>> DIRTY = new HashMap<>();
    private static World listened;
    /** Time for making models per chunk copy: the rest is made at the next copies. */
    private static final long BUDGET_NANOS = 6_000_000L;

    private static long chunkKey(int cx, int cz) {
        return (long) cx << 32 | (cz & 0xFFFFFFFFL);
    }

    private static void markDirty(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return;
        }
        long key = chunkKey(x >> 4, z >> 4);
        if (!MADE.containsKey(key)) {
            return;
        }
        DIRTY.computeIfAbsent(key, k -> new java.util.HashSet<>())
            .add(y << 8 | (z & 15) << 4 | (x & 15));
    }

    private static void forgetChunk(int cx, int cz) {
        long key = chunkKey(cx, cz);
        MADE.remove(key);
        DIRTY.remove(key);
    }

    /** Listens to the world for blocks the game draws again: their models are made again. */
    private static void listen(World world) {
        if (world == listened) {
            return;
        }
        MADE.clear();
        DIRTY.clear();
        listened = world;
        world.addWorldAccess(new net.minecraft.world.IWorldAccess() {

            @Override
            public void markBlockForUpdate(int x, int y, int z) {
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
            public void markBlockForRenderUpdate(int x, int y, int z) {
                markBlockForUpdate(x, y, z);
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
     */
    static void capture(World world, Chunk chunk, ChunkBlocks blocks) {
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
        long started = System.nanoTime();
        long key = chunkKey(chunk.xPosition, chunk.zPosition);
        Map<Integer, Model> made = MADE.get(key);
        if (made == null) {
            MADE.put(key, made = new HashMap<>());
        }
        java.util.Set<Integer> dirty = DIRTY.remove(key);
        java.util.Set<Integer> stillDirty = null;
        Map<Integer, Model> kept = new HashMap<>();
        int ox = chunk.xPosition << 4, oz = chunk.zPosition << 4;
        int[] cells = blocks.cells;
        List<String> names = new ArrayList<>();
        Map<String, Integer> nameIndex = new HashMap<>();
        int[] modelCells = new int[16];
        int[] offsets = new int[17];
        int count = 0;
        int[] data = new int[1024];
        int size = 0;
        RenderBlocks renderBlocks = null;
        int worldPass = RenderPass.world();
        int madeNow = 0, reused = 0;
        try {
            for (int i = 0; i < cells.length && size < MAX_INTS; i++) {
                int cell = cells[i];
                int look = FreeBlocks.key(cell);
                if (ChunkBlocks.blockId(cell) == 0 || FreeBlocks.draw(look) != FreeBlocks.DRAW_SPECIAL) {
                    continue;
                }
                int lx = i & 15, lz = i >> 4 & 15, y = blocks.yMin + (i >> 8);
                int place = y << 8 | lz << 4 | lx;
                Model model = made.get(place);
                boolean fresh = model != null && model.lookKey == look && (dirty == null || !dirty.contains(place));
                if (!fresh) {
                    boolean inTime = System.nanoTime() - started < BUDGET_NANOS;
                    if (inTime) {
                        if (renderBlocks == null) {
                            renderBlocks = new RenderBlocks(world);
                        }
                        model = make(world, chunk, tessellator, renderBlocks, sprites, look, ox + lx, y, oz + lz);
                        madeNow++;
                    } else {
                        // Made at the next copy; meanwhile the one before, if it is of the same block.
                        if (stillDirty == null) {
                            stillDirty = new java.util.HashSet<>();
                        }
                        stillDirty.add(place);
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
                kept.put(place, model);
                if (model.quads.length == 0) {
                    continue;
                }
                int[] remap = new int[model.sprites.length];
                for (int n = 0; n < remap.length; n++) {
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
                for (int q = 0; q < model.quads.length; q += QUAD) {
                    int head = model.quads[q];
                    data[size] = (head & 0xFF000000) | remap[head & 0xFFFFFF];
                    System.arraycopy(model.quads, q + 1, data, size + 1, QUAD - 1);
                    size += QUAD;
                }
                if (count == modelCells.length) {
                    modelCells = Arrays.copyOf(modelCells, count * 2);
                    offsets = Arrays.copyOf(offsets, count * 2 + 1);
                }
                modelCells[count] = i;
                offsets[count] = start;
                count++;
                offsets[count] = size;
            }
        } finally {
            RenderPass.setWorld(worldPass);
        }
        // Only the blocks there now are kept: removed ones are forgotten.
        MADE.put(key, kept);
        if (stillDirty != null) {
            DIRTY.computeIfAbsent(key, k -> new java.util.HashSet<>())
                .addAll(stillDirty);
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
            Arrays.copyOf(offsets, count + 1),
            Arrays.copyOf(data, size),
            names.toArray(new String[0]));
    }

    /** Makes a block's model by its renderer; null if it isn't drawn from its tile entity. */
    private static Model make(World world, Chunk chunk, Tessellator tessellator, RenderBlocks renderBlocks,
        SpriteIndex sprites, int look, int x, int y, int z) {
        Block block = chunk.getBlock(x & 15, y, z & 15);
        int meta = look >>> 16 & 15;
        boolean byTileEntity;
        try {
            byTileEntity = block.hasTileEntity(meta) && world.getTileEntity(x, y, z) != null;
        } catch (RuntimeException e) {
            byTileEntity = false;
        }
        if (!byTileEntity) {
            return new Model(look, new int[0], new String[0]);
        }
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
            TesselatorVertexState state = draw(tessellator, renderBlocks, block, x, y, z);
            if (state == null || !state.getHasTexture()) {
                continue;
            }
            int[] raw = state.getRawBuffer();
            int vertices = state.getVertexCount();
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
                    int light = state.getHasBrightness() ? raw[b + 7] : 0xF000F0;
                    int sky = light >> 20 & 15, blockLight = light >> 4 & 15;
                    int color = state.getHasColor() ? argb(raw[b + 5]) : 0xFFFFFFFF;
                    data[size++] = pos(px) << 16 | pos(py) & 0xFFFF;
                    data[size++] = pos(pz) << 16 | uv(du == 0 ? 0 : (u - u0) / du);
                    data[size++] = uv(dv == 0 ? 0 : (w - v0) / dv) << 16 | sky << 4 | blockLight;
                    data[size++] = color;
                }
            }
        }
        return new Model(look, Arrays.copyOf(data, size), names.toArray(new String[0]));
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
    private static TesselatorVertexState draw(Tessellator tessellator, RenderBlocks renderBlocks, Block block, int x,
        int y, int z) {
        boolean started = false;
        try {
            tessellator.startDrawingQuads();
            started = true;
            tessellator.setTranslation(-x, -y, -z);
            renderBlocks.renderBlockByRenderType(block, x, y, z);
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
            return tessellator.getVertexState(0, 0, 0);
        } catch (Throwable t) {
            if (!failedLogged) {
                failedLogged = true;
                WayFarMap.LOG.debug("3D map: the model of {} could not be recorded", block.getUnlocalizedName(), t);
            }
            return null;
        } finally {
            tessellator.setTranslation(0, 0, 0);
            if (started) {
                discard(tessellator);
            }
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
    static boolean draw(Tessellator tessellator, ChunkBlocks blocks, int model, int pass, int x, int y, int z,
        FreeAccess access) {
        if (DEBUG) {
            WayFarMap.LOG.info("3D map models: drawing model {} pass {} at {} {} {}", model, pass, x, y, z);
        }
        int[] data = blocks.modelData;
        int from = blocks.modelOffsets[model], to = blocks.modelOffsets[model + 1];
        TextureMap atlas = atlas();
        if (atlas == null) {
            return false;
        }
        IIcon[] icons = new IIcon[blocks.modelSprites.length];
        boolean any = false;
        float[] p = new float[12];
        for (int q = from; q + QUAD <= to; q += QUAD) {
            int head = data[q];
            if ((head >>> 24) != pass) {
                continue;
            }
            int index = head & 0xFFFFFF;
            if (index >= icons.length) {
                continue;
            }
            IIcon icon = icons[index];
            if (icon == null) {
                icon = icons[index] = atlas.getAtlasSprite(blocks.modelSprites[index]);
            }
            float u0 = icon.getMinU(), du = icon.getMaxU() - u0, v0 = icon.getMinV(), dv = icon.getMaxV() - v0;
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
            any = true;
        }
        return any;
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
