package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.File;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RegionLightTest {

    @Test
    void lightAloneInvalidatesReducedTileWithoutChangingRebuildInterval(@TempDir File directory) {
        MapDimension dimension = new MapDimension(0, directory, null);
        MapRegion region = dimension.getRegion(-1, 0, true);
        region.setPixel(1, 2, 0xFF123456, 51);
        LodTile tile = dimension.requestLod(-1, 0);
        for (int light : new int[] { 14, 0, 15 | MapRegion.TOPO_KNOWN | MapRegion.TOPO_LAVA, 0 }) {
            region.setLight(1, 2, light);
            int revision = region.getChanges();
            region.setLight(1, 2, light);
            assertEquals(revision, region.getChanges());
            tile.builtAt = System.currentTimeMillis() - 2000;
            assertSame(tile, dimension.requestLod(-1, 0));
            assertEquals(light, tile.getLight(0, 0));
            assertEquals((light & 15) != 0, tile.hasLight());
            assertEquals(0xFF123456, tile.getPixel(0, 0));
            assertEquals(51, tile.getExtra(0, 0));
        }
    }

    @Test
    void heightColorAndCombinedChanges(@TempDir File directory) {
        MapDimension dimension = new MapDimension(1, directory, null);
        MapRegion region = dimension.getRegion(0, 0, true);
        LodTile tile = dimension.requestLod(0, 0);
        for (int[] pixel : new int[][] { { 1, 5, 0 }, { 1, 8, 0 }, { 2, 8, 0 }, { 3, 9, 14 } }) {
            region.setPixel(511, 511, 0xFF000000 | pixel[0], pixel[1]);
            region.setLight(511, 511, pixel[2]);
            tile.builtAt = 0;
            assertSame(tile, dimension.requestLod(0, 0));
            assertEquals(0xFF000000 | pixel[0], tile.getPixel(127, 127));
            assertEquals(pixel[1], tile.getExtra(127, 127));
            assertEquals(pixel[2], tile.getLight(127, 127));
        }
    }
}
