package WayFarMap.client.map.iso;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import net.minecraft.block.Block;

/**
 * The blocks of one chunk the 3D map is drawn from: every block from the lowest floor the sky can see (under water,
 * leaves and glass) up to the highest block, with their light, and the biome colors of each column. What is below
 * {@link #yMin} counts as solid ground ({@link #filler}); what is above {@link #yMax} is open sky.
 * <p>
 * A cell is an int: block id (bits 0-15), metadata (16-19), block light (20-23), sky light (24-27). Metadata over
 * 15 (EndlessIDs: GregTech's frame boxes keep their material in it) is kept whole in {@link #metas}.
 */
public final class ChunkBlocks {

    private static final int FORMAT_PLAIN = 1, FORMAT_SIDES = 2, FORMAT_SPRITES = 3, FORMAT = 4;
    /**
     * Pictures of block sides kept by earlier versions per cell (format 3: one per view side, 4: one per side of a
     * cube); read past, no longer used.
     */
    private static final int OLD_VIEWS = 4, OLD_PER_CELL = 6;
    /** Cell of air in full daylight. */
    public static final int OPEN_SKY = 15 << 24;

    public final int yMin, yMax;
    public final int[] cells;
    /**
     * Each cell's metadata whole, where any is over 15 (EndlessIDs lets blocks keep 16 bits: a GregTech frame box's
     * material), else null: the cells keep only its low 4 bits.
     */
    short[] metas;
    /** Biome colors of each column (index {@code z * 16 + x}), RGB. */
    public final int[] grass, foliage, water;
    /**
     * Per column, the lowest solid block of the column (id | meta << 16) and its height ({@code (y + 1) << 20}):
     * the ground below {@link #yMin} is drawn from it in layers; 0 until the tracer worked it out.
     */
    final int[] filler = new int[256];
    /**
     * Blocks drawn from their tile entity's data, with the 3D models the game made of them ({@link BlockModels}):
     * their cells (indices into {@link #cells}, ascending), each one's shape (blocks that look the same share one),
     * where each shape's quads start in {@link #modelData} (one more at the end), the quads, and the names of the
     * sprites they use.
     */
    int[] modelCells = new int[0], modelShapes = new int[0], modelOffsets = { 0 }, modelData = new int[0];
    /**
     * Some models are still to be made (they are made a few at a time): the map draws those blocks as plain cubes
     * meanwhile, not by the game's renderers on the render thread.
     */
    boolean modelsPending;
    /** Hashes of what its tile entities keep, by cell, while its models are made (render thread; not stored). */
    long[] modelDataHashes;
    /** The cells to make models of, in their order, worked out at the first making of models from this copy. */
    int[] modelOrder;
    String[] modelSprites = new String[0];
    /** Worked out from the models when first needed (any thread; the same each time): their atlas icons. */
    volatile Object modelIcons;
    /** Per shape of the models, its key from afar ({@link BlockModels#lodKey}), 0 until worked out. */
    volatile int[] modelLod;
    /** Per shape, which part of each side its opaque quads cover ({@link BlockModels#covers}); made when needed. */
    volatile long[] modelCovers;

    void setModels(int[] cells, int[] shapes, int[] offsets, int[] data, String[] sprites) {
        modelCells = cells;
        modelShapes = shapes;
        modelOffsets = offsets;
        modelData = data;
        modelSprites = sprites;
    }

    /** The shape of model {@code n} (of {@link #modelCells}). */
    int shape(int n) {
        return modelShapes[n];
    }

    /** Where model {@code n}'s quads start in {@link #modelData}. */
    int quadsFrom(int n) {
        return modelOffsets[modelShapes[n]];
    }

    /** Where model {@code n}'s quads end in {@link #modelData}. */
    int quadsTo(int n) {
        return modelOffsets[modelShapes[n] + 1];
    }

    /** How many shapes the models have. */
    int shapes() {
        return modelOffsets.length - 1;
    }

    /** The index of the cell's model, -1 if it has none. */
    int model(int cellIndex) {
        return modelCells.length == 0 ? -1 : Math.max(-1, Arrays.binarySearch(modelCells, cellIndex));
    }

    /**
     * Hash of the models, block by block as they look (not how their shapes and sprites happen to be numbered: a
     * copy made again after a restart numbers them otherwise); without their light if {@code quiet}.
     */
    private long modelHash(long h, boolean quiet) {
        // Waiting for a tile entity may end without adding a single quad. The final copy still has to replace
        // its placeholder, even when comparing without light changes.
        if (modelsPending) {
            h = (h ^ 0x50454E44L) * 0x100000001B3L;
        }
        if (modelCells.length == 0) {
            return h;
        }
        h = (h ^ 0x4D4F444CL) * 0x100000001B3L;
        int shapes = shapes();
        long[] shapeHashes = new long[shapes];
        for (int shape = 0; shape < shapes; shape++) {
            long sh = 0xCBF29CE484222325L;
            for (int q = modelOffsets[shape]; q + BlockModels.QUAD <= modelOffsets[shape + 1]; q += BlockModels.QUAD) {
                int head = modelData[q];
                int index = head & 0xFFFFFF;
                sh = (sh ^ (head >>> 24)) * 0x100000001B3L;
                sh = (sh ^ (index < modelSprites.length ? modelSprites[index].hashCode() : index)) * 0x100000001B3L;
                for (int k = 1; k < BlockModels.QUAD; k++) {
                    int value = modelData[q + k];
                    if (quiet && k % 4 == 3) {
                        // The texture coordinate v and the light: v only.
                        value &= 0xFFFF0000;
                    }
                    sh = (sh ^ value) * 0x100000001B3L;
                }
            }
            shapeHashes[shape] = sh;
        }
        for (int n = 0; n < modelCells.length; n++) {
            h = (h ^ modelCells[n]) * 0x100000001B3L;
            long sh = shapeHashes[modelShapes[n]];
            h = (h ^ sh) * 0x100000001B3L;
            h = (h ^ (sh >>> 32)) * 0x100000001B3L;
        }
        return h;
    }

    /** For the log: how the models differ from the old copy's. */
    String modelDiff(ChunkBlocks old) {
        StringBuilder out = new StringBuilder();
        out.append("cells ")
            .append(old.modelCells.length)
            .append("->")
            .append(modelCells.length)
            .append(" pending ")
            .append(old.modelsPending)
            .append("->")
            .append(modelsPending);
        int differ = 0, lightOnly = 0, missing = 0;
        String example = null;
        for (int n = 0; n < modelCells.length; n++) {
            int j = old.model(modelCells[n]);
            if (j < 0) {
                missing++;
                continue;
            }
            int a0 = quadsFrom(n), a1 = quadsTo(n), b0 = old.quadsFrom(j), b1 = old.quadsTo(j);
            if (a1 - a0 != b1 - b0) {
                differ++;
                if (example == null) {
                    example = "cell " + modelCells[n]
                        + " quads "
                        + (b1 - b0) / BlockModels.QUAD
                        + "->"
                        + (a1 - a0) / BlockModels.QUAD;
                }
                continue;
            }
            boolean other = false, light = false;
            for (int k = 0; k < a1 - a0; k++) {
                int va = modelData[a0 + k], vb = old.modelData[b0 + k];
                if (k % BlockModels.QUAD == 0) {
                    va = va >>> 24 ^ modelSprites[va & 0xFFFFFF].hashCode();
                    vb = vb >>> 24 ^ old.modelSprites[vb & 0xFFFFFF].hashCode();
                }
                if (va != vb) {
                    if (k % BlockModels.QUAD % 4 == 3 && (va & 0xFFFF0000) == (vb & 0xFFFF0000)) {
                        light = true;
                    } else {
                        other = true;
                        if (example == null) {
                            example = "cell " + modelCells[n]
                                + " field "
                                + k % BlockModels.QUAD
                                + " "
                                + Integer.toHexString(vb)
                                + "->"
                                + Integer.toHexString(va);
                        }
                    }
                }
            }
            if (other) {
                differ++;
            } else if (light) {
                lightOnly++;
            }
        }
        out.append(" differ ")
            .append(differ)
            .append(" lightOnly ")
            .append(lightOnly)
            .append(" new ")
            .append(missing);
        if (example != null) {
            out.append(" e.g. ")
                .append(example);
        }
        return out.toString();
    }

    /**
     * Whether the models are the same as the old copy's (as they look), but for the light their corners recorded:
     * the map lights them at least as the blocks next to them, and a few corners lit otherwise after a restart had a
     * huge chunk stored and drawn again.
     */
    boolean sameModels(ChunkBlocks old) {
        return old.modelsPending == modelsPending && Arrays.equals(old.modelCells, modelCells)
            && old.modelHash(0, true) == modelHash(0, true);
    }

    public ChunkBlocks(int yMin, int yMax, int[] cells, int[] grass, int[] foliage, int[] water) {
        this.yMin = yMin;
        this.yMax = yMax;
        this.cells = cells;
        this.grass = grass;
        this.foliage = foliage;
        this.water = water;
        skyFromAbove(cells, yMin, yMax);
    }

    /**
     * Raises the sky light of the cells the sky reaches straight down to, to what it is there at least: 15 through
     * air, less through each block that lets some light through (leaves, water, ice), none under a solid block. The
     * light the game had in a chunk can be missing (a lighting mod that works it out later, a chunk lit while the
     * player was far down in a cave): the surface would be drawn black.
     */
    private static void skyFromAbove(int[] cells, int yMin, int yMax) {
        int height = yMax - yMin + 1;
        if (height <= 0 || cells.length < height << 8) {
            return;
        }
        for (int column = 0; column < 256; column++) {
            int light = 15;
            for (int i = ((height - 1) << 8) | column; i >= 0 && light > 0; i -= 256) {
                int cell = cells[i];
                int id = cell & 0xFFFF;
                if (id != 0) {
                    int opacity;
                    try {
                        Block block = Block.getBlockById(id);
                        opacity = block == null ? 0 : block.getLightOpacity();
                    } catch (RuntimeException e) {
                        opacity = 15;
                    }
                    light = Math.max(0, light - opacity);
                }
                if (((cell >>> 24) & 15) < light) {
                    cells[i] = (cell & ~(15 << 24)) | light << 24;
                }
            }
        }
    }

    public static int index(int x, int y, int z, int yMin) {
        return ((y - yMin) << 8) | (z << 4) | x;
    }

    public int cell(int x, int y, int z) {
        return cells[((y - yMin) << 8) | (z << 4) | x];
    }

    /**
     * Whether the cells on all six sides of a cell hold whole opaque blocks (the edges of the copy count as open):
     * glass, microblocks, panes or plants around a block don't hide it.
     */
    static boolean closedIn(int[] cells, int i) {
        int x = i & 15, z = i >> 4 & 15, layer = i >> 8, layers = cells.length >> 8;
        if (x == 0 || x == 15 || z == 0 || z == 15 || layer == 0 || layer == layers - 1) {
            return false;
        }
        return hides(cells[i - 1]) && hides(cells[i + 1])
            && hides(cells[i - 16])
            && hides(cells[i + 16])
            && hides(cells[i - 256])
            && hides(cells[i + 256]);
    }

    private static boolean hides(int cell) {
        return blockId(cell) != 0 && FreeBlocks.opaque(FreeBlocks.key(cell));
    }

    /**
     * Whether a cell is deep inside blocks: closed in, and so are the six cells around it. Nothing of it can be seen
     * (a cut shows its lid, made from the columns), so a block drawn by its model there is left out of the map.
     */
    static boolean deep(int[] cells, int i) {
        return closedIn(cells, i) && closedIn(cells, i - 1)
            && closedIn(cells, i + 1)
            && closedIn(cells, i - 16)
            && closedIn(cells, i + 16)
            && closedIn(cells, i - 256)
            && closedIn(cells, i + 256);
    }

    public static int blockId(int cell) {
        return cell & 0xFFFF;
    }

    /** The metadata of the cell at this index, whole (over 15 with EndlessIDs). */
    int wholeMeta(int index) {
        return metas != null ? metas[index] & 0xFFFF : meta(cells[index]);
    }

    public static int meta(int cell) {
        return (cell >>> 16) & 15;
    }

    public static int blockLight(int cell) {
        return (cell >>> 20) & 15;
    }

    public static int skyLight(int cell) {
        return (cell >>> 24) & 15;
    }

    /** Key of a block look: id and metadata. */
    public static int lookKey(int cell) {
        return cell & 0xFFFFF;
    }

    /**
     * Hash of everything of the copy: the heights kept, the blocks with their light, the biome colors, the models.
     * Copies with the same hash look the same.
     */
    long signature() {
        long h = 0xCBF29CE484222325L;
        h = (h ^ yMin) * 0x100000001B3L;
        h = (h ^ yMax) * 0x100000001B3L;
        for (int[] values : new int[][] { cells, grass, foliage, water }) {
            for (int value : values) {
                h = (h ^ value) * 0x100000001B3L;
            }
        }
        h = modelHash(metadataHash(h), false);
        // 0 stands for "no signature".
        return h == 0 ? 1 : h;
    }

    /**
     * {@link #signature} without what is noise ({@link BlockNoise#quiet}): fluids flowing, leaves marked for decay,
     * light. Copies with the same quiet signature differ at most by that.
     */
    long quietSignature() {
        long h = 0xCBF29CE484222325L;
        h = (h ^ yMin) * 0x100000001B3L;
        h = (h ^ yMax) * 0x100000001B3L;
        for (int cell : cells) {
            h = (h ^ BlockNoise.quiet(cell)) * 0x100000001B3L;
        }
        for (int[] values : new int[][] { grass, foliage, water }) {
            for (int value : values) {
                h = (h ^ value) * 0x100000001B3L;
            }
        }
        h = modelHash(metadataHash(h), true);
        return h == 0 ? 1 : h;
    }

    private long metadataHash(long h) {
        if (metas != null) {
            for (short meta : metas) {
                // The low nibble is already included in cells, with noise removed in the quiet signature.
                h = (h ^ (meta & 0xFFF0)) * 0x100000001B3L;
            }
        }
        return h;
    }

    /**
     * Whether this copy is the old one but for noise: the same heights and colors, cells that differ only by
     * {@link BlockNoise#quiet} or are air or fluid in both (a fluid spreading or drawing back).
     */
    boolean onlyNoiseChanged(ChunkBlocks old) {
        if (old == null || old.yMin != yMin
            || old.yMax != yMax
            || !Arrays.equals(old.grass, grass)
            || !Arrays.equals(old.foliage, foliage)
            || !Arrays.equals(old.water, water)
            || old.modelHash(0, true) != modelHash(0, true)) {
            return false;
        }
        for (int i = 0; i < cells.length; i++) {
            int a = old.cells[i], b = cells[i];
            if ((wholeMeta(i) & 0xFFF0) != (old.wholeMeta(i) & 0xFFF0)) {
                return false;
            }
            if (a != b && BlockNoise.quiet(a) != BlockNoise.quiet(b)
                && !(BlockNoise.airOrLiquid(a) && BlockNoise.airOrLiquid(b))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The blocks that differ from the old copy (block, light or model), in the chunk's own coordinates: {x0, y0,
     * z0, x1, y1, z1}, both ends included; null if the whole chunk is to count (no old copy, other heights or
     * colors), and an empty array if nothing differs.
     */
    int[] changedBox(ChunkBlocks old) {
        if (old == null || old.yMin != yMin
            || old.yMax != yMax
            || !Arrays.equals(old.grass, grass)
            || !Arrays.equals(old.foliage, foliage)
            || !Arrays.equals(old.water, water)) {
            return null;
        }
        int[] box = { 16, 256, 16, -1, -1, -1 };
        for (int i = 0; i < cells.length; i++) {
            if (old.cells[i] != cells[i] || old.wholeMeta(i) != wholeMeta(i)) {
                include(box, i);
            }
        }
        // Models: blocks with a model in one copy only, or another one.
        for (int n = 0; n < modelCells.length; n++) {
            int j = old.model(modelCells[n]);
            if (j < 0
                || !sameRange(modelData, quadsFrom(n), quadsTo(n), old.modelData, old.quadsFrom(j), old.quadsTo(j))) {
                include(box, modelCells[n]);
            }
        }
        for (int cell : old.modelCells) {
            if (model(cell) < 0) {
                include(box, cell);
            }
        }
        if (!Arrays.equals(old.modelSprites, modelSprites)) {
            for (int cell : modelCells) {
                include(box, cell);
            }
        }
        return box[3] < 0 ? new int[0] : box;
    }

    private void include(int[] box, int index) {
        int x = index & 15, z = (index >> 4) & 15, y = yMin + (index >> 8);
        box[0] = Math.min(box[0], x);
        box[1] = Math.min(box[1], y);
        box[2] = Math.min(box[2], z);
        box[3] = Math.max(box[3], x);
        box[4] = Math.max(box[4], y);
        box[5] = Math.max(box[5], z);
    }

    /** Whether this copy is the same as the old one: blocks, light, colors and models. */
    boolean sameAs(ChunkBlocks old) {
        return old != null && old.yMin == yMin
            && old.yMax == yMax
            && Arrays.equals(old.cells, cells)
            && Arrays.equals(old.metas, metas)
            && Arrays.equals(old.grass, grass)
            && Arrays.equals(old.foliage, foliage)
            && Arrays.equals(old.water, water)
            && sameModels(old);
    }

    /**
     * Whether a block (id and metadata) differs from the old copy, or the heights kept: light and colors don't
     * count. Such a change may let blocks around be seen that weren't (a roof taken off).
     */
    boolean blocksDiffer(ChunkBlocks old) {
        if (old == null || old.yMin != yMin || old.yMax != yMax) {
            return true;
        }
        for (int i = 0; i < cells.length; i++) {
            if (lookKey(cells[i]) != lookKey(old.cells[i])) {
                return true;
            }
        }
        return !Arrays.equals(old.metas, metas);
    }

    public byte[] encode() {
        // Layer by layer and field by field: long runs of the same bytes compress far better.
        byte[] models = encodeModels();
        byte[] raw = new byte[5 + cells.length * 4 + 3 * 3 * 256 + 8 + models.length];
        raw[0] = FORMAT;
        raw[1] = (byte) (yMin >> 8);
        raw[2] = (byte) yMin;
        raw[3] = (byte) (yMax >> 8);
        raw[4] = (byte) yMax;
        int n = 5;
        for (int shift = 0; shift < 32; shift += 8) {
            for (int cell : cells) {
                raw[n++] = (byte) (cell >>> shift);
            }
        }
        for (int[] colors : new int[][] { grass, foliage, water }) {
            for (int shift = 16; shift >= 0; shift -= 8) {
                for (int color : colors) {
                    raw[n++] = (byte) (color >>> shift);
                }
            }
        }
        // Where earlier versions kept pictures of block sides: none (generation and count 0), so they still read it.
        n = putInt(raw, n, 0);
        n = putInt(raw, n, 0);
        // After all the rest: copies of older versions of the map, which don't know them, read without them.
        System.arraycopy(models, 0, raw, n, models.length);
        Deflater deflater = new Deflater(6);
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length / 8 + 64);
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) {
                bytes.write(buffer, 0, deflater.deflate(buffer));
            }
            return bytes.toByteArray();
        } finally {
            deflater.end();
        }
    }

    static boolean sameRange(int[] a, int aFrom, int aTo, int[] b, int bFrom, int bTo) {
        if (aTo - aFrom != bTo - bFrom) {
            return false;
        }
        for (int i = 0; i < aTo - aFrom; i++) {
            if (a[aFrom + i] != b[bFrom + i]) {
                return false;
            }
        }
        return true;
    }

    private static final int MODELS_MAGIC = 0x4D4F444C, MODELS_VERSION = 7;

    private byte[] encodeModels() {
        if (modelCells.length == 0 && !modelsPending && metas == null) {
            return new byte[0];
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(modelData.length * 4 + 64);
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(bytes)) {
            out.writeInt(MODELS_MAGIC);
            out.writeByte(MODELS_VERSION);
            out.writeByte(modelsPending ? 1 : 0);
            out.writeInt(modelSprites.length);
            for (String name : modelSprites) {
                out.writeUTF(name);
            }
            out.writeInt(modelCells.length);
            for (int cell : modelCells) {
                out.writeInt(cell);
            }
            out.writeInt(modelOffsets.length - 1);
            for (int shape : modelShapes) {
                out.writeInt(shape);
            }
            for (int offset : modelOffsets) {
                out.writeInt(offset);
            }
            out.writeInt(modelData.length);
            // Field by field of the quads: alike values next to each other compress better.
            for (int field = 0; field < BlockModels.QUAD; field++) {
                for (int i = field; i < modelData.length; i += BlockModels.QUAD) {
                    out.writeInt(modelData[i]);
                }
            }
            // Version 4: the whole metadata, if any is over 15, high bytes then low bytes.
            out.writeByte(metas == null ? 0 : 1);
            if (metas != null) {
                for (short meta : metas) {
                    out.writeByte(meta >> 8);
                }
                for (short meta : metas) {
                    out.writeByte(meta);
                }
            }
        } catch (IOException e) {
            return new byte[0];
        }
        return bytes.toByteArray();
    }

    /** The models after the rest, if there are (none in copies made before they were recorded). */
    private void decodeModels(DataInputStream in) throws IOException {
        int magic;
        try {
            magic = in.readInt();
        } catch (EOFException e) {
            return;
        }
        int version = magic == MODELS_MAGIC ? in.readUnsignedByte() : -1;
        if (version < 1 || version > MODELS_VERSION) {
            return;
        }
        try {
            if (version >= 2) {
                modelsPending = in.readUnsignedByte() != 0;
            }
            int sprites = in.readInt();
            if (sprites < 0 || sprites > 1 << 16) {
                return;
            }
            String[] names = new String[sprites];
            for (int i = 0; i < sprites; i++) {
                names[i] = in.readUTF();
            }
            int count = in.readInt();
            if (count < 0 || count > cells.length) {
                return;
            }
            int[] modelCellsRead = new int[count], shapes = new int[count];
            for (int i = 0; i < count; i++) {
                modelCellsRead[i] = in.readInt();
            }
            int shapeCount = count;
            if (version >= 3) {
                shapeCount = in.readInt();
                if (shapeCount < 0 || shapeCount > count) {
                    return;
                }
                for (int i = 0; i < count; i++) {
                    shapes[i] = in.readInt();
                    if (shapes[i] < 0 || shapes[i] >= shapeCount) {
                        return;
                    }
                }
            } else {
                // Before shapes were shared: one each.
                for (int i = 0; i < count; i++) {
                    shapes[i] = i;
                }
            }
            int[] offsets = new int[shapeCount + 1];
            for (int i = 0; i <= shapeCount; i++) {
                offsets[i] = in.readInt();
            }
            int length = in.readInt();
            if (length < 0 || length % BlockModels.QUAD != 0 || length > 64 << 20 || offsets[shapeCount] != length) {
                return;
            }
            int[] data = new int[length];
            for (int field = 0; field < BlockModels.QUAD; field++) {
                for (int i = field; i < length; i += BlockModels.QUAD) {
                    data[i] = in.readInt();
                }
            }
            if (version < 7) {
                // Before version 7 overlays lay in their casing's plane or were moved in front of it (by 1/256, by
                // 1/128, in the order drawn): layered, and put back in the plane, quads up to 1/32 of a block apart
                // taken as one (models of a few quads; big ones drawn by tile entities are left as they were).
                for (int i = 0; i < shapeCount; i++) {
                    if (offsets[i] >= 0 && offsets[i] <= offsets[i + 1]
                        && offsets[i + 1] <= length
                        && offsets[i + 1] - offsets[i] <= 256 * BlockModels.QUAD) {
                        ModelQuads.layerOverlays(data, offsets[i], offsets[i + 1], 8);
                    }
                }
            }
            setModels(modelCellsRead, shapes, offsets, data, names);
            if (version >= 4 && in.readUnsignedByte() == 1) {
                byte[] high = new byte[cells.length], low = new byte[cells.length];
                in.readFully(high);
                in.readFully(low);
                short[] read = new short[cells.length];
                for (int i = 0; i < read.length; i++) {
                    read[i] = (short) ((high[i] & 0xFF) << 8 | low[i] & 0xFF);
                }
                metas = read;
            }
        } catch (EOFException e) {
            // Cut short: without models.
        }
    }

    private static int putInt(byte[] raw, int n, int value) {
        raw[n] = (byte) (value >>> 24);
        raw[n + 1] = (byte) (value >>> 16);
        raw[n + 2] = (byte) (value >>> 8);
        raw[n + 3] = (byte) value;
        return n + 4;
    }

    public static ChunkBlocks decode(byte[] data) throws IOException {
        Inflater inflater = new Inflater();
        // Buffered: the models are read an int at a time, each byte of which went through the inflater on its own
        // (most of the time a chunk took to unpack).
        try (DataInputStream in = new DataInputStream(
            new java.io.BufferedInputStream(
                new InflaterInputStream(new ByteArrayInputStream(data), inflater, 8192),
                16384))) {
            int format = in.readUnsignedByte();
            if (format < FORMAT_PLAIN || format > FORMAT) {
                throw new IOException("Unknown chunk format " + format);
            }
            int yMin = in.readShort();
            int yMax = in.readShort();
            if (yMin < 0 || yMax > 255 || yMax < yMin) {
                throw new IOException("Bad chunk height " + yMin + ".." + yMax);
            }
            int[] cells = new int[(yMax - yMin + 1) << 8];
            byte[] plane = new byte[cells.length];
            for (int shift = 0; shift < 32; shift += 8) {
                in.readFully(plane);
                for (int i = 0; i < cells.length; i++) {
                    cells[i] |= (plane[i] & 0xFF) << shift;
                }
            }
            int[][] colors = new int[3][256];
            byte[] channel = new byte[256];
            for (int[] color : colors) {
                for (int shift = 16; shift >= 0; shift -= 8) {
                    in.readFully(channel);
                    for (int i = 0; i < 256; i++) {
                        color[i] |= (channel[i] & 0xFF) << shift;
                    }
                }
            }
            ChunkBlocks blocks = new ChunkBlocks(yMin, yMax, cells, colors[0], colors[1], colors[2]);
            if (format != FORMAT_PLAIN) {
                // Pictures of block sides of earlier versions: generation, count, cells and ids, skipped.
                in.readInt();
                int faces = in.readInt();
                if (faces < 0 || faces > cells.length) {
                    throw new IOException("Bad face count " + faces);
                }
                int skip = faces * (1 + (format == FORMAT_SPRITES ? OLD_VIEWS : OLD_PER_CELL)) * 4;
                while (skip > 0) {
                    int skipped = in.skipBytes(skip);
                    if (skipped <= 0) {
                        throw new IOException("Truncated faces");
                    }
                    skip -= skipped;
                }
                if (format == FORMAT) {
                    blocks.decodeModels(in);
                }
            }
            return blocks;
        } finally {
            inflater.end();
        }
    }

    /** Memory it takes, roughly, in ints. */
    int weight() {
        // Charge derived arrays up front: eviction must subtract the same weight even after first use.
        int shapes = modelOffsets.length - 1;
        return cells.length + 4 * 256
            + (metas == null ? 0 : (metas.length + 1) / 2)
            + modelCells.length
            + modelShapes.length
            + modelOffsets.length
            + modelData.length
            + modelSprites.length * 2
            + shapes * (1 + 24 * 2)
            + (modelDataHashes == null ? 0 : modelDataHashes.length * 2)
            + (modelOrder == null ? 0 : modelOrder.length);
    }
}
