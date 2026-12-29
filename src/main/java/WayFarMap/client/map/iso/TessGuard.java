package WayFarMap.client.map.iso;

import java.lang.reflect.Field;

import net.minecraft.client.renderer.Tessellator;

import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;

/**
 * Keeps one block's drawing by the game's renderers (mods' ones included) where the block is. Some renderers move the
 * tessellator's translation and leave it moved, or draw far from their block: every block drawn after them came out
 * shifted, buildings floating where there is nothing, up close only (from afar the map doesn't use the renderers).
 * Around each block: the translation set again, and the quads it drew farther than {@link #REACH} blocks from it
 * dropped. Render thread.
 */
public final class TessGuard {

    /** How far from its block a block's drawing may reach, in blocks (as a tile entity's model is taken). */
    static final float REACH = 4;
    /**
     * How far a recorded model's quad may reach from its block: as far as the box tile entities' models are taken in
     * ({@link BlockModels#MAX_BOX}); the biggest Draconic Evolution energy core is 15 blocks wide.
     */
    static final float MODEL_REACH = 16;
    /** Ints per vertex in the tessellator's buffer. */
    private static final int VERTEX = 8;

    private static Field rawBuffer, rawBufferIndex, vertexCount, addedVertices, isDrawing;
    private static boolean reflected, failed;
    private static int logged;

    private TessGuard() {}

    private static boolean reflect() {
        if (!reflected) {
            reflected = true;
            try {
                rawBuffer = field("rawBuffer", "field_78405_h");
                rawBufferIndex = field("rawBufferIndex", "field_147569_p");
                vertexCount = field("vertexCount", "field_78406_i");
                addedVertices = field("addedVertices", "field_78411_s");
                isDrawing = field("isDrawing", "field_78415_z");
            } catch (Throwable t) {
                failed = true;
                WayFarMap.LOG.warn("3D map: blocks' drawings can't be checked (the tessellator is not as expected)", t);
            }
        }
        return !failed;
    }

    private static Field field(String name, String srg) throws NoSuchFieldException {
        Field f;
        try {
            f = Tessellator.class.getDeclaredField(srg);
        } catch (NoSuchFieldException e) {
            f = Tessellator.class.getDeclaredField(name);
        }
        f.setAccessible(true);
        return f;
    }

    /** Where the tessellator's buffer is before a block is drawn (-1 if it can't be checked). */
    static int start(Tessellator tessellator) {
        if (!reflect()) {
            return -1;
        }
        try {
            return isDrawing.getBoolean(tessellator) ? rawBufferIndex.getInt(tessellator) : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Whether the tessellator is still drawing (a renderer may have drawn and stopped it). */
    static boolean drawing(Tessellator tessellator) {
        if (!reflect()) {
            return true;
        }
        try {
            return isDrawing.getBoolean(tessellator);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Drops the quads drawn since {@code start} with a corner farther than {@link #REACH} from the box (x0, y0, z0)
     * to (x0 + 1, y0 + 1, z0 + 1), in the buffer's coordinates (translation included). Returns how many were dropped.
     */
    static int keepNear(Tessellator tessellator, int start, float x0, float y0, float z0) {
        if (start < 0 || failed) {
            return 0;
        }
        try {
            if (!isDrawing.getBoolean(tessellator)) {
                return 0;
            }
            int end = rawBufferIndex.getInt(tessellator);
            int[] buffer = (int[]) rawBuffer.get(tessellator);
            int quad = VERTEX * 4;
            if (buffer == null || end <= start || (end - start) % quad != 0) {
                return 0;
            }
            int to = start, dropped = 0;
            for (int at = start; at < end; at += quad) {
                boolean near = true;
                for (int c = 0; c < 4 && near; c++) {
                    int b = at + c * VERTEX;
                    near = within(Float.intBitsToFloat(buffer[b]), x0)
                        && within(Float.intBitsToFloat(buffer[b + 1]), y0)
                        && within(Float.intBitsToFloat(buffer[b + 2]), z0);
                }
                if (!near) {
                    dropped++;
                    continue;
                }
                if (to != at) {
                    System.arraycopy(buffer, at, buffer, to, quad);
                }
                to += quad;
            }
            if (dropped > 0) {
                if (ViewLog.on() && farLogged < 200) {
                    farLogged++;
                    ViewLog.log(
                        "FAR_OFF",
                        dropped + " of "
                            + (end - start) / quad
                            + " quads drawn far from the block at "
                            + x0
                            + " "
                            + y0
                            + " "
                            + z0
                            + " (place in its drawing) left out");
                }
                if (logged < 5) {
                    logged++;
                    WayFarMap.LOG.info(
                        "3D map: {} of {} quads drawn far from the block at {} {} {} left out",
                        dropped,
                        (end - start) / quad,
                        x0,
                        y0,
                        z0);
                }
                rawBufferIndex.setInt(tessellator, to);
                vertexCount.setInt(tessellator, vertexCount.getInt(tessellator) - dropped * 4);
                addedVertices.setInt(tessellator, Math.max(0, addedVertices.getInt(tessellator) - dropped * 4));
            }
            return dropped;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean withinModel(float v) {
        return v >= -MODEL_REACH && v <= 1 + MODEL_REACH;
    }

    private static boolean within(float v, float corner) {
        return v >= corner - REACH && v <= corner + 1 + REACH;
    }

    /** Whether a recorded model's quad reaches farther than {@link #MODEL_REACH} from its block (a wrong drawing). */
    static boolean wild(int[] data, int q) {
        for (int c = 0; c < 4; c++) {
            int b = q + 1 + c * 4;
            float x = BlockModels.unpos(data[b] >> 16), y = BlockModels.unpos(data[b]),
                z = BlockModels.unpos(data[b + 1] >> 16);
            if (!withinModel(x) || !withinModel(y) || !withinModel(z)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The depths of the matrix and attribute stacks and the matrix mode, before the game's renderers run: one that
     * fails half way (after a push, before its pop) leaves them deeper, and every drawing after it is moved.
     */
    public static int[] stacks() {
        return new int[] { GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH),
            GL11.glGetInteger(GL11.GL_PROJECTION_STACK_DEPTH), GL11.glGetInteger(GL11.GL_ATTRIB_STACK_DEPTH),
            GL11.glGetInteger(GL11.GL_MATRIX_MODE) };
    }

    /** Drops our own drawing frame as well as any extra pushes a failed renderer left behind. */
    public static void popDrawing(int[] saved) {
        for (int i = GL11.glGetInteger(GL11.GL_ATTRIB_STACK_DEPTH); i > saved[2]; i--) {
            GL11.glPopAttrib();
        }
        fix(GL11.GL_PROJECTION, GL11.GL_PROJECTION_STACK_DEPTH, saved[1]);
        fix(GL11.GL_MODELVIEW, GL11.GL_MODELVIEW_STACK_DEPTH, saved[0]);
        GL11.glMatrixMode(saved[3]);
    }

    /** Puts the stacks back as {@link #stacks()} found them; whether they were not. */
    public static boolean restore(int[] saved, Object what) {
        int attribs = GL11.glGetInteger(GL11.GL_ATTRIB_STACK_DEPTH);
        for (int i = attribs; i > saved[2]; i--) {
            GL11.glPopAttrib();
        }
        int projection = fix(GL11.GL_PROJECTION, GL11.GL_PROJECTION_STACK_DEPTH, saved[1]);
        int modelview = fix(GL11.GL_MODELVIEW, GL11.GL_MODELVIEW_STACK_DEPTH, saved[0]);
        GL11.glMatrixMode(saved[3]);
        boolean off = attribs != saved[2] || projection != 0 || modelview != 0;
        if (off) {
            ViewLog.log(
                "STACKS",
                what + " left "
                    + modelview
                    + " matrices, "
                    + projection
                    + " projections and "
                    + (attribs - saved[2])
                    + " attribute sets (undone)");
        }
        if (off && leftovers++ < 8) {
            WayFarMap.LOG.warn(
                "3D map: {} left {} matrices, {} projections and {} attribute sets on the stacks, undone",
                what,
                modelview,
                projection,
                attribs - saved[2]);
        }
        return off;
    }

    private static int leftovers, farLogged;

    private static int fix(int mode, int depthName, int depth) {
        GL11.glMatrixMode(mode);
        int now = GL11.glGetInteger(depthName), off = now - depth;
        for (; now > depth; now--) {
            GL11.glPopMatrix();
        }
        for (; now < depth; now++) {
            GL11.glPushMatrix();
        }
        return off;
    }
}
