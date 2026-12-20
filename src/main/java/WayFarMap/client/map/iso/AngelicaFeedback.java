package WayFarMap.client.map.iso;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;

/**
 * Gives Angelica's feedback what it leaves out: its stand-in for OpenGL's feedback mode reads only each vertex's place
 * from the draw's vertex buffer, and writes a white color and no texture coordinates. Called (by
 * {@code MixinAngelicaFeedback}) once a vertex is written, while the 3D map takes a tile entity's model: the vertex's
 * texture coordinates and color are read from the same buffer, where the draw's attributes say they are, and written
 * over those. A model drawn from a display list, the tessellator or {@code glBegin} then comes with its texture, not
 * left out. Angelica is reached by reflection; once anything fails, it stays off.
 */
public final class AngelicaFeedback {

    private AngelicaFeedback() {}

    private static boolean ready, broken;
    private static MethodHandle ctx, vaos, attrib, isEnabled, readComponent;
    private static Field aOffset, aVbo, aClient, aSize, aType, aNormalized;
    private static int texLocation, colorLocation;
    /** Vertices given their texture coordinates, and those that could not be, for the log. */
    private static long given, missed;
    private static boolean logged;
    private static final FloatBuffer COLOR = BufferUtils.createFloatBuffer(16);

    /** Whether the hook is in Angelica's feedback: its vertices then carry their textures, a model's parts need not. */
    static boolean patched() {
        return Patched.YES;
    }

    private static final class Patched {

        static final boolean YES = find();

        private static boolean find() {
            try {
                Class<?> c = Class.forName("com.gtnewhorizons.angelica.glsm.FeedbackManager");
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName()
                        .contains("wayfarmap$")) {
                        return true;
                    }
                }
            } catch (Throwable t) {
                // No Angelica.
            }
            return false;
        }
    }

    private static boolean setUp() {
        if (ready || broken) {
            return ready;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Class<?> glsm = Class.forName("com.gtnewhorizons.angelica.glsm.GLStateManager");
            Class<?> state = Class.forName("com.gtnewhorizons.angelica.glsm.GLContextState");
            Class<?> manager = Class.forName("com.gtnewhorizons.angelica.glsm.ffp.VAOManager");
            Class<?> attribClass = Class.forName("com.gtnewhorizons.angelica.glsm.ffp.VAOManager$Attrib");
            ctx = lookup.unreflect(glsm.getMethod("ctx"));
            vaos = lookup.unreflectGetter(state.getField("vaos"));
            attrib = lookup.unreflect(manager.getMethod("attrib", int.class));
            isEnabled = lookup.unreflect(manager.getMethod("isAttribEnabled", int.class));
            readComponent = lookup.unreflect(
                attribClass
                    .getMethod("readComponent", int.class, boolean.class, ByteBuffer.class, int.class, int.class));
            Method location = manager.getMethod("conventionalLocation", int.class);
            texLocation = (Integer) location.invoke(
                null,
                manager.getField("CONV_TEX0")
                    .getInt(null));
            colorLocation = (Integer) location.invoke(
                null,
                manager.getField("CONV_COLOR")
                    .getInt(null));
            aOffset = attribClass.getField("offset");
            aVbo = attribClass.getField("vboId");
            aClient = attribClass.getField("clientPointer");
            aSize = attribClass.getField("size");
            aType = attribClass.getField("type");
            aNormalized = attribClass.getField("normalized");
            ready = true;
        } catch (Throwable t) {
            broken = true;
            WayFarMap.LOG.warn("3D map: Angelica's feedback can't be given textures", t);
        }
        return ready;
    }

    /**
     * The vertex just written to the feedback ({@code count} floats so far in {@code feedback}, its last eleven this
     * vertex's place, color and texture coordinates under the mask of {@code GL_3D_COLOR_TEXTURE}), read from
     * {@code readback}: the draw's vertices from its position on, {@code stride} bytes each.
     */
    public static void vertex(ByteBuffer readback, int index, int stride, FloatBuffer feedback, int count, int size,
        int mask) {
        if (readback == null || feedback == null || count > size || (mask & 12) != 12 || !setUp()) {
            return;
        }
        try {
            Object manager = vaos.invoke(ctx.invoke());
            Object position = attrib.invoke(manager, 0);
            if (position == null) {
                return;
            }
            int base = feedback.position() + count;
            float[] uv = new float[2];
            if (read(manager, position, texLocation, readback, index, stride, uv)) {
                feedback.put(base - 4, uv[0]);
                feedback.put(base - 3, uv[1]);
                given++;
            } else {
                missed++;
            }
            float[] rgba = new float[4];
            if (!read(manager, position, colorLocation, readback, index, stride, rgba)) {
                // No color per vertex: the color set for the whole draw.
                COLOR.clear();
                GL11.glGetFloat(GL11.GL_CURRENT_COLOR, COLOR);
                COLOR.get(rgba, 0, 4);
            }
            for (int c = 0; c < 4; c++) {
                feedback.put(base - 8 + c, Math.max(0, Math.min(1, rgba[c])));
            }
            if (!logged && given + missed >= 4096) {
                logged = true;
                WayFarMap.LOG
                    .info("3D map: Angelica's feedback given textures, {} vertices of {}", given, given + missed);
            }
        } catch (Throwable t) {
            broken = true;
            ready = false;
            WayFarMap.LOG.warn("3D map: Angelica's feedback can't be given textures", t);
        }
    }

    /**
     * An attribute of the vertex into {@code out} (as many components as it has room for, missing ones 0 and the
     * fourth 1); false if the draw doesn't have it per vertex in the same buffer as the position.
     */
    private static boolean read(Object manager, Object position, int location, ByteBuffer readback, int index,
        int stride, float[] out) throws Throwable {
        if (location < 0 || !(boolean) isEnabled.invoke(manager, location)) {
            return false;
        }
        Object a = attrib.invoke(manager, location);
        if (a == null) {
            return false;
        }
        Object client = aClient.get(a), positionClient = aClient.get(position);
        if (client != null || positionClient != null) {
            // Arrays of the program's own memory: the readback holds only the position's.
            return false;
        }
        if (aVbo.getInt(a) != aVbo.getInt(position)) {
            return false;
        }
        long relative = aOffset.getLong(a) - aOffset.getLong(position);
        int components = Math.min(aSize.getInt(a), out.length);
        if (relative < 0 || relative >= stride) {
            return false;
        }
        int at = index * stride + (int) relative;
        int type = aType.getInt(a);
        int bytes = type == GL11.GL_DOUBLE ? 8
            : type == GL11.GL_FLOAT || type == GL11.GL_INT || type == GL11.GL_UNSIGNED_INT ? 4
                : type == GL11.GL_SHORT || type == GL11.GL_UNSIGNED_SHORT ? 2 : 1;
        if (at < 0 || at + components * bytes > readback.limit()) {
            return false;
        }
        boolean normalized = aNormalized.getBoolean(a);
        for (int c = 0; c < out.length; c++) {
            out[c] = c < components ? (float) readComponent.invoke(type, normalized, readback, at, c) : c == 3 ? 1 : 0;
        }
        return true;
    }
}
