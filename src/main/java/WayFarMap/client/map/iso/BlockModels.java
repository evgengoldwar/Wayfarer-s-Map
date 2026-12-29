package WayFarMap.client.map.iso;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * The 3D models of the blocks whose look the map can't work out from its recorded blocks alone: those drawn from their
 * tile entity's data (Carpenter's Blocks, ArchitectureCraft shapes, LittleTiles, pipes and cables), which the map
 * doesn't have once the chunk is gone. While the chunk is loaded, each such block is drawn by the game's own block
 * renderer, with the real world and tile entity, and the quads it makes are kept with the chunk: the 3D map draws them
 * at any angle, cut or not, exactly as the game drew them.
 * <p>
 * Kept per quad ({@link #QUAD} ints): the sprite (index into the chunk's sprite names) and render pass, then per corner
 * x and y, z and u, v and light (see {@link ModelQuads}), the color (ARGB). Positions are in 1/256 of a block from the
 * block's corner, texture coordinates relative to the sprite (so a changed texture atlas doesn't matter).
 */
public final class BlockModels {

    private BlockModels() {}

    /** Ints per quad: the sprite and pass, then 4 corners of 4 ints. */
    static final int QUAD = 17;

    /** Time for making models per chunk copy, at most: the rest is made at the next copies. */
    static final long BUDGET_NANOS = 6_000_000L;
    /** Made and shared at the last copy that made any, for the log. */
    static int lastMade, lastShared, lastLeft;
    static String lastTimes = "";

    static final boolean DEBUG = Boolean.getBoolean("wayfarmap.debugModels");
    private static volatile ModelCache cache = new ModelCache();

    public static void clear() {
        cache.clear();
        cache = new ModelCache();
    }

    static void unloadingOverlays(boolean on) {
        cache.unloadingOverlays(on);
    }

    static void overlayChanged(World world, int x, int y, int z) {
        cache.overlayChanged(world, x, y, z);
    }

    static void capture(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        cache.capture(world, chunk, blocks, until);
    }

    static void advance(World world, Chunk chunk, ChunkBlocks blocks, long until) {
        cache.advance(world, chunk, blocks, until);
    }

    static void seed(int chunkX, int chunkZ, ChunkBlocks stored) {
        cache.seed(chunkX, chunkZ, stored);
    }

    static boolean pending(int chunkX, int chunkZ) {
        return cache.pending(chunkX, chunkZ);
    }

    static boolean onlyWaiting(int chunkX, int chunkZ) {
        return cache.onlyWaiting(chunkX, chunkZ);
    }
}
