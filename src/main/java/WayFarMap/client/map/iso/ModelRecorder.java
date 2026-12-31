package WayFarMap.client.map.iso;

import static WayFarMap.client.map.iso.BlockModels.DEBUG;
import static WayFarMap.client.map.iso.BlockModels.QUAD;
import static WayFarMap.client.map.iso.ModelQuads.TEXTURE;
import static WayFarMap.client.map.iso.ModelQuads.dropUndersides;
import static WayFarMap.client.map.iso.ModelQuads.layerOverlays;
import static WayFarMap.client.map.iso.ModelQuads.pos;
import static WayFarMap.client.map.iso.ModelQuads.uv;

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
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.WayFarMap;
import WayFarMap.client.map.iso.ModelCache.Model;
import WayFarMap.client.map.iso.TessAccess.RawQuads;

/** Record one live block renderer, including tile entity feedback and separately bound textures. */
final class ModelRecorder {

    private ModelRecorder() {}

    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    /** At most 64 KiB of unpublished quad data retained between calls. */
    private static final ModelCache.Scratch RECORDING = new ModelCache.Scratch(16 << 10);
    private static boolean failedLogged;
    /** Whether a {@link #draw} of the block being made failed (threw), not drew nothing. */
    private static boolean drawFailed;

    /** Makes a block's model by its renderer; null if it isn't drawn from its tile entity. */
    static Model make(World world, Chunk chunk, Tessellator tessellator, RenderBlocks renderBlocks, SpriteIndex sprites,
        int look, int x, int y, int z) {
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
        int[] data = RECORDING.take(QUAD * 8);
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
        Model result = new Model(look, RECORDING.finish(data, size), names.toArray(new String[0]));
        // Nothing on purpose: its renderer drew nothing, or it has none and the block's own drew nothing (the hidden
        // blocks of a formed multiblock: a stargate's ring, an energy core's, Galacticraft's pads), not a box.
        result.nothing = size == 0 && (triedSpecial ? drewNothing : noRenderer && !drawFailed);
        // Nothing drawn may be its data not come yet: tried again a while before it is taken as nothing.
        result.unready = result.nothing && triedSpecial;
        return result;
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
                TessAccess.discard(tessellator);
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
    private static RawQuads draw(Tessellator tessellator, RenderBlocks renderBlocks, Block block, int x, int y, int z) {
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
                    TessAccess.vertexCount(tessellator));
            }
            if (TessAccess.vertexCount(tessellator) < 4) {
                return null;
            }
            return TessAccess.snapshot(tessellator);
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
                TessAccess.discard(tessellator);
            }
        }
    }

    /**
     * Takes what the tessellator holds into {@code target} as {@link FreeMesher} vertices with textures (x, y, z, u, v,
     * color, light), and starts it again empty: nothing drawn. False if it couldn't be read.
     */
    static boolean take(Tessellator tessellator, FreeMesher.Ints target) {
        if (!TessAccess.reflect()) {
            return false;
        }
        try {
            if (!TessAccess.drawing(tessellator)) {
                tessellator.startDrawingQuads();
                return true;
            }
            int vertices = TessAccess.vertexCount(tessellator);
            if (vertices >= 4 && TessAccess.textured(tessellator)) {
                // Consume before discard or any other renderer call. The target owns its vertices, and draw()
                // still takes a separate snapshot when the result must outlive the tessellator's current state.
                int[] raw = TessAccess.buffer(tessellator);
                int ints = Math
                    .min(raw.length, Math.min(TessAccess.index(tessellator), Math.multiplyExact(vertices, 8)));
                if (ints < 0) throw new IllegalStateException("Negative tessellator index");
                int count = ints / 8 & ~3;
                boolean colored = TessAccess.colored(tessellator), lit = TessAccess.lit(tessellator);
                int from = target.size, to = Math.addExact(from, count * FreeMesher.INTS);
                if (to > target.data.length) {
                    target.data = Arrays.copyOf(target.data, Math.max(to, target.data.length * 2));
                }
                int[] data = target.data;
                for (int b = 0, at = from; at < to; b += 8, at += FreeMesher.INTS) {
                    System.arraycopy(raw, b, data, at, 5);
                    data[at + 5] = colored ? raw[b + 5] : -1;
                    data[at + 6] = lit ? raw[b + 7] : FreeMesher.light(15, 15);
                }
                target.size = to;
                layerOverlays(data, from, to, FreeMesher.INTS, true);
            }
            TessAccess.discard(tessellator);
            tessellator.startDrawingQuads();
            return true;
        } catch (Throwable t) {
            WayFarMap.LOG.debug("3D map: the tessellator's vertices could not be taken", t);
            return false;
        }
    }

    /** Ends the tessellator's drawing without drawing anything (render thread). */
    static void end(Tessellator tessellator) {
        if (TessAccess.reflect()) {
            TessAccess.discard(tessellator);
        } else {
            tessellator.draw();
        }
    }
}
