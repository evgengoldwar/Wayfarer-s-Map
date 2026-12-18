package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.client.renderer.OpenGlHelper;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLContext;

/**
 * The free 3D view's drawings on the graphics card: quads of {@link FreeMesher} (textured) or {@link FreeLod} vertices
 * in vertex buffers of their own, by handle (render thread). Not display lists: with Angelica those are emulated, each
 * copied again into a format of its own, and drawing one costs more than drawing a buffer. Where the card has no
 * vertex buffers (OpenGL before 1.5), display lists of the same vertices.
 */
final class FreeMeshes {

    private static final class Mesh {

        /** The buffer, or the display list without buffers; 0 for a mesh only of parts. */
        int name;
        int vertices, stride, colorAt, lightAt;
        boolean textured;
        /** Meshes drawn with it, one after the other (a drawing handed over in parts). */
        int[] parts;
    }

    private static final Map<Integer, Mesh> MESHES = new HashMap<>();
    private static int nextHandle = 1;
    private static ByteBuffer scratch = BufferUtils.createByteBuffer(1 << 20);
    private static long bytes;

    private FreeMeshes() {}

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
        int size = (to - from) * 4;
        if (scratch.capacity() < size) {
            scratch = BufferUtils.createByteBuffer(Integer.highestOneBit(size) * 2);
        }
        scratch.clear();
        scratch.order(ByteOrder.nativeOrder());
        scratch.asIntBuffer()
            .put(data, from, to - from);
        scratch.limit(size);
        Mesh mesh = new Mesh();
        mesh.vertices = (to - from) / ints;
        mesh.stride = ints * 4;
        mesh.textured = textured;
        mesh.colorAt = textured ? 20 : 12;
        mesh.lightAt = textured ? 24 : 16;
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
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mesh.name);
        pointers(mesh, null);
        GL11.glDrawArrays(GL11.GL_QUADS, 0, mesh.vertices);
        disable(mesh);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    /** The vertex arrays of the mesh: from the bound buffer if {@code data} is null. */
    private static void pointers(Mesh mesh, ByteBuffer data) {
        int stride = mesh.stride;
        if (data == null) {
            GL11.glVertexPointer(3, GL11.GL_FLOAT, stride, 0L);
        } else {
            GL11.glVertexPointer(3, GL11.GL_FLOAT, stride, view(data, 0));
        }
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        if (mesh.textured) {
            if (data == null) {
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, 12L);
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
