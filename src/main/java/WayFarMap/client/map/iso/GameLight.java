package WayFarMap.client.map.iso;

import net.minecraft.client.Minecraft;

/** Brightness of light levels as the game's lightmap has it, for the 3D map. */
final class GameLight {

    private GameLight() {}

    /** The game's brightness of one light level (its world's table, without ambient light). */
    static float levelBrightness(int level) {
        float f = 1f - level / 15f;
        return (1f - f) / (f * 3f + 1f);
    }

    /**
     * Brightness of a place by day as the game's lightmap has it (EntityRenderer.updateLightmap): the sky's and the
     * block light's (half again as strong, its green, between the warm red and blue) added, lifted a little, raised by
     * the player's brightness setting ({@code gamma}: 0 moody, 1 bright), lifted again. So shade under an overhang
     * and in a cave is as dark on the map as in the game.
     */
    static float of(int sky, int block, float gamma) {
        float torch = levelBrightness(block) * 1.5f;
        float v = Math.min(1f, levelBrightness(sky) + torch * ((torch * 0.6f + 0.4f) * 0.6f + 0.4f));
        v = v * 0.96f + 0.03f;
        float dark = 1f - v;
        v = v * (1f - gamma) + (1f - dark * dark * dark * dark) * gamma;
        return Math.max(0f, Math.min(1f, v * 0.96f + 0.03f));
    }

    /** The player's brightness setting (0 moody ... 1 bright). */
    static float gamma() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc == null || mc.gameSettings == null ? 0f : mc.gameSettings.gammaSetting;
    }
}
