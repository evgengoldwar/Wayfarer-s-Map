package WayFarMap.client.map.iso;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

import net.minecraft.client.renderer.Tessellator;

import WayFarMap.WayFarMap;

/** The mapped and production field names used by all three tessellator readers. */
final class TessAccess {

    private TessAccess() {}

    private static Field mode, addedVertices, isDrawing, vertexCount, rawBuffer, rawIndex, hasTexture, hasColor,
        hasBrightness;

    /** Snapshot in submission order. getVertexState sorts by distance, losing the order of overlays. */
    static final class RawQuads {

        final int[] data;
        final boolean colored, lit;

        RawQuads(Tessellator t) throws IllegalAccessException {
            int[] buffer = (int[]) rawBuffer.get(t);
            int ints = Math.min(buffer.length, Math.min(rawIndex.getInt(t), vertexCount.getInt(t) * 8));
            data = Arrays.copyOf(buffer, ints);
            colored = hasColor.getBoolean(t);
            lit = hasBrightness.getBoolean(t);
        }
    }

    static RawQuads snapshot(Tessellator t) throws IllegalAccessException {
        return hasTexture.getBoolean(t) ? new RawQuads(t) : null;
    }

    static int vertexCount(Tessellator tessellator) {
        try {
            return vertexCount.getInt(tessellator);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static Method reset;
    private static boolean reflected, reflectionFailed;

    /** Ends the tessellator's drawing without drawing anything. */
    static void discard(Tessellator tessellator) {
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

    static boolean reflect() {
        if (!reflected) {
            reflected = true;
            try {
                isDrawing = field("isDrawing", "field_78415_z");
                rawBuffer = field("rawBuffer", "field_78405_h");
                rawIndex = field("rawBufferIndex", "field_147569_p");
                vertexCount = field("vertexCount", "field_78406_i");
                hasTexture = field("hasTexture", "field_78400_o");
                hasColor = field("hasColor", "field_78399_n");
                hasBrightness = field("hasBrightness", "field_78414_p");
                reset = method("reset", "func_78379_d");
            } catch (Throwable t) {
                reflectionFailed = true;
                WayFarMap.LOG.warn("3D map: block models can't be recorded (the tessellator is not as expected)", t);
            }
        }
        return !reflectionFailed;
    }

    static boolean ready() {
        reflect();
        if (addedVertices == null) {
            try {
                addedVertices = field("addedVertices", "field_78411_s");
            } catch (ReflectiveOperationException e) {
                WayFarMap.LOG.warn("Cannot check tessellator vertex count", e);
                return false;
            }
        }
        return isDrawing != null && vertexCount != null && rawBuffer != null && rawIndex != null;
    }

    static boolean drawing(Tessellator t) throws IllegalAccessException {
        return isDrawing.getBoolean(t);
    }

    static int index(Tessellator t) throws IllegalAccessException {
        return rawIndex.getInt(t);
    }

    static int[] buffer(Tessellator t) throws IllegalAccessException {
        return (int[]) rawBuffer.get(t);
    }

    static void truncate(Tessellator t, int to, int dropped) throws IllegalAccessException {
        rawIndex.setInt(t, to);
        vertexCount.setInt(t, vertexCount.getInt(t) - dropped);
        addedVertices.setInt(t, Math.max(0, addedVertices.getInt(t) - dropped));
    }

    static int mode(Tessellator t) throws ReflectiveOperationException {
        reflect();
        if (mode == null) {
            mode = field("drawMode", "field_78409_u");
        }
        return mode.getInt(t);
    }

    static boolean textured(Tessellator t) throws IllegalAccessException {
        return hasTexture.getBoolean(t);
    }

    static boolean colored(Tessellator t) throws IllegalAccessException {
        return hasColor.getBoolean(t);
    }

    static boolean lit(Tessellator t) throws IllegalAccessException {
        return hasBrightness.getBoolean(t);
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
}
