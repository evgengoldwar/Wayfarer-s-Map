package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.world.chunk.Chunk;

import org.junit.jupiter.api.Test;

import WayFarMap.client.map.MapRegion;
import WayFarMap.client.map.iso.FreeView;

class NatureSceneTest {

    public static final class ExtendedChunk extends Chunk {

        private final short[] biomes = new short[256];

        ExtendedChunk() {
            super(null, 0, 0);
        }

        public short[] getBiomeShortArray() {
            return biomes;
        }

        @Override
        public byte[] getBiomeArray() {
            throw new UnsupportedOperationException("EndlessIDs forbids the vanilla biome array");
        }
    }

    @Test
    void extendedBiomeStorageNeverTouchesTheVanillaArray() throws ReflectiveOperationException {
        ExtendedChunk chunk = new ExtendedChunk();
        AllBlocksTest.setNatureBiome(chunk, 1300);
        for (short id : chunk.biomes) assertEquals(1300, id);
    }

    @Test
    void ordinaryChunksUseUnsignedBytesAndRejectOutOfRangeBiomes() throws ReflectiveOperationException {
        Chunk chunk = new Chunk(null, 0, 0);
        AllBlocksTest.setNatureBiome(chunk, 240);
        assertThrows(IllegalArgumentException.class, () -> AllBlocksTest.setNatureBiome(chunk, 1300));
        for (byte id : chunk.getBiomeArray()) assertEquals(240, id & 255);
    }

    @Test
    void islandCrossesFourRegionsAndHasDayAndNightShotsOfBothCaves() {
        int centerX = AllBlocksTest.NX + AllBlocksTest.NATURE / 2;
        int centerZ = AllBlocksTest.NZ + AllBlocksTest.NATURE / 2;
        assertEquals(0, centerX % MapRegion.SIZE);
        assertEquals(0, centerZ % MapRegion.SIZE);
        assertEquals(0, AllBlocksTest.NX % 16);
        assertEquals(0, AllBlocksTest.NZ % 16);
        Set<String> names = new HashSet<>();
        int game = 0;
        for (AllBlocksTest.Shot shot : AllBlocksTest.natureShots()) {
            assertEquals("nature", shot.area());
            assertTrue(names.add(shot.name));
            assertEquals(shot.name.endsWith("-night"), shot.night);
            if (shot.cut == FreeView.NO_CUT && shot.scale >= 4) game++;
            if (shot.name.startsWith("nature-rooms")) assertEquals(57, shot.cut);
            if (shot.name.startsWith("nature-region")) {
                assertEquals(centerX, shot.x);
                assertEquals(centerZ, shot.z);
            }
        }
        assertTrue(names.contains("nature-region-biomes-yaw225"));
        assertTrue(names.contains("nature-rooms-cut57"));
        assertTrue(names.contains("nature-rooms-cut57-night"));
        assertTrue(names.contains("nature-cave-cut69-yaw45"));
        assertTrue(names.contains("nature-cave-cut69-night"));
        assertEquals(16, names.size());
        assertEquals(12, game);
    }
}
