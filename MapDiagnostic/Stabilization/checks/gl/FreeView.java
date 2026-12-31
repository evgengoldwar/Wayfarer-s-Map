package WayFarMap.client.map.iso;

import org.lwjgl.opengl.GL11;

/** Replaces only the Minecraft scene in the standalone GL probe. Never compiled into the mod. */
public final class FreeView {

    public static final FreeView INSTANCE = new FreeView();
    static boolean fail;

    void drawOffscreen(int dim, IsoProjection p, double x, double z, double pixels, int width, int height,
        boolean night, long started) {
        drawOffscreen(dim, p, x, z, pixels, width, height, night);
    }

    void drawOffscreen(int dim, IsoProjection p, double x, double z, double pixels, int width, int height,
        boolean night) {
        if (fail) throw new IllegalStateException("Injected draw failure");
        GL11.glClearColor(1, 0, 0, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
    }

    boolean hasDepth() {
        return true;
    }

    boolean settled() {
        return true;
    }

    boolean incomplete() {
        return false;
    }
}
