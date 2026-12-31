package WayFarMap.client.gui;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;

import org.lwjgl.input.Mouse;

import WayFarMap.Config;
import WayFarMap.client.TeamMates;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.map.iso.IsoProjection;
import WayFarMap.client.waypoint.Waypoint;

/** Panning, zoom, travel and projection between world and screen coordinates. */
final class MapCamera {

    private final GuiWorldMap screen;

    MapCamera(GuiWorldMap screen) {
        this.screen = screen;
    }

    private static final int DEFAULT_ZOOM = 3;

    /** Zoom level is kept between openings of the map. */
    static int zoomIndex = DEFAULT_ZOOM;

    /** How fast the zoom animation approaches the target zoom (higher is faster). */
    private static final double ZOOM_SPEED = 18.0;

    double centerX;
    double centerZ;
    /** Height of the point we centered on. The stored camera coordinates are projected onto REFERENCE_Y. */
    double focusY = IsoProjection.REFERENCE_Y;
    /** Currently displayed scale; animates towards {@code Config.MAP_ZOOMS[zoomIndex]}. */
    double scale = Config.MAP_ZOOMS[zoomIndex];

    /** World point that stays under {@link #anchorScreenX}/{@link #anchorScreenY} while the zoom animates. */
    private double anchorWorldX, anchorWorldZ, anchorScreenX, anchorScreenY;
    boolean zooming;

    /** Longest glide of the view to a point, and how far (in screens) it starts from at most. */
    private static final int FLIGHT_MAX_MS = 650;
    private static final double FLIGHT_MAX_SCREENS = 1.5;
    /** Glide of the view to a point: from where it was to where it goes; flightStart is 0 when not gliding. */
    private double flightFromX, flightFromZ, flightToX, flightToZ;
    private long flightStart;
    private int flightMillis;

    boolean dragging;
    /**
     * Follow mode is on but the map was dragged away from the player: it stops following until the map is centered
     * on the player again (Space, the follow button, reopening the map).
     */
    boolean followPaused;
    private int lastRawMouseX;
    private int lastRawMouseY;
    long lastFrameNanos;

    /** The zoom as "4:1" or "1:8". */
    String zoomText() {
        double targetScale = Config.MAP_ZOOMS[zoomIndex];
        return targetScale >= 1 ? (int) targetScale + ":1" : "1:" + (int) Math.round(1 / targetScale);
    }

    /** World move {dx, dz} that shows as the screen move (ox, oy); in 3D on the plane at sea level. */
    private double[] screenToWorldOffset(double ox, double oy) {
        if (screen.isoShown()) {
            IsoProjection p = IsoCamera.isoProjection();
            return p.ground(ox / scale, oy / scale / p.sinE);
        }
        return new double[] { ox / scale, oy / scale };
    }

    /** Screen position {x, y} of a world point. */
    double[] toScreen(double x, double y, double z) {
        if (screen.isoShown()) {
            IsoProjection p = IsoCamera.isoProjection();
            return new double[] { screen.width / 2.0 + (p.u(x, z) - p.u(centerX, centerZ)) * scale,
                screen.height / 2.0 + (p.v(x, y, z) - p.v(centerX, IsoProjection.REFERENCE_Y, centerZ)) * scale };
        }
        return new double[] { screen.width / 2.0 + (x - centerX) * scale, screen.height / 2.0 + (z - centerZ) * scale };
    }

    /**
     * Block under the screen point: {x, y, z}, where y is only known in 3D (the block seen there; -1 otherwise).
     * In 3D where nothing is drawn, the point at sea level.
     */
    int[] blockAt(int mouseX, int mouseY) {
        if (screen.isoShown()) {
            IsoProjection p = IsoCamera.isoProjection();
            int[] hit = FreeView.INSTANCE.pick(
                GuiWorldMap.viewDimension(),
                p,
                centerX,
                centerZ,
                scale,
                mouseX - screen.width / 2.0,
                mouseY - screen.height / 2.0);
            if (hit != null) {
                return hit;
            }
            double[] ground = p.unproject(
                p.u(centerX, centerZ) + (mouseX - screen.width / 2.0) / scale,
                p.v(centerX, IsoProjection.REFERENCE_Y, centerZ) + (mouseY - screen.height / 2.0) / scale,
                IsoProjection.REFERENCE_Y);
            return new int[] { MathHelper.floor_double(ground[0]), -1, MathHelper.floor_double(ground[1]) };
        }
        return new int[] { MathHelper.floor_double(centerX + (mouseX - screen.width / 2.0) / scale), -1,
            MathHelper.floor_double(centerZ + (mouseY - screen.height / 2.0) / scale) };
    }

    /** Puts a world point in the middle of the screen (in 3D the point itself, not the ground below it). */
    void centerOn(double x, double y, double z) {
        flightStart = 0;
        focusY = screen.isoShown() ? y : IsoProjection.REFERENCE_Y;
        if (screen.isoShown()) {
            IsoProjection p = IsoCamera.isoProjection();
            double toward = p.toward(x, z) + (IsoProjection.REFERENCE_Y - y) * p.cosE / p.sinE;
            double[] center = p.ground(p.u(x, z), toward);
            centerX = center[0];
            centerZ = center[1];
        } else {
            centerX = x;
            centerZ = z;
        }
    }

    /**
     * Glides the view to a world point, like {@link #centerOn} but over a moment: quicker for short ways, eased at
     * both ends. From far away it starts a screen and a half off, so the way there isn't a blur of maps to load.
     */
    void flyTo(double x, double y, double z) {
        double fromX = centerX, fromZ = centerZ;
        centerOn(x, y, z);
        double toX = centerX, toZ = centerZ;
        double pixels = Math.hypot(toX - fromX, toZ - fromZ) * scale;
        if (!Config.mapSmoothCamera || pixels < 1) {
            return;
        }
        double far = FLIGHT_MAX_SCREENS * Math.max(screen.width, screen.height);
        if (pixels > far) {
            double part = far / pixels;
            fromX = toX + (fromX - toX) * part;
            fromZ = toZ + (fromZ - toZ) * part;
            pixels = far;
        }
        flightFromX = fromX;
        flightFromZ = fromZ;
        flightToX = toX;
        flightToZ = toZ;
        flightMillis = (int) Math.min(FLIGHT_MAX_MS, 200 + Math.sqrt(pixels) * 14);
        flightStart = System.currentTimeMillis();
        centerX = fromX;
        centerZ = fromZ;
    }

    /** Moves and zooms the view once per frame, so panning is as smooth as the frame rate allows. */
    void updateView(float partialTicks) {
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - lastFrameNanos) / 1.0e9);
        lastFrameNanos = now;

        if (flightStart != 0) {
            float t = Math.min(1f, (System.currentTimeMillis() - flightStart) / (float) flightMillis);
            // Eased in and out: sets off softly and comes to rest softly.
            double eased = t < 0.5f ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
            centerX = flightFromX + (flightToX - flightFromX) * eased;
            centerZ = flightFromZ + (flightToZ - flightFromZ) * eased;
            if (t >= 1f) {
                flightStart = 0;
            }
        }

        if (dragging) {
            if (!Mouse.isButtonDown(0)) {
                dragging = false;
            } else {
                // Raw window coordinates give sub-GUI-pixel precision at any GUI scale.
                int rawX = Mouse.getX();
                int rawY = Mouse.getY();
                double dx = (rawX - lastRawMouseX) * (double) screen.width / screen.client().displayWidth;
                double dy = -(rawY - lastRawMouseY) * (double) screen.height / screen.client().displayHeight;
                lastRawMouseX = rawX;
                lastRawMouseY = rawY;
                double[] move = screenToWorldOffset(dx, dy);
                centerX -= move[0];
                centerZ -= move[1];
                if (zooming) {
                    anchorWorldX -= move[0];
                    anchorWorldZ -= move[1];
                }
            }
        }

        if (zooming) {
            double target = Config.MAP_ZOOMS[zoomIndex];
            // Interpolate in log space so every zoom step feels equally fast.
            double t = 1.0 - Math.exp(-ZOOM_SPEED * seconds);
            double logScale = Math.log(scale) + (Math.log(target) - Math.log(scale)) * t;
            scale = Math.exp(logScale);
            if (Math.abs(scale - target) < target * 0.002) {
                scale = target;
                zooming = false;
            }
            double[] offset = screenToWorldOffset(
                anchorScreenX - screen.width / 2.0,
                anchorScreenY - screen.height / 2.0);
            centerX = anchorWorldX - offset[0];
            centerZ = anchorWorldZ - offset[1];
        }

        screen.isoCamera.updateIsoTurn(seconds);

        if (following() && flightStart == 0) {
            // Follow mode: the player stays in the middle as they walk, zoomed around them too.
            EntityPlayer player = screen.client().thePlayer;
            centerOn(
                player.prevPosX + (player.posX - player.prevPosX) * partialTicks,
                player.lastTickPosY + (player.posY - player.lastTickPosY) * partialTicks - player.yOffset,
                player.prevPosZ + (player.posZ - player.prevPosZ) * partialTicks);
        }
    }

    /** The map keeps the player in the middle: follow mode, not dragged away, in the player's dimension. */
    boolean following() {
        return Config.mapFollowPlayer && !followPaused
            && !dragging
            && screen.client().thePlayer != null
            && !MapManager.INSTANCE.isViewingOtherDimension();
    }

    /**
     * The world point in the middle of the screen: in 3D the block seen there, on the flat map the ground from its
     * heights (sea level where unknown).
     */
    double[] middlePoint() {
        if (screen.isoShown()) {
            int[] block = blockAt(screen.width / 2, screen.height / 2);
            if (block[1] >= 0) {
                return new double[] { block[0] + 0.5, block[1] + 1, block[2] + 0.5 };
            }
            return new double[] { centerX, IsoProjection.REFERENCE_Y, centerZ };
        }
        int ground = MapManager.INSTANCE
            .getViewSurfaceHeight(MathHelper.floor_double(centerX), MathHelper.floor_double(centerZ));
        return new double[] { centerX, ground > 0 ? ground : IsoProjection.REFERENCE_Y, centerZ };
    }

    /** Centers the map on the teammate, switching to their dimension if needed. */
    void goToTeammate(TeamMates.Mate mate) {
        followPaused = Config.mapFollowPlayer;
        double[] position = TeamMates.INSTANCE.position(mate, 1f);
        if (mate.dimension != GuiWorldMap.viewDimension()) {
            // Another dimension's map: no way to glide there from here.
            showDimension(mate.dimension);
            centerOn(position[0], position[1], position[2]);
        } else {
            flyTo(position[0], position[1], position[2]);
        }
        zooming = false;
    }

    /** Shows the waypoint in the middle of the map, switching to its dimension if it has a saved map. */
    void centerOnWaypoint(Waypoint waypoint) {
        followPaused = Config.mapFollowPlayer;
        if (waypoint.dimension != GuiWorldMap.viewDimension()) {
            if (waypoint.dimension == screen.client().theWorld.provider.dimensionId) {
                showDimension(waypoint.dimension);
            } else {
                for (MapManager.SavedDimension other : MapManager.INSTANCE.listSavedDimensions()) {
                    if (other.id == waypoint.dimension) {
                        showDimension(waypoint.dimension);
                        break;
                    }
                }
            }
        }
        centerOn(waypoint.x + 0.5, waypoint.y, waypoint.z + 0.5);
        zooming = false;
    }

    /** Switches the map to a saved dimension, keeping the view roughly in place (Nether coordinates are 1:8). */
    void showDimension(int id) {
        int from = GuiWorldMap.viewDimension();
        if (id == from) {
            return;
        }
        MapManager.INSTANCE.viewDimension(id);
        if (id == screen.client().theWorld.provider.dimensionId) {
            centerOn(
                screen.client().thePlayer.posX,
                screen.client().thePlayer.boundingBox.minY,
                screen.client().thePlayer.posZ);
        } else if (id == -1 && from != -1) {
            centerX /= 8;
            centerZ /= 8;
        } else if (from == -1 && id != -1) {
            centerX *= 8;
            centerZ *= 8;
        }
        zooming = false;
        scale = Config.MAP_ZOOMS[zoomIndex];
        screen.drag.cancelClaim();
        screen.layers.applySearch();
    }

    /** Grabbing the map stops a glide and pauses following until the player is centered again. */
    void startPan() {
        dragging = true;
        flightStart = 0;
        followPaused = Config.mapFollowPlayer;
        lastRawMouseX = Mouse.getX();
        lastRawMouseY = Mouse.getY();
    }

    /** One zoom step in ({@code step > 0}) or out, keeping the block at that screen point in place. */
    void zoomBy(int step, double screenX, double screenY) {
        int newIndex = Math.max(0, Math.min(Config.MAP_ZOOMS.length - 1, zoomIndex + step));
        if (newIndex == zoomIndex) {
            return;
        }
        anchorScreenX = screenX;
        anchorScreenY = screenY;
        double[] offset = screenToWorldOffset(anchorScreenX - screen.width / 2.0, anchorScreenY - screen.height / 2.0);
        anchorWorldX = centerX + offset[0];
        anchorWorldZ = centerZ + offset[1];
        zoomIndex = newIndex;
        zooming = true;
        // Zooming takes the view over from a glide.
        flightStart = 0;
    }

    /** World box {minX, minZ, maxX, maxZ} on the screen; in 3D all the ground that can show up, at any height. */
    double[] visibleWorldBox() {
        if (!screen.isoShown()) {
            double halfWidth = screen.width / 2.0 / scale, halfHeight = screen.height / 2.0 / scale;
            return new double[] { centerX - halfWidth, centerZ - halfHeight, centerX + halfWidth,
                centerZ + halfHeight };
        }
        IsoProjection p = IsoCamera.isoProjection();
        double u0 = p.u(centerX, centerZ), v0 = p.v(centerX, IsoProjection.REFERENCE_Y, centerZ);
        double[] box = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
        for (double sx : new double[] { -screen.width / 2.0, screen.width / 2.0 }) {
            for (double sy : new double[] { -screen.height / 2.0, screen.height / 2.0 }) {
                for (double y : new double[] { 0, IsoProjection.TOP }) {
                    double[] point = p.unproject(u0 + sx / scale, v0 + sy / scale, y);
                    box[0] = Math.min(box[0], point[0]);
                    box[1] = Math.min(box[1], point[1]);
                    box[2] = Math.max(box[2], point[0]);
                    box[3] = Math.max(box[3], point[1]);
                }
            }
        }
        return box;
    }
}
