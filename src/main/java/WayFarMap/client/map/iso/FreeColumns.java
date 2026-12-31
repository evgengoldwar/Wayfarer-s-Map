package WayFarMap.client.map.iso;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

/**
 * A chunk's columns as the free 3D view sees them from afar and in the cut: from the top down, runs of the same block
 * (blocks seen from afar only, {@link FreeBlocks#look}), down to the bottom of the world (the ground under what is kept
 * is one run). A few kilobytes per chunk instead of the chunk's blocks: the view from afar and the lid of the cut are
 * made from these, at once, for any height. Immutable; built off the render thread.
 */
final class FreeColumns {

    /** When the chunk was recorded ({@link BlockStore#time}). */
    final long time;
    /** Lowest and highest height kept of the chunk, as recorded. */
    final int yMin, yMax;
    /** Where each column's runs start ({@code z * 16 + x}), and the end. */
    final int[] start;
    /** Per run: top << 24 | bottom << 16 | palette index. */
    final int[] runs;
    /** Per run: the tint of its blocks (RGB 565). */
    final short[] tints;
    /** Per run as the cut's lid keeps it (top, bottom, material): made on the render thread when first needed. */
    int[] lid;
    /**
     * Built from the blocks with every model's colors known, to be kept on disk ({@link FreeColumnsCache}); false for
     * ones read from there and for ones made before the atlas was read (made again later).
     */
    final boolean toSave;

    private FreeColumns(long time, int yMin, int yMax, int[] start, int[] runs, short[] tints, boolean toSave) {
        this.toSave = toSave;
        this.time = time;
        this.yMin = yMin;
        this.yMax = yMax;
        this.start = start;
        this.runs = runs;
        this.tints = tints;
    }

    /** Missing data for one corrupt chunk revision. Never save a placeholder to disk. */
    static FreeColumns empty(long time) {
        return new FreeColumns(time, 0, -1, new int[257], new int[0], new short[0], false);
    }

    static int top(int run) {
        return run >>> 24;
    }

    static int bottom(int run) {
        return run >>> 16 & 255;
    }

    static int index(int run) {
        return run & 0xFFFF;
    }

    long bytes() {
        return 64 + start.length * 4L + runs.length * 6L;
    }

    /** The run of the column holding height y, -1 if none. */
    int at(int column, int y) {
        for (int r = start[column]; r < start[column + 1]; r++) {
            int run = runs[r];
            if (bottom(run) <= y) {
                return top(run) >= y ? r : -1;
            }
        }
        return -1;
    }

    /** Highest block of the column (any kind seen from afar), -1 if none. */
    int highest(int column) {
        return start[column] == start[column + 1] ? -1 : top(runs[start[column]]);
    }

    // ---------------------------------------------------------------- building

    /** Builds a chunk's columns from its blocks. Any thread, with that thread's access. */
    static FreeColumns build(FreeAccess access, ChunkBlocks blocks, int cx, int cz, long time) {
        int[] start = new int[257];
        int capacity = 1024, count = 0;
        int[] runs = new int[capacity];
        short[] tints = new short[capacity];
        int ox = cx << 4, oz = cz << 4;
        // Per block (id, meta), the key from afar its models gave: blocks deep inside have no model of their own.
        java.util.HashMap<Integer, Integer> modelKeys = null;
        boolean exact = true;
        for (int column = 0; column < 256; column++) {
            start[column] = count;
            int x = column & 15, z = column >> 4;
            int runIndex = -1, runTop = -1, runTint = 0;
            for (int y = blocks.yMax; y >= blocks.yMin; y--) {
                int key = FreeBlocks.key(blocks.cell(x, y, z));
                if (FreeBlocks.draw(key) == FreeBlocks.DRAW_SPECIAL && blocks.modelCells.length > 0) {
                    // Drawn from its model: as the model looks (left out if small and thin).
                    int model = blocks.model(ChunkBlocks.index(x, y, z, blocks.yMin));
                    if (model >= 0) {
                        int lod = ModelLod.lodKey(blocks, model, key);
                        if (lod > 0) {
                            // Only a model with colors: one left out (thin, see-through) would leave out the cells of
                            // the same block not drawn yet, as holes from afar (an ArchitectureCraft roof).
                            if (modelKeys == null) {
                                modelKeys = new java.util.HashMap<>();
                            }
                            modelKeys.putIfAbsent(key, lod);
                        }
                        if (lod < 0) {
                            exact = false;
                        }
                        if (lod == 0) {
                            key = 0;
                        } else if (lod > 0) {
                            key = lod;
                        }
                    } else if (modelKeys != null) {
                        Integer like = modelKeys.get(key);
                        if (like != null) {
                            key = like;
                        }
                    }
                }
                if (key == 0 || FreeBlocks.look(key) == FreeBlocks.LOOK_NONE) {
                    if (runIndex >= 0) {
                        if (count == runs.length) {
                            runs = Arrays.copyOf(runs, count * 2);
                            tints = Arrays.copyOf(tints, count * 2);
                        }
                        runs[count] = runTop << 24 | (y + 1) << 16 | runIndex;
                        tints[count++] = (short) runTint;
                        runIndex = -1;
                    }
                    continue;
                }
                int index = Palette.index(key);
                if (index == runIndex) {
                    continue;
                }
                if (runIndex >= 0) {
                    if (count == runs.length) {
                        runs = Arrays.copyOf(runs, count * 2);
                        tints = Arrays.copyOf(tints, count * 2);
                    }
                    runs[count] = runTop << 24 | (y + 1) << 16 | runIndex;
                    tints[count++] = (short) runTint;
                }
                runIndex = index;
                runTop = y;
                runTint = FreeBlocks.to565(key >>> 20 != 0 ? 0xFFFFFF : tint(access, key, ox + x, y, oz + z));
            }
            // The ground under what is kept: one run down to the bottom.
            int filler = blocks.yMin > 0 ? Palette.index(FreeAccess.filler(blocks, x, z)) : -1;
            if (runIndex >= 0 && runIndex == filler) {
                runIndex = filler;
                // The run goes on down.
                if (count == runs.length) {
                    runs = Arrays.copyOf(runs, count * 2);
                    tints = Arrays.copyOf(tints, count * 2);
                }
                runs[count] = runTop << 24 | runIndex;
                tints[count++] = (short) runTint;
                continue;
            }
            if (runIndex >= 0) {
                if (count + 1 >= runs.length) {
                    runs = Arrays.copyOf(runs, count * 2 + 2);
                    tints = Arrays.copyOf(tints, count * 2 + 2);
                }
                runs[count] = runTop << 24 | blocks.yMin << 16 | runIndex;
                tints[count++] = (short) runTint;
            }
            if (filler >= 0) {
                if (count == runs.length) {
                    runs = Arrays.copyOf(runs, count * 2);
                    tints = Arrays.copyOf(tints, count * 2);
                }
                runs[count] = (blocks.yMin - 1) << 24 | filler;
                tints[count++] = (short) 0xFFFF;
            }
        }
        start[256] = count;
        return new FreeColumns(
            time,
            blocks.yMin,
            blocks.yMax,
            start,
            Arrays.copyOf(runs, count),
            Arrays.copyOf(tints, count),
            exact);
    }

    // ---------------------------------------------------------------- on disk

    // WFC1: two heights, run count, 257 low words of offsets, palette length. Even a full chunk has
    // at most 65,535 palette entries, 12 bytes per model key and 6 bytes per run.
    static final int HEADER_BYTES = 8 + 257 * 2 + 2;
    static final int MAX_BYTES = HEADER_BYTES + 65535 * 12 + 65536 * 6;

    /**
     * The columns as bytes that stay good from one game to the next: the blocks of the runs by their keys (a model's
     * look by its two colors, as its id in {@link BlockModels} is only for this game). Not compressed.
     */
    byte[] pack() {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(HEADER_BYTES + runs.length * 6 + 64);
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        try {
            out.writeShort(yMin);
            out.writeShort(yMax);
            out.writeInt(runs.length);
            for (int s : start) {
                out.writeShort(s);
            }
            // The blocks of this chunk, numbered from 0 here.
            HashMap<Integer, Integer> local = new HashMap<>();
            List<Integer> keys = new ArrayList<>();
            short[] numbers = new short[runs.length];
            for (int r = 0; r < runs.length; r++) {
                int index = index(runs[r]);
                Integer n = local.get(index);
                if (n == null) {
                    n = keys.size();
                    local.put(index, n);
                    keys.add(Palette.key(index));
                }
                numbers[r] = (short) (int) n;
            }
            out.writeShort(keys.size());
            for (int key : keys) {
                out.writeInt(key);
                if (key >>> 20 != 0) {
                    int[] colors = ModelLod.lodColors(key);
                    out.writeInt(colors == null ? 0 : colors[0]);
                    out.writeInt(colors == null ? 0 : colors[1]);
                }
            }
            for (int r = 0; r < runs.length; r++) {
                out.writeByte(top(runs[r]));
                out.writeByte(bottom(runs[r]));
                out.writeShort(numbers[r]);
                out.writeShort(tints[r]);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    /** Columns from {@link #pack()}'s bytes; null if they make no sense. */
    static FreeColumns unpack(byte[] data, long time) {
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(data);
        try {
            int yMin = in.getShort(), yMax = in.getShort();
            int count = in.getInt();
            if (yMin < 0 || yMax < yMin || yMax > 255 || count < 0 || count > 256 * (yMax + 1)) {
                return null;
            }
            int[] start = new int[257];
            for (int i = 0; i < start.length; i++) {
                int offset = in.getShort() & 0xFFFF;
                // Only the final offset can reach 65,536. WFC1 already stores that value in full in count.
                if (i == 256 && count == 65536 && offset == 0) {
                    offset = count;
                }
                int previous = i == 0 ? 0 : start[i - 1];
                if (offset < previous || offset > count || offset - previous > 256 || i == 0 && offset != 0) {
                    return null;
                }
                start[i] = offset;
            }
            int paletteSize = in.getShort() & 0xFFFF;
            if (start[256] != count || paletteSize > count || in.remaining() < paletteSize * 4 + count * 6) {
                return null;
            }
            // Validate before allocating global palette or model IDs that live for the whole game.
            int palette = in.position();
            for (int i = 0; i < paletteSize; i++) {
                int key = in.getInt();
                if (key >>> 20 != 0) {
                    in.getLong();
                }
            }
            if (in.remaining() != count * 6) {
                return null;
            }
            int[] runs = new int[count];
            short[] tints = new short[count];
            for (int column = 0; column < 256; column++) {
                int ceiling = yMax + 1;
                for (int r = start[column]; r < start[column + 1]; r++) {
                    int run = in.getInt();
                    if (index(run) >= paletteSize || bottom(run) > top(run) || top(run) >= ceiling) {
                        return null;
                    }
                    runs[r] = run;
                    tints[r] = in.getShort();
                    ceiling = bottom(run);
                }
            }
            in.position(palette);
            int[] indices = new int[paletteSize];
            for (int i = 0; i < indices.length; i++) {
                int key = in.getInt();
                if (key >>> 20 != 0) {
                    int top = in.getInt(), side = in.getInt();
                    int id = top == 0 && side == 0 ? 0 : ModelLod.lodId(top, side);
                    key = id == 0 ? key & 0xFFFFF : (key & 0xFFFFF) | id << 20;
                }
                indices[i] = Palette.index(key);
            }
            for (int r = 0; r < count; r++) {
                runs[r] = runs[r] & 0xFFFF0000 | indices[index(runs[r])];
            }
            return new FreeColumns(time, yMin, yMax, start, runs, tints, false);
        } catch (java.nio.BufferUnderflowException e) {
            return null;
        }
    }

    /** The color a block is tinted with where it is (grass, leaves, water by the biome). */
    private static int tint(FreeAccess access, int key, int x, int y, int z) {
        try {
            Block block = Block.getBlockById(key & 0xFFFF);
            return block == null ? 0xFFFFFF : block.colorMultiplier(access, x, y, z) & 0xFFFFFF;
        } catch (Throwable t) {
            return 0xFFFFFF;
        }
    }

    // ---------------------------------------------------------------- the blocks in runs

    /** The blocks found in runs, by index: all threads share it; indices stay as long as the game runs. */
    static final class Palette {

        private static final ConcurrentHashMap<Integer, Integer> INDICES = new ConcurrentHashMap<>();
        /**
         * Read without a lock by every builder (each cell of a tile): replaced whole when they grow, written under the
         * lock; an index is published in {@link #INDICES} only after its key is in place.
         */
        private static volatile int[] keys = new int[256];
        private static int size;

        private Palette() {}

        static int index(int key) {
            Integer index = INDICES.get(key);
            if (index != null) {
                return index;
            }
            synchronized (Palette.class) {
                index = INDICES.get(key);
                if (index != null) {
                    return index;
                }
                if (size >= 0xFFFF) {
                    return 0;
                }
                if (size == keys.length) {
                    int[] k = Arrays.copyOf(keys, size * 2);
                    k[size] = key;
                    keys = k;
                } else {
                    keys[size] = key;
                }
                INDICES.put(key, size);
                return size++;
            }
        }

        static int key(int index) {
            int[] k = keys;
            return index < k.length ? k[index] : 0;
        }

        /** Average color of the block's top (ARGB). Any thread, once the atlas colors are ready. */
        static int top(int index) {
            return color(index, 1);
        }

        /** Average color of the block's sides (ARGB). */
        static int side(int index) {
            return color(index, 2);
        }

        private static int color(int index, int side) {
            FreeBlocks.Colors colors = FreeBlocks.colors();
            if (!colors.cacheable()) {
                return work(index, side);
            }
            AtomicIntegerArray palette = side == 1 ? colors.tops : colors.sides;
            int value = palette.get(index);
            if (value == 0) {
                value = work(index, side);
                palette.set(index, value);
            }
            return value;
        }

        private static int work(int index, int side) {
            int[] model = ModelLod.lodColors(key(index));
            if (model != null) {
                int value = model[side == 1 ? 0 : 1];
                logColor(index, side, "model", value);
                return value;
            }
            IIcon icon = FreeBlocks.icon(key(index) & 0xFFFFF, side);
            int value = FreeBlocks.average(icon);
            if (value == 0) {
                logColor(
                    index,
                    side,
                    "guess (" + (icon == null ? "no icon" : "icon " + icon.getIconName() + " empty") + ")",
                    0x01808080);
                return 0x01808080;
            }
            logColor(index, side, "icon " + (icon == null ? "?" : icon.getIconName()), value);
            return value;
        }

        private static void logColor(int index, int side, String from, int color) {
            if (ViewLog.on()) {
                int key = key(index);
                ViewLog.once(
                    "color " + key + " " + side,
                    "LOD_COLOR",
                    ViewLog.block(key) + (key > 0xFFFFF ? " (as its model looks)" : "")
                        + (side == 1 ? " top" : " side")
                        + " #"
                        + String.format("%06x", color & 0xFFFFFF)
                        + " from "
                        + from);
            }
        }
    }
}
