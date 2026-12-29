package WayFarMap.client.map.iso;

import static WayFarMap.client.map.iso.BlockModels.QUAD;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.util.IIcon;

/** Pack, layer, cull and draw the textured quads of a recorded model. */
final class ModelQuads {

    private ModelQuads() {}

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

    /** Sprite names of textures not in the block atlas: this, then the texture's resource location. */
    static final String TEXTURE = "#tex:";

    /**
     * A block's model without the undersides that lie back to back with a face looking up in the same plane: the
     * game leaves out the backs, so from above it shows only the face looking up; the map draws models with both sides
     * (mods draw parts one-sided), and the two fought: a hopper's inner floor and the dark underside of its rim, both
     * 0.625 up, came out as a striped dark patch in its bowl. The map always looks down (15 degrees at least), so such
     * an underside is never seen from its front. Which way a quad faces is told from its winding, the game's
     * (counter-clockwise seen from the front). The quads from {@code from} to {@code to}; gives where they end now.
     */
    static int dropUndersides(int[] data, int from, int to) {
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

    // Bound scratch space for corrupt or exceptionally large models. Large valid models are indexed by plane.
    private static final int MAX_LAYER_QUADS = 8192;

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
        if (n < 2 || n > MAX_LAYER_QUADS) {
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
        // For large models, visit only nearby parallel faces, still in draw order. Index each face in
        // both adjacent buckets too, so tolerance comparisons across a boundary work in either direction.
        Map<Long, List<Integer>> planes = n > 512 ? new HashMap<>() : null;
        for (int i = 0; i < n; i++) {
            base[i] = plane[i];
            int a = axis[i];
            if (a < 0) {
                continue;
            }
            List<Integer> nearby = null;
            long key = 0;
            if (planes != null) {
                key = (long) Math.floor(plane[i] / same) * 8 + a * 2 + (facing[i] > 0 ? 1 : 0);
                nearby = planes.get(key);
            }
            int count = planes == null ? i : nearby == null ? 0 : nearby.size();
            int best = 0;
            for (int k = 0; k < count; k++) {
                int j = nearby == null ? k : nearby.get(k);
                if (axis[j] != a || facing[j] != facing[i] || Math.abs(plane[j] - plane[i]) > same) {
                    continue;
                }
                if (sprite[j] == sprite[i]) {
                    best = layer[j];
                    base[i] = base[j];
                    break;
                }
                if (layer[j] + 1 > best && box[j][0] < box[i][1] - touch
                    && box[i][0] < box[j][1] - touch
                    && box[j][2] < box[i][3] - touch
                    && box[i][2] < box[j][3] - touch) {
                    best = layer[j] + 1;
                    base[i] = base[j];
                }
            }
            layer[i] = best;
            if (planes != null) {
                for (int offset = -8; offset <= 8; offset += 8) {
                    planes.computeIfAbsent(key + offset, ignored -> new ArrayList<>())
                        .add(i);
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
     * told by where their texture coordinates fall in the block atlas.
     */
    static void layerOverlays(int[] data, int from, int to, int stride, boolean floats) {
        int quad = stride * 4, n = (to - from) / quad;
        if (n < 2 || n > MAX_LAYER_QUADS) {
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
        TextureMap atlas = SpriteIndex.atlas();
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
}
