package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.util.IIcon;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

/**
 * The lid of the cut, made once per chunk and tile and never again for another height: the columns of each chunk
 * drawn block by block (and of one column per cube for each tile from afar) are kept on the card as their runs of
 * blocks, top first; the lid shader finds the run the cut passes through in each column. Moving the cut changes one
 * number, so it is at once at any height; the runs are kept while the map is shown, also without a cut, so turning
 * it on is at once too.
 */
final class FreeViewLid {

    /** Light of the cut's lid, of 15. */
    private static final int CUT_LIGHT = 11;

    private final FreeView owner;

    FreeViewLid(FreeView owner) {
        this.owner = owner;
    }

    private static ByteBuffer from(ByteBuffer buffer, int offset) {
        ByteBuffer view = buffer.duplicate();
        view.order(ByteOrder.nativeOrder());
        view.position(offset);
        return view;
    }

    /** The heads: per column of a slot, where its runs are (23 bits) and how many (9 bits). */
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
    void update(FreeView.Frame f, long deadline) {
        textures();
        missing = false;
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            boolean late = false;
            for (FreeView.Near near : f.near) {
                if (!chunk(near.cx, near.cz, late)) {
                    missing = true;
                }
                late = late || System.nanoTime() > deadline;
            }
            for (FreeView.Tile tile : f.tiles) {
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
                if (oldest == null || oldest.getValue().lastFrame >= owner.frame - 1) {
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
        long k = FreeView.key(cx, cz);
        long time = owner.time(cx, cz);
        Slot slot = chunkSlots.get(k);
        if (slot != null) {
            slot.lastFrame = owner.frame;
            if (slot.time == time) {
                return true;
            }
        }
        FreeColumns c = owner.session.pipeline.columns.get(k);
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
        slot.lastFrame = owner.frame;
        stagedCount = 0;
        for (int column = 0; column < 256; column++) {
            stage(c, column, column, true);
        }
        return store(slot, CHUNK_TEXELS, chunkHeads, time);
    }

    private boolean tile(FreeView.Tile tile, boolean late) {
        long k = FreeView.key(tile.tx, tile.tz) * 8 + tile.level;
        Slot slot = tileSlots.get(k);
        if (slot != null) {
            slot.lastFrame = owner.frame;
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
                long time = owner.time(cx, cz);
                if (time == 0) {
                    continue;
                }
                FreeColumns c = owner.session.pipeline.columns.get(FreeView.key(cx, cz));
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
        slot.lastFrame = owner.frame;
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

    /** Adds a column's runs (at most 256, top first) to the slot being made. */
    private void stage(FreeColumns c, int column, int at, boolean whole) {
        int from = column < 0 ? 0 : c.start[column], to = column < 0 ? 0 : c.start[column + 1];
        int count = to - from;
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
            int address = (block / (RUNS_WIDTH / BLOCK)) * RUNS_WIDTH + (block % (RUNS_WIDTH / BLOCK)) * BLOCK + used;
            putHead(heads, address, count);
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

    /** The 2048 x 4096 texture uses only 23 address bits. Its spare bit marks a 256-run column. */
    static void putHead(ByteBuffer buffer, int address, int count) {
        buffer.put((byte) (address >> 16 | (count == 256 ? 128 : 0)))
            .put((byte) (address >> 8))
            .put((byte) address)
            .put((byte) count);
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
        if (oldest == null || oldest.getValue().lastFrame >= owner.frame - 1) {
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
            asked.add(FreeView.key(cx, cz));
        }
    }

    /** Asks for the columns the lid misses, with the frame's plan. */
    void plan(List<long[]> wanted) {
        for (long k : asked) {
            wanted.add(new long[] { FreeView.JOB_COLUMNS, 0, (int) (k >> 32), (int) k, 500 });
        }
        asked.clear();
    }

    /** Draws the lid of what the frame draws: {@code pass} 0 the solid blocks, 1 the water. */
    void draw(FreeView.Frame f, double centerX, double centerZ, int pass) {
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
        GL20.glUniform1f(FreeShaders.lLayer, owner.cut() - 1);
        GL20.glUniform1f(FreeShaders.lLight, GameLight.of(CUT_LIGHT, 0, GameLight.gamma()));
        float y = (float) (owner.cut() - 0.005 - IsoProjection.REFERENCE_Y);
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
            for (FreeView.Near near : f.near) {
                Slot slot = chunkSlots.get(FreeView.key(near.cx, near.cz));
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
            for (FreeView.Tile tile : f.tiles) {
                Slot slot = tileSlots.get(FreeView.key(tile.tx, tile.tz) * 8 + tile.level);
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
