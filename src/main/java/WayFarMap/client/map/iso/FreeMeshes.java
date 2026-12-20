package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.client.renderer.OpenGlHelper;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

/**
 * The free 3D view's drawings on the graphics card: quads of {@link FreeMesher} (textured) or {@link FreeLod} vertices
 * in vertex buffers of their own, by handle (render thread). Not display lists: with Angelica those are emulated, each
 * copied again into a format of its own, and drawing one costs more than drawing a buffer. Where the card has no
 * vertex buffers (OpenGL before 1.5), display lists of the same vertices.
 * <p>
 * In a buffer a position is three shorts, in steps of a power of two of a block from the middle of the mesh (moved and
 * scaled back when drawn), not three floats: 24 bytes a textured vertex instead of 28, 16 instead of 20 from afar.
 */
final class FreeMeshes {

    private static final class Mesh {

        /** The buffer, or the display list without buffers; 0 for a mesh only of parts. */
        int name;
        int vertices, stride, colorAt, lightAt;
        boolean textured;
        /** Positions as shorts: in 1/{@code scale} blocks from the origin; else floats ({@code scale} 0). */
        float scale, originX, originY, originZ;
        /** Meshes drawn with it, one after the other (a drawing handed over in parts). */
        int[] parts;
    }

    private static final Map<Integer, Mesh> MESHES = new HashMap<>();
    private static int nextHandle = 1;
    private static ByteBuffer scratch = BufferUtils.createByteBuffer(1 << 20);
    private static long bytes;

    /** The uniform of the view's terrain shader for where positions are from and their step; -1 if not in use. */
    private static int place = -1;

    private FreeMeshes() {}

    /**
     * The terrain shader is in use from now on, with this uniform for the place of a mesh's positions ({@code x, y, z}
     * from, step); -1: no shader of the view. Render thread.
     */
    static void terrain(int uniform) {
        place = uniform;
        if (uniform >= 0) {
            GL20.glUniform4f(uniform, 0, 0, 0, 1);
        }
    }

    /** Bytes of the vertices on the card. */
    static long bytes() {
        return bytes;
    }

    private static boolean buffers() {
        return GLContext.getCapabilities().OpenGL15;
    }

    /**
     * The quads of {@code data[from..to)} ({@code ints} ints a vertex: x, y, z[, u, v], color, light) on the card; -1
     * if there are none or it failed.
     */
    static int upload(int[] data, int from, int to, int ints, boolean textured) {
        if (to <= from) {
            return -1;
        }
        if (!FreeShaders.ready()) {
            // Drawn without the map's shader: the layers of overlays (in the light, FreeMesher.layered) taken out,
            // or they read as light past the lightmap.
            for (int i = from + ints - 1; i < to; i += ints) {
                data[i] = FreeMesher.unlayered(data[i]);
            }
        }
        Mesh mesh = new Mesh();
        mesh.vertices = (to - from) / ints;
        mesh.textured = textured;
        if (buffers()) {
            shorts(mesh, data, from, to, ints);
        }
        int size;
        if (mesh.scale > 0) {
            // x, y, z as shorts and two bytes unused, [u, v as floats], color, light.
            mesh.stride = textured ? 24 : 16;
            mesh.colorAt = textured ? 16 : 8;
            mesh.lightAt = mesh.colorAt + 4;
            size = mesh.vertices * mesh.stride;
            room(size);
            float scale = mesh.scale;
            for (int i = from; i + ints <= to; i += ints) {
                scratch.putShort(fixed(data[i], mesh.originX, scale))
                    .putShort(fixed(data[i + 1], mesh.originY, scale))
                    .putShort(fixed(data[i + 2], mesh.originZ, scale))
                    .putShort((short) 0);
                if (textured) {
                    scratch.putInt(data[i + 3])
                        .putInt(data[i + 4]);
                }
                scratch.putInt(data[i + ints - 2])
                    .putInt(data[i + ints - 1]);
            }
            scratch.flip();
        } else {
            mesh.stride = ints * 4;
            mesh.colorAt = textured ? 20 : 12;
            mesh.lightAt = textured ? 24 : 16;
            size = (to - from) * 4;
            room(size);
            scratch.asIntBuffer()
                .put(data, from, to - from);
            scratch.limit(size);
        }
        if (buffers()) {
            int buffer = GL15.glGenBuffers();
            if (buffer <= 0) {
                return -1;
            }
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, scratch, GL15.GL_STATIC_DRAW);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            mesh.name = buffer;
        } else {
            int list = GL11.glGenLists(1);
            if (list <= 0) {
                return -1;
            }
            pointers(mesh, scratch);
            GL11.glNewList(list, GL11.GL_COMPILE);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, mesh.vertices);
            GL11.glEndList();
            disable(mesh);
            mesh.name = list;
        }
        scratch.clear();
        bytes += size;
        int handle = nextHandle++;
        MESHES.put(handle, mesh);
        return handle;
    }

    /** Bytes the mesh (and its parts) takes on the card; 0 for none. */
    static long size(int handle) {
        Mesh mesh = MESHES.get(handle);
        if (mesh == null) {
            return 0;
        }
        if (mesh.parts != null) {
            long size = 0;
            for (int part : mesh.parts) {
                size += size(part);
            }
            return size;
        }
        return (long) mesh.vertices * mesh.stride;
    }

    private static void room(int size) {
        if (scratch.capacity() < size) {
            scratch = BufferUtils.createByteBuffer(Integer.highestOneBit(size) * 2);
        }
        scratch.clear();
        scratch.order(ByteOrder.nativeOrder());
    }

    /**
     * Sets the mesh's positions to shorts if they fit with a step of 1/32 block or finer (1/256 at most): the finest
     * power of two the farthest one from the middle of their box allows. A chunk's (256 high) gets 1/128, a step under
     * a quarter of a pixel at the closest zoom; a tile from afar, drawn far smaller, 1/32 or 1/64; wider stay floats.
     */
    private static void shorts(Mesh mesh, int[] data, int from, int to, int ints) {
        float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
        float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (int i = from; i + ints <= to; i += ints) {
            float x = Float.intBitsToFloat(data[i]), y = Float.intBitsToFloat(data[i + 1]),
                z = Float.intBitsToFloat(data[i + 2]);
            if (!(x - x == 0 && y - y == 0 && z - z == 0)) {
                return; // NaN or infinite
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        // The middle of the box, whole, so the steps fall on the block grid.
        float ox = (float) Math.floor((minX + maxX) / 2), oy = (float) Math.floor((minY + maxY) / 2),
            oz = (float) Math.floor((minZ + maxZ) / 2);
        float far = Math.max(
            Math.max(Math.max(maxX - ox, ox - minX), Math.max(maxY - oy, oy - minY)),
            Math.max(maxZ - oz, oz - minZ));
        for (int scale = 256; scale >= 32; scale /= 2) {
            if (far * scale <= 32767) {
                mesh.scale = scale;
                mesh.originX = ox;
                mesh.originY = oy;
                mesh.originZ = oz;
                return;
            }
        }
    }

    private static short fixed(int bits, float origin, float scale) {
        return (short) Math.round((Float.intBitsToFloat(bits) - origin) * scale);
    }

    /** One mesh drawing the parts one after the other; the parts belong to it from now on. -1 if none. */
    static int join(int[] parts) {
        if (parts.length == 0) {
            return -1;
        }
        if (parts.length == 1) {
            return parts[0];
        }
        Mesh mesh = new Mesh();
        mesh.parts = parts.clone();
        int handle = nextHandle++;
        MESHES.put(handle, mesh);
        return handle;
    }

    static void draw(int handle) {
        Mesh mesh = MESHES.get(handle);
        if (mesh == null) {
            return;
        }
        if (mesh.parts != null) {
            for (int part : mesh.parts) {
                draw(part);
            }
            return;
        }
        if (!buffers()) {
            GL11.glCallList(mesh.name);
            return;
        }
        if (mesh.scale > 0) {
            GL11.glPushMatrix();
            GL11.glTranslatef(mesh.originX, mesh.originY, mesh.originZ);
            float step = 1 / mesh.scale;
            GL11.glScalef(step, step, step);
            if (place >= 0) {
                GL20.glUniform4f(place, mesh.originX, mesh.originY, mesh.originZ, step);
            }
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mesh.name);
        pointers(mesh, null);
        GL11.glDrawArrays(GL11.GL_QUADS, 0, mesh.vertices);
        disable(mesh);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        if (mesh.scale > 0) {
            GL11.glPopMatrix();
            if (place >= 0) {
                // Back as floats are: what the game's renderers draw next goes by its own positions.
                GL20.glUniform4f(place, 0, 0, 0, 1);
            }
        }
    }

    /** The vertex arrays of the mesh: from the bound buffer if {@code data} is null. */
    private static void pointers(Mesh mesh, ByteBuffer data) {
        int stride = mesh.stride;
        if (mesh.scale > 0) {
            GL11.glVertexPointer(3, GL11.GL_SHORT, stride, 0L);
        } else if (data == null) {
            GL11.glVertexPointer(3, GL11.GL_FLOAT, stride, 0L);
        } else {
            GL11.glVertexPointer(3, GL11.GL_FLOAT, stride, view(data, 0));
        }
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        if (mesh.textured) {
            if (data == null) {
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, mesh.scale > 0 ? 8L : 12L);
            } else {
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, view(data, 12));
            }
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        }
        if (data == null) {
            GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, stride, mesh.colorAt);
        } else {
            GL11.glColorPointer(4, true, stride, view(data, mesh.colorAt));
        }
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.lightmapTexUnit);
        if (data == null) {
            GL11.glTexCoordPointer(2, GL11.GL_SHORT, stride, mesh.lightAt);
        } else {
            GL11.glTexCoordPointer(2, GL11.GL_SHORT, stride, view(data, mesh.lightAt));
        }
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);
    }

    private static void disable(Mesh mesh) {
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);
        if (mesh.textured) {
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        }
        GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
    }

    /** A view of the data from {@code offset}, in the machine's byte order. */
    private static ByteBuffer view(ByteBuffer buffer, int offset) {
        ByteBuffer view = buffer.duplicate();
        view.order(ByteOrder.nativeOrder());
        view.position(offset);
        return view;
    }

    /** Frees the mesh (and its parts). */
    static void delete(int handle) {
        if (handle < 0) {
            return;
        }
        Mesh mesh = MESHES.remove(handle);
        if (mesh == null) {
            return;
        }
        if (mesh.parts != null) {
            for (int part : mesh.parts) {
                delete(part);
            }
            return;
        }
        bytes -= (long) mesh.vertices * mesh.stride;
        if (buffers()) {
            GL15.glDeleteBuffers(mesh.name);
        } else {
            GL11.glDeleteLists(mesh.name, 1);
        }
    }
}
