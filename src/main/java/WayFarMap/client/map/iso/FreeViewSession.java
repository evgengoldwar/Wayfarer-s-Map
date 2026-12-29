package WayFarMap.client.map.iso;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.block.Block;

import WayFarMap.client.map.iso.FreeView.Build;
import WayFarMap.client.map.iso.FreeView.Near;
import WayFarMap.client.map.iso.FreeView.Tile;
import WayFarMap.client.map.iso.FreeView.TileMeta;

/** One dimension's render state. Replaced as a unit after a dimension, world or resource change. */
final class FreeViewSession {

    /** Chunks put off as the regions in memory are older than the store: since when. */
    final ConcurrentHashMap<Long, Long> staleSince = new ConcurrentHashMap<>();
    FreeLod.Result compilingTile;
    Build tileBuild;
    /** Drawings being handed to the card, part by part, oldest first. */
    final ArrayDeque<Object[]> compiling = new ArrayDeque<>();
    final Map<Long, Near> nears = new HashMap<>();
    long nearBytes;
    @SuppressWarnings("unchecked")
    final Map<Long, Tile>[] tiles = new Map[FreeLod.LEVELS + 1];
    @SuppressWarnings("unchecked")
    final Map<Long, TileMeta>[] metas = new Map[FreeLod.LEVELS + 1];
    long tileBytes;
    /** Reads, unpacks and builds for the dimension shown; null until shown. */
    FreePipeline pipeline;
    /** Chunks drawn block by block waiting for their blocks the game draws (render thread). */
    final ArrayDeque<Near> specialsQueue = new ArrayDeque<>();

    final int dimension;
    final BlockStore store;
    /** The recorded world as the render thread reads it (picking, the game's renderers). */
    FreeAccess access;
    /** Blocks whose renderer failed with the map's world: drawn as plain boxes from then on. */
    final Set<Block> broken = new HashSet<>();

    FreeViewSession(int dimension, BlockStore store) {
        this.dimension = dimension;
        this.store = store;
        for (int level = 1; level <= FreeLod.LEVELS; level++) {
            tiles[level] = new HashMap<>();
            metas[level] = new HashMap<>();
        }
    }
}
