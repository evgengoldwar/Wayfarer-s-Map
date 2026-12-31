package WayFarMap.client;

import java.nio.FloatBuffer;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderLivingEvent;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import WayFarMap.WayFarMap;
import WayFarMap.client.integration.Mods;
import WayFarMap.client.map.iso.TessGuard;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/** The game's model renderer in a map camera. No dependency on either map's tiles or projection. */
public final class MapModelRenderer {

    private MapModelRenderer() {}

    /** While the map draws the models: the game's own name tags over players are left out (the map names them). */
    private static boolean drawingModels;
    private static final FloatBuffer MODELVIEW = BufferUtils.createFloatBuffer(16);

    /**
     * Leaves out the game's name tag over the players the map draws: the map writes their name itself (a teammate's
     * in the team color), and both showed one over the other. Registered on the Forge bus.
     */
    public static final class NameTags {

        @SubscribeEvent
        public void onSpecials(RenderLivingEvent.Specials.Pre event) {
            if (drawingModels && event.entity instanceof EntityPlayer && event.isCancelable()) {
                event.setCanceled(true);
            }
        }
    }

    /** Draws one model standing with its feet on its screen point; false if its renderer failed. */
    static boolean draw(EntityLivingBase entity, double x, double y, double depth, float scale, float azimuth,
        float elevation, float partialTicks, float[] light) {
        return draw(entity, x, y, depth, 1f, scale, azimuth, elevation, partialTicks, light);
    }

    /**
     * As above, the model's depth squeezed by {@code depthScale}: in the map's own depth units, so the map hides it
     * where blocks are in front of it.
     */
    static boolean draw(EntityLivingBase entity, double x, double y, double depth, float depthScale, float scale,
        float azimuth, float elevation, float partialTicks, float[] light) {
        RenderManager manager = RenderManager.instance;
        float viewY = manager.playerViewY, viewX = manager.playerViewX;
        boolean squeezed = false;
        int[] stacks = null;
        GL11.glPushMatrix();
        try {
            drawingModels = true;
            manager.playerViewY = 180 - azimuth;
            manager.playerViewX = elevation;
            GL11.glTranslated(x, y, depth);
            if (depthScale != 1f) {
                // Squeezed in the projection, around the model's feet: the light (worked out before projecting)
                // stays as it is.
                MODELVIEW.clear();
                GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
                float feet = MODELVIEW.get(14);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPushMatrix();
                GL11.glTranslatef(0f, 0f, feet);
                GL11.glScalef(1f, 1f, depthScale);
                GL11.glTranslatef(0f, 0f, -feet);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                squeezed = true;
            }
            GL11.glScalef(scale, -scale, scale);
            GL11.glRotatef(elevation, 1f, 0f, 0f);
            GL11.glRotatef(-azimuth, 0f, 1f, 0f);
            // Lit from above, fixed in the world like the map's light; never by the light where the mob really is.
            fullBright();
            RenderHelper.enableStandardItemLighting();
            dimLights(light);
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            // The game draws the player that far below its position.
            GL11.glTranslatef(0f, entity.yOffset, 0f);
            float yaw = entity.prevRotationYaw + (entity.rotationYaw - entity.prevRotationYaw) * partialTicks;
            stacks = TessGuard.stacks();
            RenderManager.instance.renderEntityWithPosYaw(entity, 0, 0, 0, yaw, partialTicks);
            return true;
        } catch (Throwable t) {
            if (stacks != null) {
                Mods.finishTessellator();
                TessGuard.restore(
                    stacks,
                    entity.getClass()
                        .getName());
            }
            WayFarMap.LOG.warn(
                "Could not draw " + entity.getClass()
                    .getName() + " on the 3D map; it is left out",
                t);
            return false;
        } finally {
            drawingModels = false;
            manager.playerViewY = viewY;
            manager.playerViewX = viewX;
            if (squeezed) {
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
            }
            GL11.glPopMatrix();
        }
    }

    /**
     * Turns off the game's light map (the light of blocks and sky at a place) for the next model. Left on by the
     * world's drawing or by renderers that light parts themselves (spider and enderman eyes, which also leave the
     * previous
     * mob's darkness set), it drew a mob standing in the shade or at night all black.
     */
    private static void fullBright() {
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240f, 240f);
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    /** Warm light of torches and lamps, as on the 3D map at night. */
    private static final float[] WARM = { 1.05f, 0.88f, 0.62f };
    /** The game's own light of the inventory models (RenderHelper): of each lamp, and all around. */
    private static final float LAMP = 0.6f, AMBIENT = 0.4f;
    private static final FloatBuffer LIGHT_BUFFER = BufferUtils.createFloatBuffer(4);

    /**
     * Light of a model as the 3D map lights the place: full by day; by night the map's moonlight tint, warmed by the
     * torches and lamps lighting the block the mob stands in.
     */
    static float[] light(World world, EntityLivingBase entity, float night, float[] tint) {
        if (night <= 0.01f) {
            return new float[] { 1f, 1f, 1f };
        }
        int x = MathHelper.floor_double(entity.posX), z = MathHelper.floor_double(entity.posZ);
        int y = Math.max(0, Math.min(255, MathHelper.floor_double(entity.boundingBox.minY + 0.5)));
        int level = Math.max(0, Math.min(15, world.getSavedLightValue(EnumSkyBlock.Block, x, y, z)));
        float lamps = world.provider.lightBrightnessTable[level];
        float[] light = new float[3];
        for (int i = 0; i < 3; i++) {
            light[i] = Math.min(1f, tint[i] + night * WARM[i] * lamps * 0.8f);
        }
        return light;
    }

    /** Scales the game's model lights (set up by RenderHelper just before) by the light of the place. */
    private static void dimLights(float[] light) {
        if (light[0] >= 1f && light[1] >= 1f && light[2] >= 1f) {
            return;
        }
        lightColor(LAMP, light);
        GL11.glLight(GL11.GL_LIGHT0, GL11.GL_DIFFUSE, LIGHT_BUFFER);
        lightColor(LAMP, light);
        GL11.glLight(GL11.GL_LIGHT1, GL11.GL_DIFFUSE, LIGHT_BUFFER);
        lightColor(AMBIENT, light);
        GL11.glLightModel(GL11.GL_LIGHT_MODEL_AMBIENT, LIGHT_BUFFER);
    }

    private static void lightColor(float strength, float[] light) {
        LIGHT_BUFFER.clear();
        LIGHT_BUFFER.put(strength * light[0])
            .put(strength * light[1])
            .put(strength * light[2])
            .put(1f);
        LIGHT_BUFFER.flip();
    }
}
