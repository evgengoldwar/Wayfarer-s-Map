package WayFarMap.client.gui;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.Tessellator;

import org.lwjgl.opengl.GL11;

import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.map.iso.IsoProjection;

/** The world map's lower-left dial. Its axes follow the ground, its heading is the top of the screen. */
final class IsoCompass {

    static final int RADIUS = 30;
    private static final int X = RADIUS + 6;
    static final int RIGHT = X + RADIUS;
    private static final String[] CARDINAL = { "n", "e", "s", "w" };
    private static final String[] HEADING = { "ne", "se", "sw", "nw" };
    private static final int[] DX = { 0, 1, 0, -1 }, DZ = { -1, 0, 1, 0 };
    private static final int STEPS = 48;
    private static final double[] RIM_X = new double[STEPS + 1], RIM_Y = new double[STEPS + 1];

    static {
        for (int i = 0; i <= STEPS; i++) {
            double angle = i * Math.PI * 2 / STEPS;
            RIM_X[i] = Math.sin(angle);
            RIM_Y[i] = -Math.cos(angle);
        }
    }

    private IsoCompass() {}

    /** Compass bearings run clockwise from -Z. Screen up is opposite the vector toward the viewer. */
    static int bearing(IsoProjection view) {
        return Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(-view.towardX, view.towardZ))), 360);
    }

    static String tooltip(IsoProjection view) {
        String direction = Lang.format("wayfarmap.option.map.isoRotation." + HEADING[bearing(view) / 90]);
        return Lang.format("wayfarmap.iso.heading", direction);
    }

    static boolean contains(int mouseX, int mouseY, int cy) {
        int dx = mouseX - X, dy = mouseY - cy;
        return dx * dx + dy * dy <= RADIUS * RADIUS;
    }

    static void draw(FontRenderer font, IsoProjection view, int cy) {
        // With the view tilted, projected east and north are not perpendicular. Project each world axis
        // independently and normalize it to the dial, just as a line on the map points to that direction.
        drawRose(view, cy);
        for (int i = 0; i < 4; i++) {
            double dx = view.u(DX[i], DZ[i]), dy = view.v(DX[i], 0, DZ[i]);
            double scale = 20 / Math.hypot(dx, dy);
            int x = X + (int) Math.round(dx * scale), y = cy + (int) Math.round(dy * scale);
            String label = Lang.format("wayfarmap.iso.compass." + CARDINAL[i]);
            Theme.centered(font, label, x, y - 4, i == 0 ? Theme.DANGER : Theme.TEXT);
        }
        int degrees = bearing(view);
        String up = Lang.format("wayfarmap.iso.compass." + HEADING[degrees / 90]);
        Theme.centered(font, up, X, cy - 20, Theme.ACCENT);
        Theme.centered(font, degrees + "°", X, cy + 12, Theme.TEXT);
    }

    private static void drawRose(IsoProjection view, int cy) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_CULL_FACE);
            Tessellator t = Tessellator.instance;
            t.startDrawing(GL11.GL_TRIANGLES);
            // Rim, face and ticks share one batch with the faceted needle.
            disc(t, cy, RADIUS, Theme.BORDER);
            disc(t, cy, RADIUS - 1, Theme.PANEL);
            for (int i = 0; i < STEPS; i += 2) {
                double x = RIM_X[i], y = RIM_Y[i];
                double half = i == 0 ? 3.5 : 1;
                t.setColorOpaque_I(i == 0 ? Theme.ACCENT : Theme.TEXT_DISABLED);
                t.addVertex(X + x * 28 - y * half, cy + y * 28 + x * half, 0);
                t.addVertex(X + x * 28 + y * half, cy + y * 28 - x * half, 0);
                t.addVertex(X + x * (i == 0 ? 23 : 26), cy + y * (i == 0 ? 23 : 26), 0);
            }
            for (int i = 0; i < 4; i++) {
                double dx = view.u(DX[i], DZ[i]), dy = view.v(DX[i], 0, DZ[i]);
                double length = Math.hypot(dx, dy);
                double x = dx / length, y = dy / length;
                int color = i == 0 ? Theme.DANGER : i == 2 ? Theme.TEXT : Theme.TEXT_MUTED;
                int reach = i == 0 ? 14 : 12;
                for (int side = -1; side <= 1; side += 2) {
                    t.setColorOpaque_I(side == 1 ? color : Theme.blend(color, Theme.PANEL, 0.35));
                    t.addVertex(X, cy, 0);
                    t.addVertex(X - side * y * 3, cy + side * x * 3, 0);
                    t.addVertex(X + x * reach, cy + y * reach, 0);
                }
            }
            disc(t, cy, 3, Theme.PANEL);
            disc(t, cy, 1.5, Theme.TEXT);
            t.draw();
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static void disc(Tessellator t, int cy, double radius, int color) {
        t.setColorOpaque_I(color);
        int step = radius > 3 ? 1 : 4;
        for (int i = 0; i < STEPS; i += step) {
            t.addVertex(X, cy, 0);
            t.addVertex(X + RIM_X[i] * radius, cy + RIM_Y[i] * radius, 0);
            t.addVertex(X + RIM_X[i + step] * radius, cy + RIM_Y[i + step] * radius, 0);
        }
    }
}
