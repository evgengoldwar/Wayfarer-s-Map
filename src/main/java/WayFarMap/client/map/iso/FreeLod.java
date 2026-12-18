package WayFarMap.client.map.iso;

import java.util.Arrays;

/**
 * Builds the free 3D view from afar, off the render thread: a tile of chunks as cubes of {@code v} blocks
 * (1, 2, 4...), each the color its blocks show (the average of their textures, tinted as the game tints them), lit by
 * the sky. Neighbouring sides of the same color are drawn as one, so a tile is a few thousand quads. Made from the
 * chunks' {@link FreeColumns}, so it has what the view up close has: snow, leaves, water, the side of the map's edge.
 * <p>
 * A vertex is {@link #INTS} ints: x, y, z (floats, in blocks from the tile's corner; heights as in the world), color
 * (RGBA bytes), light (as {@link FreeMesher#light}).
 */
final class FreeLod {

    static final int INTS = 5;
    /** Levels of detail from afar: level n has cubes of {@code 1 << (n - 1)} blocks. */
    static final int LEVELS = 5;
    /** Tiles are this many cubes on a side. */
    static final int TILE_CUBES = 64;

    /** Where the tile's chunks come from. */
    interface Source {

        /** The chunk's columns, built if needed; null if it has no blocks. */
        FreeColumns columns(int cx, int cz);
    }

    static final class Result {

        int level, tx, tz;
        long timeHash;
        int[] opaque, translucent;
        int yMin = 256, yMax = -1;
        int generation;
    }

    /** Chunks on a side of a tile of the level. */
    static int tileChunks(int level) {
        return 4 << (level - 1);
    }

    static int cube(int level) {
        return 1 << (level - 1);
    }

    private static final int EMPTY = 0, WATER = 1, CUTOUT = 2, SOLID = 3;
    private static final int SKY = 15, SHADOW = 6;

    private final FreeMesher.Ints opaque = new FreeMesher.Ints(), translucent = new FreeMesher.Ints();
    private byte[] kind = new byte[0];
    private short[] best = new short[0];
    private short[] topColor = new short[0], sideColor = new short[0];
    private short[] skyTop = new short[0], waterTop = new short[0];
    private int[] mask = new int[0];

    Result build(int level, int tx, int tz, Source source, long timeHash) {
        int v = cube(level), chunks = tileChunks(level);
        Result result = new Result();
        result.level = level;
        result.tx = tx;
        result.tz = tz;
        result.timeHash = timeHash;
        opaque.clear();
        translucent.clear();
        for (int j = 0; j < chunks; j++) {
            for (int i = 0; i < chunks; i++) {
                int cx = tx * chunks + i, cz = tz * chunks + j;
                FreeColumns columns = source.columns(cx, cz);
                if (columns == null) {
                    continue;
                }
                result.yMin = Math.min(result.yMin, 0);
                result.yMax = Math.max(result.yMax, columns.yMax);
                chunk(source, cx, cz, columns, v, i * 16, j * 16);
            }
        }
        result.opaque = opaque.copy();
        result.translucent = translucent.copy();
        return result;
    }

    // ---------------------------------------------------------------- one chunk

    private int side, height;

    private int at(int x, int y, int z) {
        return (y * side + z) * side + x;
    }

    private void chunk(Source source, int cx, int cz, FreeColumns columns, int v, int offsetX, int offsetZ) {
        int cubes = 16 / v;
        side = cubes + 2;
        height = 256 / v;
        int cells = side * side * height;
        if (kind.length < cells) {
            kind = new byte[cells];
            best = new short[cells];
            topColor = new short[cells];
            sideColor = new short[cells];
        } else {
            Arrays.fill(kind, 0, cells, (byte) 0);
        }
        if (skyTop.length < side * side) {
            skyTop = new short[side * side];
            waterTop = new short[side * side];
        }
        // The heights to look at: from under the lowest ground kept around (the bottom at the map's edge).
        int low = columns.yMin, high = columns.yMax;
        FreeColumns[] around = new FreeColumns[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                FreeColumns c = dx == 0 && dz == 0 ? columns
                    : dx != 0 && dz != 0 ? null : source.columns(cx + dx, cz + dz);
                around[(dz + 1) * 3 + dx + 1] = c;
                if (dx != 0 && dz != 0) {
                    continue;
                }
                if (c == null) {
                    low = 0;
                } else {
                    low = Math.min(low, c.yMin);
                    high = Math.max(high, c.yMax);
                }
            }
        }
        int yLo = Math.max(0, low / v - 1), yHi = Math.min(height - 1, high / v + 1);
        // Fill the cubes of this chunk and a row of those around it.
        for (int vz = -1; vz <= cubes; vz++) {
            for (int vx = -1; vx <= cubes; vx++) {
                int dx = vx < 0 ? -1 : vx >= cubes ? 1 : 0, dz = vz < 0 ? -1 : vz >= cubes ? 1 : 0;
                if (dx != 0 && dz != 0) {
                    continue;
                }
                FreeColumns c = around[(dz + 1) * 3 + dx + 1];
                if (c == null) {
                    continue;
                }
                int lx = (vx - dx * cubes) * v, lz = (vz - dz * cubes) * v;
                for (int bz = lz; bz < lz + v; bz++) {
                    for (int bx = lx; bx < lx + v; bx++) {
                        fill(c, bz * 16 + bx, vx + 1, vz + 1, v, yLo, yHi);
                    }
                }
            }
        }
        // The sky reaches down to the highest whole cube of each column, dimmed by the water over it.
        for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) {
                int top = -1, water = -1;
                for (int y = yHi; y >= yLo; y--) {
                    int k = kind[at(x, y, z)];
                    if (k == SOLID) {
                        top = y;
                        break;
                    }
                    if (k == WATER && water < 0) {
                        water = y;
                    }
                }
                skyTop[z * side + x] = (short) top;
                waterTop[z * side + x] = (short) water;
            }
        }
        // Sides between cubes and what isn't solid, same colors as one quad: up, down, then the four sides.
        for (int face = 0; face < 6; face++) {
            faces(face, cubes, v, yLo, yHi, offsetX, offsetZ);
        }
    }

    private void fill(FreeColumns c, int column, int gx, int gz, int v, int yLo, int yHi) {
        for (int r = c.start[column]; r < c.start[column + 1]; r++) {
            int run = c.runs[r];
            int top = FreeColumns.top(run), bottom = FreeColumns.bottom(run);
            int index = FreeColumns.index(run);
            int look = FreeBlocks.look(FreeColumns.Palette.key(index));
            int k = look == FreeBlocks.LOOK_OPAQUE ? SOLID
                : look == FreeBlocks.LOOK_CUTOUT ? CUTOUT : look == FreeBlocks.LOOK_WATER ? WATER : EMPTY;
            int alpha = FreeColumns.Palette.side(index) >>> 24;
            if (k == CUTOUT && alpha > 1 && alpha < 128) {
                // Mostly see-through (glass): as up close, what is behind shows, not a cube of its color.
                k = EMPTY;
            }
            if (k == EMPTY) {
                continue;
            }
            int from = Math.max(yLo, bottom / v), to = Math.min(yHi, top / v);
            if (from > to) {
                if (top / v < yLo) {
                    break;
                }
                continue;
            }
            int tint = FreeBlocks.from565(c.tints[r]);
            short topRgb = FreeBlocks.to565(FreeBlocks.tint(FreeColumns.Palette.top(index), tint));
            short sideRgb = FreeBlocks.to565(FreeBlocks.tint(FreeColumns.Palette.side(index), tint));
            for (int y = to; y >= from; y--) {
                int i = at(gx, y, gz);
                int has = kind[i];
                int highest = Math.min(top, y * v + v - 1);
                if (k > has || k == has && highest > best[i]) {
                    kind[i] = (byte) k;
                    best[i] = (short) highest;
                    topColor[i] = topRgb;
                    sideColor[i] = sideRgb;
                }
            }
        }
    }

    /**
     * The sky light of a cube: full over the highest whole cube of its column, less under water (as the game: 3 a
     * block, so the sea floor is as dark as up close), in shadow under the highest cube.
     */
    private int sky(int x, int y, int z, int v) {
        int column = z * side + x;
        if (y <= skyTop[column]) {
            return SHADOW;
        }
        int water = waterTop[column];
        if (y <= water && kind[at(x, y, z)] == WATER) {
            return Math.max(0, SKY - 3 * (water - y + 1) * v);
        }
        return SKY;
    }

    /** Whether a side of a cube of kind {@code a} shows against one of kind {@code b}. */
    private static boolean shows(int a, int b) {
        if (a == EMPTY) {
            return false;
        }
        if (a == WATER) {
            return b == EMPTY;
        }
        return b == EMPTY || b == WATER;
    }

    private void faces(int face, int cubes, int v, int yLo, int yHi, int offsetX, int offsetZ) {
        int[] n = FreeMesher.NEXT[face];
        // The quads' plane is across axis a; u and w run along the other two.
        int axis = n[0] != 0 ? 0 : n[1] != 0 ? 1 : 2;
        int slices = axis == 1 ? yHi - yLo + 1 : cubes;
        int uSize = axis == 0 ? cubes : cubes; // x for y and z planes, z for x planes
        int wSize = axis == 1 ? cubes : yHi - yLo + 1;
        if (mask.length < uSize * wSize) {
            mask = new int[uSize * wSize];
        }
        for (int s = 0; s < slices; s++) {
            int count = 0;
            for (int w = 0; w < wSize; w++) {
                for (int u = 0; u < uSize; u++) {
                    int x, y, z;
                    if (axis == 1) {
                        x = u;
                        z = w;
                        y = yLo + s;
                    } else if (axis == 0) {
                        x = s;
                        z = u;
                        y = yLo + w;
                    } else {
                        z = s;
                        x = u;
                        y = yLo + w;
                    }
                    int i = at(x + 1, y, z + 1);
                    int a = kind[i];
                    int key = 0;
                    if (a != EMPTY) {
                        int nx = x + n[0], ny = y + n[1], nz = z + n[2];
                        int b = ny < yLo ? SOLID : ny > yHi ? EMPTY : kind[at(nx + 1, ny, nz + 1)];
                        if (shows(a, b)) {
                            int sky = sky(nx + 1, ny, nz + 1, v);
                            int rgb = face == 1 ? topColor[i] & 0xFFFF : sideColor[i] & 0xFFFF;
                            key = 1 << 22 | (a == WATER ? 1 << 21 : 0) | sky << 16 | rgb;
                            count++;
                        }
                    }
                    mask[w * uSize + u] = key;
                }
            }
            if (count == 0) {
                continue;
            }
            for (int w = 0; w < wSize; w++) {
                for (int u = 0; u < uSize;) {
                    int key = mask[w * uSize + u];
                    if (key == 0) {
                        u++;
                        continue;
                    }
                    int du = 1;
                    while (u + du < uSize && mask[w * uSize + u + du] == key) {
                        du++;
                    }
                    int dw = 1;
                    grow: while (w + dw < wSize) {
                        for (int k = 0; k < du; k++) {
                            if (mask[(w + dw) * uSize + u + k] != key) {
                                break grow;
                            }
                        }
                        dw++;
                    }
                    for (int ww = 0; ww < dw; ww++) {
                        for (int k = 0; k < du; k++) {
                            mask[(w + ww) * uSize + u + k] = 0;
                        }
                    }
                    quad(face, axis, s, u, w, du, dw, key, v, yLo, offsetX, offsetZ);
                    u += du;
                }
            }
        }
    }

    private void quad(int face, int axis, int s, int u, int w, int du, int dw, int key, int v, int yLo, int offsetX,
        int offsetZ) {
        boolean water = (key & 1 << 21) != 0;
        int sky = key >> 16 & 15;
        int rgb = FreeBlocks.from565((short) (key & 0xFFFF));
        float shade = FreeMesher.SHADE[face];
        int color = FreeMesher.rgba(
            Math.round((rgb >> 16 & 255) * shade),
            Math.round((rgb >> 8 & 255) * shade),
            Math.round((rgb & 255) * shade),
            water ? 190 : 255);
        int light = FreeMesher.light(0, sky);
        FreeMesher.Ints target = water ? translucent : opaque;
        int[] n = FreeMesher.NEXT[face];
        // Corners in world blocks from the tile's corner.
        float plane;
        float[][] corners = new float[4][];
        if (axis == 1) {
            plane = (yLo + s + (n[1] > 0 ? 1 : 0)) * v;
            float x0 = offsetX + u * v, x1 = offsetX + (u + du) * v, z0 = offsetZ + w * v, z1 = offsetZ + (w + dw) * v;
            corners[0] = new float[] { x0, plane, z0 };
            corners[1] = new float[] { x1, plane, z0 };
            corners[2] = new float[] { x1, plane, z1 };
            corners[3] = new float[] { x0, plane, z1 };
        } else if (axis == 0) {
            plane = offsetX + (s + (n[0] > 0 ? 1 : 0)) * v;
            float z0 = offsetZ + u * v, z1 = offsetZ + (u + du) * v, y0 = (yLo + w) * v, y1 = (yLo + w + dw) * v;
            corners[0] = new float[] { plane, y0, z0 };
            corners[1] = new float[] { plane, y0, z1 };
            corners[2] = new float[] { plane, y1, z1 };
            corners[3] = new float[] { plane, y1, z0 };
        } else {
            plane = offsetZ + (s + (n[2] > 0 ? 1 : 0)) * v;
            float x0 = offsetX + u * v, x1 = offsetX + (u + du) * v, y0 = (yLo + w) * v, y1 = (yLo + w + dw) * v;
            corners[0] = new float[] { x0, y0, plane };
            corners[1] = new float[] { x1, y0, plane };
            corners[2] = new float[] { x1, y1, plane };
            corners[3] = new float[] { x0, y1, plane };
        }
        for (float[] c : corners) {
            target.add(Float.floatToRawIntBits(c[0]));
            target.add(Float.floatToRawIntBits(c[1]));
            target.add(Float.floatToRawIntBits(c[2]));
            target.add(color);
            target.add(light);
        }
    }
}
