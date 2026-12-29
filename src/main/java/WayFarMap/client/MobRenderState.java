package WayFarMap.client;

import net.minecraft.client.renderer.OpenGlHelper;

import org.lwjgl.opengl.GL11;

import WayFarMap.client.map.iso.TessGuard;

/** Shared push/pop boundary for the two diagnostic mob renderers. */
final class MobRenderState {

    private final int framebuffer;
    private final int[] stacks;

    MobRenderState(int framebuffer) {
        this.framebuffer = framebuffer;
        stacks = TessGuard.stacks();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
    }

    void restore() {
        OpenGlHelper.func_153171_g(OpenGlHelper.field_153198_e, framebuffer);
        TessGuard.popDrawing(stacks);
    }
}
