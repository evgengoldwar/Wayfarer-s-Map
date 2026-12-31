package WayFarMap.client.map.iso;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.client.Minecraft;

import WayFarMap.client.map.export.TilePyramid;

/**
 * The whole 3D map of a dimension as tiles for {@link TilePyramid}: everything the block files know, seen from one
 * side, drawn at one level of detail (up to 64 pixels per block, like the closest zoom in game). Drawn by the 3D map
 * itself ({@link FreeShots}), so a picture looks as the map does on the screen.
 */
public final class IsoExport implements TilePyramid.Source {

    /** Pixels per side of an exported tile. */
    private static final int SIZE = 256;
    /** The least detailed level offered: 2 pixels per block. */
    public static final int MAX_LEVEL = 5;
    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.wfb");

    private final IsoMap.Dimension dimension;
    private final IsoProjection projection;
    private final double pixelsPerBlock;
    /** Blocks of the projection plane per tile side. */
    private final double tileBlocks;
    private final FreeShots.Look look;

    private IsoExport(IsoMap.Dimension dimension, int rotation, int level, boolean night) {
        this.dimension = dimension;
        this.projection = IsoProjection.of(rotation);
        this.pixelsPerBlock = IsoProjection.pixelsPerBlock(level);
        this.tileBlocks = SIZE / pixelsPerBlock;
        this.look = new FreeShots.Look(
            Minecraft.getMinecraft().theWorld,
            dimension.id,
            projection,
            pixelsPerBlock,
            SIZE,
            night);
    }

    /**
     * The 3D map of the dimension, or null outside of a world (render thread).
     *
     * @param level 0 (64 pixels per block) to {@link #MAX_LEVEL} (2 pixels per block)
     * @param night the map at night (moonlight and lit torches) instead of by day
     */
    public static IsoExport of(int dimensionId, int rotation, int level, boolean night) {
        IsoMap.Dimension dimension = IsoMap.INSTANCE.dimension(dimensionId);
        if (dimension == null) {
            return null;
        }
        int clamped = Math.max(0, Math.min(MAX_LEVEL, level));
        return new IsoExport(dimension, rotation, clamped, night);
    }

    /** Pixels per block of the finest tiles. */
    public double pixelsPerBlock() {
        return pixelsPerBlock;
    }

    @Override
    public void begin(TilePyramid.Progress progress) {
        dimension.checkExport();
        FreeShots.begin(look, progress);
    }

    @Override
    public void end() {
        FreeShots.end(look);
    }

    @Override
    public int tileSize() {
        return SIZE;
    }

    @Override
    public int threads() {
        // They only ask: the tiles are drawn a block at a time on the render thread. Two keep the next block asked
        // for while one is drawn.
        return 2;
    }

    /**
     * Whether the 3D map has blocks saved (whether or not it records now): without them there is nothing to draw.
     * Only looks for the files, so it is quick.
     */
    public boolean hasBlocks() {
        Set<Long> regions = new HashSet<>();
        addRegions(new File(dimension.directory, "blocks"), regions);
        return !regions.isEmpty();
    }

    /** Tiles over every chunk with blocks, from the bottom of the world to its highest block. */
    @Override
    public Set<Long> tiles() {
        Set<Long> regions = new HashSet<>();
        addRegions(new File(dimension.directory, "blocks"), regions);
        Set<Long> tiles = new HashSet<>();
        for (long region : regions) {
            if (FreeShots.cancelled(look)) {
                throw new CancellationException();
            }
            int rx = (int) (region >> 32), rz = (int) region;
            if (!dimension.store.headerKnown(rx, rz)) {
                dimension.store.loadHeader(rx, rz);
                if (!dimension.store.headerKnown(rx, rz)) {
                    // An unavailable file should cost one read, not one for every chunk in the region.
                    FreeShots.incomplete(look);
                    continue;
                }
            }
            for (int cz = rz * 32; cz < rz * 32 + 32; cz++) {
                if (Thread.currentThread()
                    .isInterrupted()) {
                    throw new CancellationException();
                }
                for (int cx = rx * 32; cx < rx * 32 + 32; cx++) {
                    int top = dimension.store.top(cx, cz);
                    if (top < 0) {
                        continue;
                    }
                    double x0 = cx * 16.0, z0 = cz * 16.0;
                    double[] box = projection.projectBox(x0, 0, z0, x0 + 16, top + 1, z0 + 16);
                    int tu0 = (int) Math.floor(box[0] / tileBlocks), tv0 = (int) Math.floor(box[1] / tileBlocks);
                    int tu1 = (int) Math.floor(box[2] / tileBlocks), tv1 = (int) Math.floor(box[3] / tileBlocks);
                    for (int tv = tv0; tv <= tv1; tv++) {
                        for (int tu = tu0; tu <= tu1; tu++) {
                            tiles.add(TilePyramid.key(tu, tv));
                        }
                    }
                }
            }
        }
        return tiles;
    }

    private static void addRegions(File directory, Set<Long> regions) {
        String[] names = directory.list();
        if (names == null) {
            return;
        }
        for (String name : names) {
            Matcher m = REGION.matcher(name);
            if (m.matches()) {
                regions.add(TilePyramid.key(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
            }
        }
    }

    @Override
    public int[] render(int tu, int tv) throws java.io.IOException {
        return FreeShots.tile(look, tu, tv);
    }
}
