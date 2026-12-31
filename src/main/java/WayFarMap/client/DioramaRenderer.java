package WayFarMap.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import WayFarMap.Config;
import WayFarMap.client.map.ChunkScanner;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.waypoint.Waypoint;
import WayFarMap.client.waypoint.WaypointManager;
import WayFarMap.client.waypoint.WaypointRenderer;

/** A local, freely rotating terrain cutout. Its only persistent data is one minimap-sized mesh. */
final class DioramaRenderer {

    // One entry for each existing minimap zoom key position. Odd widths keep a block at the center.
    static final int[] WIDTHS = { 97, 81, 65, 49, 33, 17 };
    static final float AZIMUTH = 24;
    private static final float ELEVATION = 34;
    static final double SIN = Math.sin(Math.toRadians(ELEVATION)), COS = Math.cos(Math.toRadians(ELEVATION));
    private static final int MODEL_LIMIT = 32;
    private static final float[] CAVE_TINT = { 0.32f, 0.37f, 0.46f };
    private static final Set<Class<?>> BROKEN = new HashSet<>();
    private static final DioramaMesh MESH = new DioramaMesh();

    private final Minecraft mc;
    private final DioramaBounds.Layout layout;
    private final float partial, rotation, playerScale;
    private final double px, py, pz, scale, center, feet, cos, sin;
    private final double camera, minHeight, maxHeight;
    private final int left, top, side, size;
    private final List<EntityLivingBase> models = new ArrayList<>();
    private final float[] tint;
    private final float night;

    static void invalidateTextures() {
        MESH.invalidate();
    }

    /** Match the world map's per-block limits, but never allocate a world-sized texture for a small HUD. */
    static int bufferSize(int nativePixels, int size, int zoom, int quality) {
        int side = WIDTHS[Math.max(0, Math.min(WIDTHS.length - 1, zoom))];
        int level = Math.max(0, Math.min(Config.ISO_QUALITY_MAX, quality));
        double blocksAcross = (side + 1) * Math.sqrt(2) * size / (size - 2);
        int limit = (int) Math.ceil(blocksAcross * (8 << level));
        // At most a 2x2 linear resolve, even at the highest level. Never enlarge an already large buffer past 2048.
        double samples = level == 3 ? 2 : 1 + level * 0.25;
        int target = Math.min(2048, (int) Math.ceil(nativePixels * samples));
        return Math.min(limit, target);
    }

    static void draw(Minecraft mc, MapDimension surface, double x, double z, int zoom, float rotation, float partial,
        DioramaBounds.Layout layout) {
        boolean previous = MapDrawer.minimapPass;
        MapDrawer.minimapPass = true;
        try {
            DioramaRenderer scene = new DioramaRenderer(mc, surface, x, z, zoom, rotation, partial, layout);
            if (layout != null) scene.anchor();
            scene.draw();
        } finally {
            MapDrawer.minimapPass = previous;
        }
    }

    private DioramaRenderer(Minecraft mc, MapDimension surface, double x, double z, int zoom, float rotation,
        float partial, DioramaBounds.Layout layout) {
        this.layout = layout;
        this.mc = mc;
        this.partial = partial;
        this.rotation = rotation;
        cos = Math.cos(Math.toRadians(rotation));
        sin = Math.sin(Math.toRadians(rotation));
        px = x;
        py = mc.thePlayer.prevPosY + (mc.thePlayer.posY - mc.thePlayer.prevPosY) * partial - mc.thePlayer.yOffset;
        pz = z;
        side = WIDTHS[zoom];
        left = MathHelper.floor_double(px) - side / 2;
        top = MathHelper.floor_double(pz) - side / 2;
        size = Config.minimapSize;
        center = size / 2.0;
        int layer = MapManager.INSTANCE.getActiveCaveLayer();
        boolean underground = layer >= 0 && Config.lightMode(true) != Config.LIGHT_DAY;
        if (underground) {
            tint = mc.theWorld.provider.hasNoSky ? MapDrawer.isoLightTint(mc, mc.theWorld.provider.dimensionId)
                : CAVE_TINT;
            night = 1f;
        } else {
            tint = MapDrawer.lightTint(mc);
            night = MapDrawer.nightAmount(mc);
        }
        boolean dirty = MESH.terrain()
            .update(mc.theWorld, surface, layer, left, top, side, MathHelper.floor_double(py));
        MESH.update(dirty, side, tint);

        // Reserve room for all corners at any rotation, even while crossing a block. Fit the full relief
        // once for the current landscape. Flying only translates the scene within the remaining margins.
        double radius = (side + 1) * Math.sqrt(2) / 2;
        double horizontal = (center - 1) / radius;
        playerScale = (float) Math.max(horizontal, Math.min(10, size * 0.075));
        feet = center + playerScale * mc.thePlayer.height * COS * 0.5;
        scale = Math.min(horizontal, (size - 1 - feet) / (radius * SIN + MESH.relief() * COS));
        minHeight = MESH.relief() - ((feet - 1) / scale - radius * SIN) / COS;
        maxHeight = ((size - 1 - feet) / scale - radius * SIN) / COS;
        camera = viewHeight(py);
    }

    private void anchor() {
        double originY = feet + camera * COS * scale;
        MESH.bounds.project(cos, sin);
        MESH.bounds.place(layout, size, originY, scale, playerScale * 1.6, Config.minimapX, Config.minimapY);
        // drawContents owns the surrounding matrix for both the framebuffer and scissored paths.
        GL11.glTranslated(layout.dx, layout.dy, 0);
    }

    private double viewHeight(double y) {
        return Math.max(minHeight, Math.min(maxHeight, MESH.height(y)));
    }

    /** Called with an isolated depth buffer (or the HUD's scissored rectangle) and a local GUI projection. */
    private void draw() {
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glPushMatrix();
        try {
            GL11.glTranslated(center, feet, 0);
            GL11.glScaled(scale, -scale, scale);
            GL11.glRotatef(ELEVATION, 1, 0, 0);
            GL11.glRotatef(-rotation, 0, 1, 0);
            GL11.glTranslated(left - px, -camera, top - pz);
            MESH.draw();
        } finally {
            GL11.glPopMatrix();
        }
        collectModels();
        if (MESH.terrain()
            .cave() && !models.isEmpty()) {
            // A cave is an open cutaway. Show its selected passage's occupants above the cut edges.
            // Outdoors, keep terrain depth so walls, roofs and hills occlude models from this camera.
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        }
        float yaw = mc.thePlayer.prevRotationYaw + (mc.thePlayer.rotationYaw - mc.thePlayer.prevRotationYaw) * partial;
        if (Config.playerMarkerShown) {
            // A small bearing at the player's feet stays legible when the model is only a few pixels tall.
            GL11.glPushMatrix();
            GL11.glTranslated(center, feet, 400);
            GL11.glScaled(playerScale, playerScale * SIN, 1);
            GL11.glRotatef(yaw + rotation, 0, 0, 1);
            if (Config.playerMarkerOutline) {
                bearing(0.55, 0.94, Config.playerMarkerOutlineColor);
            }
            bearing(0.65, 0.84, Config.playerMarkerColor);
            GL11.glPopMatrix();
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glEnable(GL11.GL_COLOR_MATERIAL);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        for (EntityLivingBase entity : models) {
            drawEntity(entity, false);
        }
        // Keep the local model visible in a forest or under a roof, in front of the terrain and other models.
        boolean playerDrawn = Config.playerMarkerShown && drawEntity(mc.thePlayer, true);
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL12.GL_RESCALE_NORMAL);
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glEnable(GL11.GL_BLEND);
        OpenGlHelper
            .glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        if (Config.waypointsOnMinimap) {
            drawWaypoints();
        }
        if (Config.minimapPlayerNames) {
            for (EntityLivingBase entity : models) {
                if (entity instanceof EntityPlayer && !BROKEN.contains(entity.getClass())) {
                    drawName((EntityPlayer) entity);
                }
            }
        }
        if (!playerDrawn) {
            MapDrawer.drawPlayerArrow(center, center, yaw + rotation, 3.5f);
        }
    }

    private static void bearing(double inner, double outer, int color) {
        GL11.glColor3ub((byte) (color >> 16), (byte) (color >> 8), (byte) color);
        GL11.glBegin(GL11.GL_QUAD_STRIP);
        for (int i = -12; i <= 12; i++) {
            double angle = i * Math.PI / 12;
            double x = Math.sin(angle), z = Math.cos(angle);
            double radius = i == 0 ? outer + 0.65 : outer;
            GL11.glVertex2d(x * inner, z * inner);
            GL11.glVertex2d(x * radius, z * radius);
        }
        GL11.glEnd();
    }

    /** Same client lists as the 3D world map. Reject positions outside this cutout before any chunk lookup. */
    private void collectModels() {
        for (Object value : mc.theWorld.playerEntities) {
            if (value instanceof EntityPlayer && value != mc.thePlayer) {
                consider((EntityPlayer) value);
            }
        }
        for (Object value : mc.theWorld.loadedEntityList) {
            if (value instanceof EntityLivingBase && !(value instanceof EntityPlayer)) {
                consider((EntityLivingBase) value);
            }
        }
    }

    private void consider(EntityLivingBase entity) {
        double x = entity.prevPosX + (entity.posX - entity.prevPosX) * partial;
        double z = entity.prevPosZ + (entity.posZ - entity.prevPosZ) * partial;
        double y = entity.prevPosY + (entity.posY - entity.prevPosY) * partial - entity.yOffset;
        if (x < left || x >= left + side
            || z < top
            || z >= top + side
            || Math.abs(y - py) > Config.entityVerticalRange
            || entity.isDead
            || entity.isInvisible()
            || entity.getHealth() <= 0
            || BROKEN.contains(entity.getClass())) {
            return;
        }
        // Skip expensive classification and chunk checks for mobs that cannot displace the last model.
        double rank = priority(entity);
        if (models.size() == MODEL_LIMIT && rank >= priority(models.get(MODEL_LIMIT - 1))) {
            return;
        }
        if (entity instanceof EntityPlayer) {
            if (!Config.otherPlayers(true) && !TeamMates.INSTANCE.isTeammate(entity.getUniqueID())) {
                return;
            }
        } else if (MapDrawer.entityColor(entity) == 0) {
            return;
        }
        int blockX = MathHelper.floor_double(x), blockZ = MathHelper.floor_double(z);
        int index = (blockZ - top) * side + blockX - left;
        if (!MESH.visible(index, y, entity.height)
            || !ChunkScanner.isChunkReady(mc.theWorld, blockX >> 4, blockZ >> 4)) {
            return;
        }
        // The minimum pixel size can lift a distant model above a wall that hides its real body.
        // Check the head and feet at world scale before enlarging it. Depth handles partial cover.
        if (!MESH.terrain()
            .cave() && modelScale(entity) > scale) {
            double h = MESH.height(y);
            if (MESH.occluded(x - left, h + entity.height * 0.95, z - top, sin, cos, SIN / COS)
                && MESH.occluded(x - left, h + entity.height * 0.1, z - top, sin, cos, SIN / COS)) {
                return;
            }
        }
        // Keep nearby players first, then the nearest mobs.
        int pos = models.size();
        while (pos > 0 && rank < priority(models.get(pos - 1))) {
            pos--;
        }
        models.add(pos, entity);
        if (models.size() > MODEL_LIMIT) {
            models.remove(MODEL_LIMIT);
        }
    }

    private double priority(EntityLivingBase entity) {
        double dx = entity.posX - px, dz = entity.posZ - pz;
        return dx * dx + dz * dz + (entity instanceof EntityPlayer ? 0 : side * side);
    }

    private float modelScale(EntityLivingBase entity) {
        if (entity == mc.thePlayer) {
            return playerScale;
        }
        // Keep small animals recognizable at HUD size without enlarging already large creatures.
        double extent = Math.max(entity.height, entity.width);
        double minimum = playerScale * (entity instanceof EntityPlayer ? 0.9 : 0.8);
        double fit = extent < 1 ? Math.max(0.6, extent) : Math.max(1, extent / 2);
        float natural = (float) Math.max(scale, minimum / fit);
        return entity instanceof EntityPlayer ? natural : natural * Config.minimapDioramaMobScale / 100f;
    }

    private boolean drawEntity(EntityLivingBase entity, boolean self) {
        if (BROKEN.contains(entity.getClass())) {
            return false;
        }
        double dx = entity.prevPosX + (entity.posX - entity.prevPosX) * partial - px;
        double dz = entity.prevPosZ + (entity.posZ - entity.prevPosZ) * partial - pz;
        double y = entity.prevPosY + (entity.posY - entity.prevPosY) * partial - entity.yOffset;
        double dy = viewHeight(y) - camera;
        double toward = dx * sin + dz * cos;
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        boolean drawn = MapModelRenderer.draw(
            entity,
            center + (dx * cos - dz * sin) * scale,
            feet + (toward * SIN - dy * COS) * scale,
            self ? 500 : (toward * COS + dy * SIN) * scale,
            modelScale(entity),
            rotation,
            ELEVATION,
            partial,
            MapModelRenderer.light(mc.theWorld, entity, night, tint));
        if (!drawn) {
            BROKEN.add(entity.getClass());
        }
        return drawn;
    }

    private void drawName(EntityPlayer player) {
        double dx = player.prevPosX + (player.posX - player.prevPosX) * partial - px;
        double dz = player.prevPosZ + (player.posZ - player.prevPosZ) * partial - pz;
        double y = player.prevPosY + (player.posY - player.prevPosY) * partial - player.yOffset;
        double x = center + (dx * cos - dz * sin) * scale;
        double topY = feet + ((dx * sin + dz * cos) * SIN - (viewHeight(y) - camera) * COS) * scale
            - player.height * COS * modelScale(player);
        String name = player.getCommandSenderName();
        int half = mc.fontRenderer.getStringWidth(name) / 2;
        if (Math.abs(x - center) < half * 0.55 + playerScale && Math.abs(topY - center) < playerScale * 1.5) {
            return;
        }
        GL11.glPushMatrix();
        GL11.glTranslated(x, topY - 6, 0);
        GL11.glScalef(0.55f, 0.55f, 1);
        mc.fontRenderer.drawStringWithShadow(name, -half, 0, 0xFFFFFF);
        GL11.glPopMatrix();
    }

    private void drawWaypoints() {
        int dimension = mc.theWorld.provider.dimensionId;
        for (Waypoint point : WaypointManager.INSTANCE.getVisibleWaypoints(dimension)) {
            double dx = point.x + 0.5 - px, dz = point.z + 0.5 - pz;
            double extent = Math.max(Math.abs(dx), Math.abs(dz));
            double factor = Math.min(1, side * 0.5 / Math.max(1, extent));
            double dy = factor < 1 ? 0 : viewHeight(point.y) - camera;
            double x = center + (dx * cos - dz * sin) * factor * scale;
            double y = feet + ((dx * sin + dz * cos) * factor * SIN - dy * COS) * scale;
            if (layout != null) {
                int padding = Math.round(Config.minimapWaypointSize / 2f) + 2;
                x = DioramaBounds.Layout.marker(x, layout.dx, size, padding);
                y = DioramaBounds.Layout.marker(y, layout.dy, size, padding);
            }
            if (Math.abs(x - center) > playerScale || Math.abs(y - center) > playerScale) {
                WaypointRenderer.drawMapMarker(point, x, y, Config.minimapWaypointSize, false);
            }
        }
    }
}
