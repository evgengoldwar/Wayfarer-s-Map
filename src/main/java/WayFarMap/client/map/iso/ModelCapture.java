package WayFarMap.client.map.iso;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.util.List;

import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.PositionTextureVertex;
import net.minecraft.client.model.TexturedQuad;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * The parts of a tile entity's model ({@link ModelRenderer}: chests, iron chests, most mods' models) as they are drawn
 * while {@link BlockModels} takes the model, read from the parts themselves instead of from OpenGL's feedback. With
 * Angelica the feedback holds the shape but no texture coordinates (its pipeline passes them as attributes of its own),
 * so a chest came out all of one texel of its texture, a clear one: not on the map. Each part, as it starts to draw,
 * gives its boxes' corners through the model-view matrix of the moment (Angelica keeps it and tells it) and its own
 * turn, with their texture coordinates. Nothing else changes: the part draws as ever, so a mod compiling its model
 * into a display list of its own gets it whole.
 */
public final class ModelCapture {

    private ModelCapture() {}

    /** With Angelica only: without it the feedback has the texture coordinates, and the colors as lit. */
    static final boolean NEEDED = Loader.isModLoaded("angelica");

    private static boolean active;
    /** The texture bound now (its index in the recording), or -1 for the block atlas. */
    private static int texture = -1;
    /** Floats per quad: the texture, then per corner x, y, z, u, v, then the shade, then the color r, g, b, a. */
    static final int QUAD = 26;
    private static final FloatBuffer COLOR = BufferUtils.createFloatBuffer(16);
    /** The quads taken, {@link #QUAD} floats each. */
    private static float[] quads = new float[1024];
    private static int size;

    private static final FloatBuffer MATRIX = BufferUtils.createFloatBuffer(16);
    private static Field quadList;
    private static boolean broken;

    /**
     * Angelica's own ways of drawing tile entities, which go round the model's parts (chests, signs and skulls drawn
     * from meshes made once, parts batched or instanced): off while a model is taken, so its parts draw themselves.
     */
    private static final String[] ANGELICA_SHORTCUTS = { "enableTESRChestCache", "enableTESRSignCache",
        "enableTESRSkullCache", "enableTESRJarCache", "enableTESRBeaconCache", "enableTESRProviderDispatch",
        "enableEntityBatching", "enableCubeInstancing" };
    private static Field[] shortcuts;
    private static boolean[] shortcutsWere;

    static void begin() {
        wholeObj = false;
        active = NEEDED && !broken;
        texture = -1;
        size = 0;
        if (active) {
            shortcuts(false);
            turned = true;
        }
    }

    /** Whether Angelica's shortcuts are off now, to put back. */
    private static boolean turned;

    /** Angelica's shortcuts off (as they were kept) or back as they were. */
    private static void shortcuts(boolean back) {
        if (shortcuts == null) {
            Field[] found = new Field[ANGELICA_SHORTCUTS.length];
            try {
                Class<?> config = Class.forName("com.gtnewhorizons.angelica.config.AngelicaConfig");
                for (int i = 0; i < found.length; i++) {
                    try {
                        found[i] = config.getField(ANGELICA_SHORTCUTS[i]);
                    } catch (NoSuchFieldException e) {
                        // An Angelica without it.
                    }
                }
            } catch (Throwable t) {
                // No Angelica's settings to turn.
            }
            shortcuts = found;
            shortcutsWere = new boolean[found.length];
        }
        for (int i = 0; i < shortcuts.length; i++) {
            if (shortcuts[i] == null) {
                continue;
            }
            try {
                if (back) {
                    shortcuts[i].setBoolean(null, shortcutsWere[i]);
                } else {
                    shortcutsWere[i] = shortcuts[i].getBoolean(null);
                    shortcuts[i].setBoolean(null, false);
                }
            } catch (Throwable t) {
                shortcuts[i] = null;
            }
        }
    }

    /** The quads taken ({@link #QUAD} floats each) and stops. */
    static float[] end() {
        if (turned) {
            shortcuts(true);
            turned = false;
        }
        active = false;
        float[] out = java.util.Arrays.copyOf(quads, size);
        size = 0;
        return out;
    }

    public static boolean active() {
        return active;
    }

    /** How deep the 3D map is in making block models ({@link BlockModels}). */
    private static final ThreadLocal<Integer> MAKING = new ThreadLocal<>();

    static void makingStarts() {
        Integer depth = MAKING.get();
        MAKING.set(depth == null ? 1 : depth + 1);
    }

    static void makingEnds() {
        Integer depth = MAKING.get();
        if (depth == null || depth <= 1) {
            MAKING.remove();
        } else {
            MAKING.set(depth - 1);
        }
    }

    /**
     * Whether the 3D map is making a block's model: connected textures are left out of it (the block's own icons).
     * The map joins them itself as it draws ({@link ConnectedTextures}), from the icon a quad has; a connected tile
     * taken into the model was swapped for the icon of the block it is in, not the one it was copied from: the side of
     * the Vending Machine's controller, its casing's tile, came out as GregTech's machine hull.
     */
    public static boolean making() {
        return MAKING.get() != null;
    }

    static void bound(int index) {
        texture = index;
    }

    /**
     * Called as a part starts {@code render} ({@code rotated}: {@code renderWithRotation}, its other order of turns).
     */
    public static void part(ModelRenderer part, float scale, boolean rotated) {
        // With the hook in Angelica's feedback, the part comes from there whole, its texture with it: not twice.
        if (!active || AngelicaFeedback.patched()
            || part.isHidden
            || !part.showModel
            || part.cubeList == null
            || part.cubeList.isEmpty()) {
            return;
        }
        try {
            MATRIX.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MATRIX);
            float[] m = new float[16];
            MATRIX.get(m);
            if (rotated) {
                translate(m, part.rotationPointX * scale, part.rotationPointY * scale, part.rotationPointZ * scale);
                rotate(m, part.rotateAngleY, 0, 1, 0);
                rotate(m, part.rotateAngleX, 1, 0, 0);
                rotate(m, part.rotateAngleZ, 0, 0, 1);
            } else {
                translate(m, part.offsetX, part.offsetY, part.offsetZ);
                translate(m, part.rotationPointX * scale, part.rotationPointY * scale, part.rotationPointZ * scale);
                rotate(m, part.rotateAngleZ, 0, 0, 1);
                rotate(m, part.rotateAngleY, 0, 1, 0);
                rotate(m, part.rotateAngleX, 1, 0, 0);
            }
            if (quadList == null) {
                quadList = ReflectionHelper.findField(ModelBox.class, "quadList", "field_78254_i");
            }
            for (Object o : (List<?>) part.cubeList) {
                TexturedQuad[] faces = (TexturedQuad[]) quadList.get(o);
                for (TexturedQuad face : faces) {
                    add(m, face, scale);
                }
            }
        } catch (Throwable t) {
            broken = true;
            active = false;
        }
    }

    private static void add(float[] m, TexturedQuad face, float scale) {
        if (face == null || face.vertexPositions == null || face.vertexPositions.length != 4) {
            return;
        }
        float[] xyz = new float[12], uv = new float[8];
        for (int c = 0; c < 4; c++) {
            PositionTextureVertex v = face.vertexPositions[c];
            xyz[c * 3] = (float) v.vector3D.xCoord * scale;
            xyz[c * 3 + 1] = (float) v.vector3D.yCoord * scale;
            xyz[c * 3 + 2] = (float) v.vector3D.zCoord * scale;
            uv[c * 2] = v.texturePositionX;
            uv[c * 2 + 1] = v.texturePositionY;
        }
        add(m, xyz, uv);
    }

    /** Whether a whole OBJ model is being taken (its groups not taken again one by one as it draws them). */
    private static boolean wholeObj;

    /**
     * Called as a Forge OBJ model ({@code WavefrontObject}) starts {@code renderAll}: with Angelica it draws from a
     * vertex buffer made once, which OpenGL's feedback gives nothing of (BiblioCraft's tables, lamps, shelves and
     * paintings came out as boxes of their icon or as nothing), so its groups' faces are taken here.
     */
    public static void objAll(net.minecraftforge.client.model.obj.WavefrontObject model) {
        if (!active || model.groupObjects == null) {
            return;
        }
        for (net.minecraftforge.client.model.obj.GroupObject group : model.groupObjects) {
            objGroup(group);
        }
        wholeObj = true;
    }

    /** Called as {@code renderAll} of an OBJ model ends. */
    public static void objAllDone() {
        wholeObj = false;
    }

    /**
     * Called as a group of a Forge OBJ model starts to draw (through {@code renderPart}, {@code renderOnly} and the
     * like): its faces, through the model-view matrix of the moment, with their texture coordinates.
     */
    public static void objGroup(net.minecraftforge.client.model.obj.GroupObject group) {
        if (!active || wholeObj || group == null || group.faces == null) {
            return;
        }
        try {
            MATRIX.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MATRIX);
            float[] m = new float[16];
            MATRIX.get(m);
            float[] xyz = new float[12], uv = new float[8];
            for (net.minecraftforge.client.model.obj.Face face : group.faces) {
                if (face == null || face.vertices == null || face.vertices.length < 3) {
                    continue;
                }
                int n = face.vertices.length;
                boolean textured = face.textureCoordinates != null && face.textureCoordinates.length == n;
                // Triangles and quads as they are; a face of more corners as a fan of quads (a triangle's last
                // corner given twice).
                for (int start = 1; start + 1 < n; start += 2) {
                    int[] corner = { 0, start, start + 1, Math.min(start + 2, n - 1) };
                    for (int c = 0; c < 4; c++) {
                        net.minecraftforge.client.model.obj.Vertex v = face.vertices[corner[c]];
                        xyz[c * 3] = v.x;
                        xyz[c * 3 + 1] = v.y;
                        xyz[c * 3 + 2] = v.z;
                        uv[c * 2] = textured ? face.textureCoordinates[corner[c]].u : 0;
                        uv[c * 2 + 1] = textured ? face.textureCoordinates[corner[c]].v : 0;
                    }
                    add(m, xyz, uv);
                }
            }
        } catch (Throwable t) {
            broken = true;
            active = false;
        }
    }

    private static Field tessDrawMode, tessRaw, tessCount, tessHasTexture, tessHasColor;

    /**
     * Called as the tessellator is about to draw: its quads (with their texture coordinates and colors), through the
     * model-view matrix of the moment. The offsets it was given are already in its vertices.
     */
    public static void tessellator(net.minecraft.client.renderer.Tessellator t) {
        if (!active) {
            return;
        }
        try {
            if (tessRaw == null) {
                Class<?> c = net.minecraft.client.renderer.Tessellator.class;
                tessDrawMode = ReflectionHelper.findField(c, "drawMode", "field_78409_u");
                tessRaw = ReflectionHelper.findField(c, "rawBuffer", "field_78405_h");
                tessCount = ReflectionHelper.findField(c, "vertexCount", "field_78406_i");
                tessHasTexture = ReflectionHelper.findField(c, "hasTexture", "field_78400_o");
                tessHasColor = ReflectionHelper.findField(c, "hasColor", "field_78399_n");
            }
            int mode = tessDrawMode.getInt(t);
            int perPrimitive = mode == GL11.GL_QUADS ? 4 : mode == GL11.GL_TRIANGLES ? 3 : 0;
            int count = tessCount.getInt(t);
            int[] raw = (int[]) tessRaw.get(t);
            if (perPrimitive == 0 || count < perPrimitive || raw == null || !tessHasTexture.getBoolean(t)) {
                return;
            }
            boolean colored = tessHasColor.getBoolean(t);
            MATRIX.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MATRIX);
            float[] m = new float[16];
            MATRIX.get(m);
            float[] xyz = new float[12], uv = new float[8], rgba = new float[4];
            for (int first = 0; first + perPrimitive <= count
                && (first + perPrimitive) * 8 <= raw.length; first += perPrimitive) {
                java.util.Arrays.fill(rgba, 0);
                for (int c = 0; c < 4; c++) {
                    int b = (first + Math.min(c, perPrimitive - 1)) * 8;
                    xyz[c * 3] = Float.intBitsToFloat(raw[b]);
                    xyz[c * 3 + 1] = Float.intBitsToFloat(raw[b + 1]);
                    xyz[c * 3 + 2] = Float.intBitsToFloat(raw[b + 2]);
                    uv[c * 2] = Float.intBitsToFloat(raw[b + 3]);
                    uv[c * 2 + 1] = Float.intBitsToFloat(raw[b + 4]);
                    int color = colored ? raw[b + 5] : -1;
                    // Bytes in memory order R, G, B, A.
                    rgba[0] += (color & 255) / 1020f;
                    rgba[1] += (color >> 8 & 255) / 1020f;
                    rgba[2] += (color >> 16 & 255) / 1020f;
                    rgba[3] += (color >>> 24) / 1020f;
                }
                add(m, xyz, uv, colored ? rgba : null);
            }
        } catch (Throwable e) {
            broken = true;
            active = false;
        }
    }

    /** A quad from its corners in the model's own space (x y z each) and their texture coordinates (u v each). */
    private static void add(float[] m, float[] xyz, float[] uv) {
        add(m, xyz, uv, null);
    }

    /** The same, of this color (r g b a), or of the color set as it draws if null. */
    private static void add(float[] m, float[] xyz, float[] uv, float[] color) {
        if (size + QUAD > quads.length) {
            quads = java.util.Arrays.copyOf(quads, quads.length * 2);
        }
        float[] p = new float[12];
        quads[size++] = texture;
        for (int c = 0; c < 4; c++) {
            float x = xyz[c * 3], y = xyz[c * 3 + 1], z = xyz[c * 3 + 2];
            p[c * 3] = m[0] * x + m[4] * y + m[8] * z + m[12];
            p[c * 3 + 1] = m[1] * x + m[5] * y + m[9] * z + m[13];
            p[c * 3 + 2] = m[2] * x + m[6] * y + m[10] * z + m[14];
            quads[size++] = p[c * 3];
            quads[size++] = p[c * 3 + 1];
            quads[size++] = p[c * 3 + 2];
            quads[size++] = uv[c * 2];
            quads[size++] = uv[c * 2 + 1];
        }
        // Shaded as the game shades a block's faces by the way they face: top full, sides less, bottom half.
        float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
        float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        float shade = 1;
        if (len > 0) {
            nx /= len;
            ny /= len;
            nz /= len;
            shade = Math.min(1, ny * ny * (ny > 0 ? 1F : 0.5F) + nz * nz * 0.8F + nx * nx * 0.6F);
        }
        quads[size++] = shade;
        // The color set as it draws (a see-through shell's alpha, a tint).
        float[] rgba = color;
        if (rgba == null) {
            rgba = new float[] { 1, 1, 1, 1 };
            try {
                COLOR.clear();
                GL11.glGetFloat(GL11.GL_CURRENT_COLOR, COLOR);
                COLOR.get(rgba, 0, 4);
            } catch (Throwable t) {
                rgba = new float[] { 1, 1, 1, 1 };
            }
        }
        for (int c = 0; c < 4; c++) {
            quads[size++] = Math.max(0, Math.min(1, rgba[c]));
        }
    }

    private static void translate(float[] m, float x, float y, float z) {
        if (x == 0 && y == 0 && z == 0) {
            return;
        }
        for (int r = 0; r < 4; r++) {
            m[12 + r] += m[r] * x + m[4 + r] * y + m[8 + r] * z;
        }
    }

    /** Turns by {@code radians} about the axis, as {@code glRotatef} does after the matrix. */
    private static void rotate(float[] m, float radians, float ax, float ay, float az) {
        if (radians == 0) {
            return;
        }
        float c = (float) Math.cos(radians), s = (float) Math.sin(radians), t = 1 - c;
        float[] r = { t * ax * ax + c, t * ax * ay + s * az, t * ax * az - s * ay, 0, t * ax * ay - s * az,
            t * ay * ay + c, t * ay * az + s * ax, 0, t * ax * az + s * ay, t * ay * az - s * ax, t * az * az + c, 0, 0,
            0, 0, 1 };
        float[] out = new float[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                out[col * 4 + row] = m[row] * r[col * 4] + m[4 + row] * r[col * 4 + 1]
                    + m[8 + row] * r[col * 4 + 2]
                    + m[12 + row] * r[col * 4 + 3];
            }
        }
        System.arraycopy(out, 0, m, 0, 16);
    }
}
