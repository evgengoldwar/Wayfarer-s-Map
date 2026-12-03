package WayFarMap.share;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.Loader;

/**
 * GregTech's pollution of a chunk, on the server: {@code Pollution.getPollution(World, int, int)} (GTNH),
 * {@code getPollution(ChunkCoordIntPair, int)} or {@code getPollution(Chunk)}, whichever this GregTech has, in
 * {@code gregtech.common.pollution} or {@code gregtech.common} (older versions). Reached by reflection, so a
 * GregTech without them, or with pollution turned off in its config, simply has no pollution layer.
 */
final class GtPollution {

    private static final String[] CLASSES = { "gregtech.common.pollution.Pollution", "gregtech.common.GTPollution",
        "gregtech.common.GT_Pollution" };

    private static Boolean available;
    private static Method byWorld, byCoords, byChunk;
    private static boolean failed;

    private GtPollution() {}

    /** Whether GregTech is there, keeps pollution and is turned on. */
    static boolean isAvailable() {
        if (available == null) {
            available = Loader.isModLoaded("gregtech") && find() && enabled();
            if (available) {
                WayFarMap.LOG.info("GregTech pollution found: the pollution map layer is offered to players");
            }
        }
        return available && !failed;
    }

    private static boolean find() {
        for (String name : CLASSES) {
            try {
                Class<?> pollution = Class.forName(name);
                try {
                    byWorld = pollution.getMethod("getPollution", World.class, int.class, int.class);
                } catch (NoSuchMethodException e) {
                    byWorld = null;
                }
                try {
                    byCoords = pollution.getMethod("getPollution", ChunkCoordIntPair.class, int.class);
                } catch (NoSuchMethodException e) {
                    byCoords = null;
                }
                try {
                    byChunk = pollution.getMethod("getPollution", Chunk.class);
                } catch (NoSuchMethodException e) {
                    byChunk = null;
                }
                if (byWorld != null || byCoords != null || byChunk != null) {
                    return true;
                }
            } catch (Throwable t) {
                // Not this GregTech's name for it.
            }
        }
        return false;
    }

    /**
     * GregTech's config switch for pollution ({@code GTMod.proxy.mPollution} in GTNH, {@code gregtechproxy} in older
     * versions); on if it can't be read.
     */
    private static boolean enabled() {
        for (String mod : new String[] { "gregtech.GTMod", "gregtech.GT_Mod" }) {
            for (String holder : new String[] { "proxy", "gregtechproxy" }) {
                try {
                    Object proxy = Class.forName(mod)
                        .getField(holder)
                        .get(null);
                    Field flag = proxy.getClass()
                        .getField("mPollution");
                    return flag.getBoolean(proxy);
                } catch (Throwable t) {
                    // Not this one.
                }
            }
        }
        return true;
    }

    /** The chunk's pollution if it is loaded, -1 if it isn't (it is never loaded here). */
    static int get(WorldServer world, int chunkX, int chunkZ) {
        if (!world.getChunkProvider()
            .chunkExists(chunkX, chunkZ)) {
            return -1;
        }
        try {
            Object value = byWorld != null ? byWorld.invoke(null, world, chunkX, chunkZ)
                : byCoords != null
                    ? byCoords.invoke(null, new ChunkCoordIntPair(chunkX, chunkZ), world.provider.dimensionId)
                    : byChunk.invoke(null, world.getChunkFromChunkCoords(chunkX, chunkZ));
            return value instanceof Number ? Math.max(0, ((Number) value).intValue()) : 0;
        } catch (Throwable t) {
            failed = true;
            WayFarMap.LOG.error("Could not read GregTech pollution; the pollution layer is off until restart", t);
            return -1;
        }
    }
}
