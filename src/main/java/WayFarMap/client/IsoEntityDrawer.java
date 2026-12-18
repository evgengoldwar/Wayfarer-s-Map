package WayFarMap.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityOtherPlayerMP;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import WayFarMap.Config;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.map.iso.IsoMap;
import WayFarMap.client.map.iso.IsoProjection;

/**
 * Draws the player and the mobs on the 3D world map as the game's own 3D models (skin, armor, walking, where they
 * look), seen from the same side and height as the map so they stand in it like the blocks. Done like the inventory
 * screen draws the player, with the map's view instead of the inventory's.
 * <p>
 * Mobs are drawn only where the map shows them: in sight of the map's viewer (not in caves, under roofs or trees) and
 * big enough to make out; anywhere else they are simply not there. The parts of a model behind what the map shows
 * (a wall in front of the player, a roof) are hidden, pixel by pixel, by the depth of the map's tiles.
 */
public final class IsoEntityDrawer {

    /** Smallest size the player is drawn at when the map is zoomed out, in GUI pixels per block (1.8 tall). */
    private static final float PLAYER_MIN_PIXELS_PER_BLOCK = 9f;
    /** Mobs are left out below this zoom, in GUI pixels per block: too small to make out. */
    private static final double MOB_MIN_PIXELS_PER_BLOCK = 4;
    /** In front of the map and what is drawn on it. */
    private static final float DEPTH = 200f;
    /** Mobs drawn at most (the nearest to the middle of the screen), so a crowded farm can't slow the map down. */
    private static final int MOB_LIMIT = 256;
    /** How often a mob's view to the viewer is checked again, in ticks. */
    private static final int SIGHT_TICKS = 4;
    /** How far along the line of sight blocks are looked for, in blocks. */
    private static final double SIGHT_DISTANCE = 96;

    /** Depth of the parts of the map hiding a model: in front of every model (they are drawn at {@link #DEPTH}). */
    private static final float HIDING_DEPTH = 700f;
    /** Points of the map looked at per model at most, for hiding its parts behind the map. */
    private static final int HIDING_SAMPLES = 40_000;
    /** How far (blocks toward the viewer) the map must be in front of a model to hide it. */
    private static final double HIDING_MARGIN = 0.1;
    private static float[] hidingGrid = new float[0];

    /** Kinds of mobs whose renderer failed here: not drawn from then on. */
    private static final Set<Class<?>> BROKEN = new HashSet<>();
    /** Whether each mob was in sight, and when that was checked (world time). */
    private static final Map<EntityLivingBase, long[]> SIGHT = new WeakHashMap<>();
    /** Set once drawing the player failed (a mod's player renderer): the arrow is drawn from then on. */
    private static boolean playerFailed;

    private IsoEntityDrawer() {}

    private static final class Item {

        final EntityLivingBase entity;
        /** Name shown over the model (other players), or null; and its color. */
        String name;
        int nameColor;
        final double sx, sy, depth;
        final float scale;
        /** Where it stands in the world. */
        double x, y, z;

        Item(EntityLivingBase entity, double sx, double sy, double depth, float scale) {
            this.entity = entity;
            this.sx = sx;
            this.sy = sy;
            this.depth = depth;
            this.scale = scale;
        }
    }

    /**
     * Draws the mobs in sight and, if {@code withPlayer}, the player.
     *
     * @param pixelsPerBlock the map's scale, GUI pixels per block
     * @return whether the player was drawn (if not, draw the arrow)
     */
    public static boolean draw(Minecraft mc, MapDrawer.Projection screen, double pixelsPerBlock,
        IsoProjection projection, int width, int height, float partialTicks, boolean withMobs, boolean withPlayer) {
        return draw(mc, screen, pixelsPerBlock, projection, width, height, partialTicks, withMobs, withPlayer, null);
    }

    /**
     * As above; with {@code map} (the live 3D map, its depth still in the depth buffer) the models hide behind the
     * map by that depth: the same at any angle, zoom and cut.
     */
    public static boolean draw(Minecraft mc, MapDrawer.Projection screen, double pixelsPerBlock,
        IsoProjection projection, int width, int height, float partialTicks, boolean withMobs, boolean withPlayer,
        FreeView map) {
        int cut = map == null ? FreeView.NO_CUT : map.cut();
        List<Item> items = new ArrayList<>();
        boolean player = withPlayer && !playerFailed;
        if (player) {
            float playerScale = (float) Math.max(PLAYER_MIN_PIXELS_PER_BLOCK, pixelsPerBlock);
            items.add(item(mc.thePlayer, screen, projection, partialTicks, playerScale));
        }
        if (withMobs) {
            addPlayers(mc, screen, projection, width, height, partialTicks, pixelsPerBlock, items, cut);
        }
        if (withMobs && pixelsPerBlock >= MOB_MIN_PIXELS_PER_BLOCK) {
            List<Item> mobs = new ArrayList<>();
            long now = mc.theWorld.getTotalWorldTime();
            float margin = (float) (pixelsPerBlock * 3);
            for (Object o : mc.theWorld.loadedEntityList) {
                if (!(o instanceof EntityLiving)) {
                    continue;
                }
                EntityLiving mob = (EntityLiving) o;
                if (mob.isDead || mob.isInvisible()
                    || BROKEN.contains(mob.getClass())
                    || MapDrawer.entityColor(mob) == 0) {
                    continue;
                }
                Item item = item(mob, screen, projection, partialTicks, (float) pixelsPerBlock);
                if (item.sx < -margin || item.sy < -margin || item.sx > width + margin || item.sy > height + margin) {
                    continue;
                }
                if (inSight(mc.theWorld, mob, projection, now, cut)) {
                    mobs.add(item);
                }
            }
            if (mobs.size() > MOB_LIMIT) {
                final double cx = width / 2.0, cy = height / 2.0;
                mobs.sort(
                    (a, b) -> Double.compare(
                        (a.sx - cx) * (a.sx - cx) + (a.sy - cy) * (a.sy - cy),
                        (b.sx - cx) * (b.sx - cx) + (b.sy - cy) * (b.sy - cy)));
                mobs = mobs.subList(0, MOB_LIMIT);
            }
            items.addAll(mobs);
        }
        if (items.isEmpty()) {
            return false;
        }
        // Far ones first, each over what is behind it.
        items.sort((a, b) -> Double.compare(a.depth, b.depth));

        boolean playerDrawn = false;
        // Night as the map shows it (the time of day, or the day/night buttons): the models get darker with it.
        float night = MapDrawer.isoNightAmount(mc, mc.theWorld.provider.dimensionId);
        float[] tint = MapDrawer.isoLightTint(mc, mc.theWorld.provider.dimensionId);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        double azimuth = Math.toDegrees(Math.atan2(projection.towardX, projection.towardZ));
        double elevation = Math.toDegrees(Math.atan2(projection.sinE, projection.cosE));
        GL11.glEnable(GL11.GL_COLOR_MATERIAL);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        int dimension = mc.theWorld.provider.dimensionId;
        int factor = ScaledScreen.currentFactor();
        try {
            for (Item item : items) {
                if (map != null) {
                    // In the map's depth: hidden by the blocks in front of it, as the map hides its own blocks.
                    boolean drawn = MapModelRenderer.draw(
                        item.entity,
                        item.sx,
                        item.sy,
                        map.depthAt(item.x, item.y, item.z),
                        (float) map.depthPerPixel(),
                        item.scale,
                        (float) azimuth,
                        (float) elevation,
                        partialTicks,
                        MapModelRenderer.light(mc.theWorld, item.entity, night, tint));
                    if (item.entity == mc.thePlayer) {
                        playerFailed |= !drawn;
                        // Wholly behind the map (in a cave, under a roof): the arrow shows where.
                        playerDrawn = drawn && (clearLine(
                            mc.theWorld,
                            item.x,
                            item.y + item.entity.height - 0.1,
                            item.z,
                            projection,
                            cut) || clearLine(mc.theWorld, item.x, item.y + 0.2, item.z, projection, cut));
                    } else if (!drawn) {
                        BROKEN.add(item.entity.getClass());
                    }
                    continue;
                }
                // Each model only hides itself (its own back parts): the order above does the rest.
                GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
                if (!hideBehindMap(item, projection, pixelsPerBlock, dimension, factor)) {
                    // Wholly behind what the map shows: the player is shown by the arrow, others not at all (a
                    // teammate keeps the name).
                    if (item.entity == mc.thePlayer) {
                        playerDrawn = false;
                    }
                    continue;
                }
                boolean drawn = MapModelRenderer.draw(
                    item.entity,
                    item.sx,
                    item.sy,
                    DEPTH,
                    item.scale,
                    (float) azimuth,
                    (float) elevation,
                    partialTicks,
                    MapModelRenderer.light(mc.theWorld, item.entity, night, tint));
                if (item.entity == mc.thePlayer) {
                    playerDrawn = drawn;
                    playerFailed |= !drawn;
                } else if (!drawn) {
                    BROKEN.add(item.entity.getClass());
                }
            }
        } finally {
            // Back as the inventory screen leaves it.
            RenderHelper.disableStandardItemLighting();
            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
            // The models' depth would hide what the screen draws over them afterwards (menus, tooltips).
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            if (!depthTest) {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
            }
            GL11.glColor4f(1f, 1f, 1f, 1f);
        }
        // Names over the players, on top of all the models.
        for (Item item : items) {
            if (item.name != null && !BROKEN.contains(item.entity.getClass())) {
                drawName(mc, item, projection);
            }
        }
        return playerDrawn;
    }

    /** Teammates' names, in the color the map gives teammates. */
    private static final int TEAMMATE_NAME = 0x9FD4FF;

    /**
     * Other players: teammates (ServerUtilities team) always, like the player, the size of the player at least;
     * others like mobs, only in sight of the map's viewer and close enough, if players are shown. Both named.
     */
    private static void addPlayers(Minecraft mc, MapDrawer.Projection screen, IsoProjection projection, int width,
        int height, float partialTicks, double pixelsPerBlock, List<Item> items, int cut) {
        long now = mc.theWorld.getTotalWorldTime();
        float margin = (float) (Math.max(pixelsPerBlock, PLAYER_MIN_PIXELS_PER_BLOCK) * 3);
        for (Object o : mc.theWorld.playerEntities) {
            if (!(o instanceof EntityPlayer) || o == mc.thePlayer) {
                continue;
            }
            EntityPlayer other = (EntityPlayer) o;
            if (other.isDead || BROKEN.contains(other.getClass())) {
                continue;
            }
            boolean teammate = TeamMates.INSTANCE.isTeammate(other.getUniqueID());
            float scale;
            if (teammate) {
                scale = (float) Math.max(PLAYER_MIN_PIXELS_PER_BLOCK, pixelsPerBlock);
            } else {
                if (!Config.showOtherPlayers || other.isInvisible() || pixelsPerBlock < MOB_MIN_PIXELS_PER_BLOCK) {
                    continue;
                }
                scale = (float) pixelsPerBlock;
            }
            Item item = item(other, screen, projection, partialTicks, scale);
            if (item.sx < -margin || item.sy < -margin || item.sx > width + margin || item.sy > height + margin) {
                continue;
            }
            if (!teammate && !inSight(mc.theWorld, other, projection, now, cut)) {
                continue;
            }
            item.name = other.getCommandSenderName();
            item.nameColor = teammate ? TEAMMATE_NAME : 0xFFFFFF;
            items.add(item);
        }
    }

    /** Whether teammates near enough to be in the client's world are drawn as their model (not as a head). */
    public static boolean drawsPlayers() {
        return !BROKEN.contains(EntityOtherPlayerMP.class);
    }

    /** A player's name over the model's head, small, with a shadow. */
    private static void drawName(Minecraft mc, Item item, IsoProjection projection) {
        // The top of the head on the screen: the model's height turned up by the map's view.
        double top = item.sy - (item.entity.height + 0.25) * projection.cosE * item.scale;
        float textScale = 0.75f;
        int width = mc.fontRenderer.getStringWidth(item.name);
        GL11.glPushMatrix();
        GL11.glTranslated(item.sx, top - 9 * textScale, 0);
        GL11.glScalef(textScale, textScale, 1f);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        mc.fontRenderer.drawStringWithShadow(item.name, -width / 2, 0, item.nameColor);
        GL11.glPopMatrix();
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    private static Item item(EntityLivingBase entity, MapDrawer.Projection screen, IsoProjection projection,
        float partialTicks, float scale) {
        double x = entity.prevPosX + (entity.posX - entity.prevPosX) * partialTicks;
        double y = entity.prevPosY + (entity.posY - entity.prevPosY) * partialTicks - entity.yOffset;
        double z = entity.prevPosZ + (entity.posZ - entity.prevPosZ) * partialTicks;
        double[] at = screen.toScreen(x, y, z);
        // Nearer to the viewer: toward it on the ground, and higher.
        double depth = projection.toward(x, z) * projection.cosE + y * projection.sinE;
        Item item = new Item(entity, at[0], at[1], depth, scale);
        item.x = x;
        item.y = y;
        item.z = z;
        return item;
    }

    /**
     * Fills the depth buffer in front of the model wherever the map shows something solid nearer to the viewer than
     * the model (a wall in front of it, a roof over it), so those parts of the model aren't drawn. The model is taken
     * as an upright cylinder of its width and height: where a line of sight passes through it, the map must be in
     * front of where the line enters it; elsewhere (arms, a big head) in front of its outermost point.
     *
     * @return false if all of the model is hidden (nothing to draw)
     */
    private static boolean hideBehindMap(Item item, IsoProjection projection, double scale, int dimension, int factor) {
        EntityLivingBase entity = item.entity;
        double radius = Math.max(0.2, entity.width / 2), height = Math.max(0.3, entity.height);
        double sin = IsoProjection.SIN, cos = IsoProjection.COS;
        // The screen rectangle the model can cover, in GUI pixels.
        double left = item.sx - (radius * 1.5 + 0.5) * scale, right = item.sx + (radius * 1.5 + 0.5) * scale;
        double top = item.sy - (height * cos + radius * sin + 0.5) * scale;
        double bottom = item.sy + (radius * 1.5 * sin + 0.3) * scale;
        double step = Math.max(1.0 / Math.max(1, factor), Math.sqrt((right - left) * (bottom - top) / HIDING_SAMPLES));
        int columns = Math.max(1, (int) Math.ceil((right - left) / step));
        int rows = Math.max(1, (int) Math.ceil((bottom - top) / step));
        if (hidingGrid.length < columns * rows) {
            hidingGrid = new float[columns * rows];
        }
        float[] grid = hidingGrid;
        double um = projection.u(item.x, item.z), vm = projection.v(item.x, item.y, item.z);
        double tm = projection.toward(item.x, item.z);
        // The plane's point at the middle of the rectangle's first cell, and the cells' size in blocks.
        double u0 = um + (left + step / 2 - item.sx) / scale, v0 = vm + (top + step / 2 - item.sy) / scale;
        double blockStep = step / scale;
        if (!IsoMap.INSTANCE
            .solidToward(dimension, projection.rotation, scale, factor, u0, v0, blockStep, columns, rows, grid)) {
            return true;
        }
        int body = 0, bodySeen = 0;
        boolean anyHidden = false;
        boolean[] hidden = new boolean[columns * rows];
        for (int j = 0; j < rows; j++) {
            double v = v0 + j * blockStep;
            // Toward the viewer of this line of sight at the model's feet and at its top.
            double feet = (v + item.y * cos) / sin, head = (v + (item.y + height) * cos) / sin;
            for (int i = 0; i < columns; i++) {
                double du = u0 + i * blockStep - um;
                double front = tm + radius;
                boolean through = false;
                if (Math.abs(du) < radius) {
                    double half = Math.sqrt(radius * radius - du * du);
                    if (head >= tm - half && feet <= tm + half) {
                        through = true;
                        front = Math.min(tm + half, head);
                    }
                }
                float solid = grid[j * columns + i];
                boolean behind = !Float.isNaN(solid) && solid > front + HIDING_MARGIN;
                hidden[j * columns + i] = behind;
                anyHidden |= behind;
                if (through) {
                    body++;
                    if (!behind) {
                        bodySeen++;
                    }
                }
            }
        }
        if (body > 0 && bodySeen == 0) {
            return false;
        }
        if (!anyHidden) {
            return true;
        }
        // Only depth: the map stays as drawn, the model's parts behind these cells fail the depth test.
        // Model renderers leave back faces culled; these cells must not be.
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glColorMask(false, false, false, false);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDepthMask(true);
        GL11.glBegin(GL11.GL_QUADS);
        for (int j = 0; j < rows; j++) {
            double y0 = top + j * step, y1 = y0 + step;
            int i = 0;
            while (i < columns) {
                if (!hidden[j * columns + i]) {
                    i++;
                    continue;
                }
                int start = i;
                while (i < columns && hidden[j * columns + i]) {
                    i++;
                }
                double x0 = left + start * step, x1 = left + i * step;
                GL11.glVertex3d(x0, y0, HIDING_DEPTH);
                GL11.glVertex3d(x0, y1, HIDING_DEPTH);
                GL11.glVertex3d(x1, y1, HIDING_DEPTH);
                GL11.glVertex3d(x1, y0, HIDING_DEPTH);
            }
        }
        GL11.glEnd();
        GL11.glColorMask(true, true, true, true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        if (cull) {
            GL11.glEnable(GL11.GL_CULL_FACE);
        }
        return true;
    }

    /** Whether the map's viewer sees the mob (checked again every few ticks). */
    private static boolean inSight(World world, EntityLivingBase mob, IsoProjection projection, long now, int cut) {
        long[] known = SIGHT.get(mob);
        if (known != null && now - known[0] < SIGHT_TICKS && now >= known[0]) {
            return known[1] != 0;
        }
        boolean seen = clearLine(world, mob.posX, mob.boundingBox.maxY - 0.1, mob.posZ, projection, cut)
            || clearLine(world, mob.posX, mob.boundingBox.minY + 0.2, mob.posZ, projection, cut);
        SIGHT.put(mob, new long[] { now, seen ? 1 : 0 });
        return seen;
    }

    /**
     * Whether nothing the map draws as solid is between the point and the viewer: walks the blocks along the line
     * toward the viewer (up at 30 degrees), as a ray from the map's camera would come.
     */
    private static boolean clearLine(World world, double x, double y, double z, IsoProjection projection, int cut) {
        double dx = projection.towardX * projection.cosE, dy = projection.sinE;
        double dz = projection.towardZ * projection.cosE;
        int bx = MathHelper.floor_double(x), by = MathHelper.floor_double(y), bz = MathHelper.floor_double(z);
        int stepX = dx > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        // Distance along the line to the next block border on each axis, and between borders.
        double tx = Math.abs(dx) < 1e-9 ? Double.MAX_VALUE : ((dx > 0 ? bx + 1 - x : x - bx) / Math.abs(dx));
        double ty = (by + 1 - y) / dy;
        double tz = Math.abs(dz) < 1e-9 ? Double.MAX_VALUE : ((dz > 0 ? bz + 1 - z : z - bz) / Math.abs(dz));
        double sx = Math.abs(dx) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(dx), sy = 1 / dy;
        double sz = Math.abs(dz) < 1e-9 ? Double.MAX_VALUE : 1 / Math.abs(dz);
        // The mob's own block is not looked at: it may stand in grass or a door.
        while (true) {
            double t = Math.min(tx, Math.min(ty, tz));
            if (t > SIGHT_DISTANCE) {
                return true;
            }
            if (t == tx) {
                bx += stepX;
                tx += sx;
            } else if (t == ty) {
                by++;
                ty += sy;
            } else {
                bz += stepZ;
                tz += sz;
            }
            if (by > 255 || by >= cut) {
                // Above the cut nothing is drawn.
                return true;
            }
            if (by >= 0 && blocksSight(world.getBlock(bx, by, bz))) {
                return false;
            }
        }
    }

    /** Blocks that hide what is behind them on the map: solid ones and leaves (not glass, water or plants). */
    private static boolean blocksSight(Block block) {
        Material material = block.getMaterial();
        if (material == Material.air || material.isLiquid()) {
            return false;
        }
        return block.isOpaqueCube() || material == Material.leaves;
    }
}
