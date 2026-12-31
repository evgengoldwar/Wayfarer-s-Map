package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class BackgroundCaveScanTest {

    private final AtomicLong now = new AtomicLong();
    private final BackgroundCaveScan scan = new BackgroundCaveScan(now::get);
    private final List<String> mapped = new ArrayList<>();

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private BackgroundCaveScan.Result record(int x, int z, int layer) {
        mapped.add(x + "/" + z + "/" + layer);
        return BackgroundCaveScan.Result.MAPPED;
    }

    @Test
    void ignoresOffersUntilEnabledAndForgetsAllWorkOnReset() {
        scan.offer(0);
        assertEquals(0, scan.size());
        scan.start(16, Collections.singleton(0L), 0, 0, 12);
        scan.tick(2, this::record);
        assertEquals(2, mapped.size());
        scan.reset();
        scan.tick(16, this::record);
        assertFalse(scan.enabled());
        assertEquals(0, scan.size());
        assertEquals(2, mapped.size());
        scan.start(16, Collections.singleton(0L), 0, 0, 1);
        scan.tick(1, this::record);
        assertEquals("0/0/0", mapped.get(2));
    }

    @Test
    void allHeightsAreVisitedOnceEvenAboveTheTerrain() {
        assertEquals(1, MapManager.caveLayersForHeight(0));
        assertEquals(8, MapManager.caveLayersForHeight(128));
        assertEquals(9, MapManager.caveLayersForHeight(129));
        assertEquals(16, MapManager.caveLayersForHeight(512));
        scan.start(MapManager.caveLayersForHeight(256), Collections.emptyList(), 0, 0, 8);
        for (int i = 0; i < 10; i++) scan.offer(key(-2, -3));
        for (int i = 0; i < 4; i++) {
            scan.tick(64, this::record);
            assertEquals((i + 1) * 4, mapped.size());
        }
        for (int i = 0; i < 16; i++) assertEquals("-2/-3/" + i, mapped.get(i));
        assertEquals(0, scan.size());
    }

    @Test
    void aSlowLayerStopsThisTickAndResumesAtTheNextHeight() {
        scan.start(3, Collections.singleton(0L), 0, 0, 1);
        scan.tick(4, (x, z, layer) -> {
            now.addAndGet(1_100_000);
            return record(x, z, layer);
        });
        assertEquals(Collections.singletonList("0/0/0"), mapped);
        scan.tick(4, this::record);
        assertEquals(Arrays.asList("0/0/0", "0/0/1", "0/0/2"), mapped);
    }

    @Test
    void lateEnableStartsAtThePlayerAndDropsUnloadedOrOutOfRangeChunks() {
        scan.start(1, Arrays.asList(key(-3, 0), key(5, 0), key(-1, 0), key(-2, 0)), -1, 0, 2);
        assertEquals(3, scan.size());
        scan.tick(4, (x, z, layer) -> x == -2 ? BackgroundCaveScan.Result.UNLOADED : record(x, z, layer));
        assertEquals(Arrays.asList("-1/0/0", "-3/0/0"), mapped);
        assertEquals(0, scan.size());
    }

    @Test
    void aPendingReadYieldsAndDoesNotAdvanceTheLayerOrSpin() {
        scan.start(2, Arrays.asList(0L, 1L), 0, 0, 2);
        scan.tick(4, (x, z, layer) -> z == 0 ? BackgroundCaveScan.Result.DEFERRED : record(x, z, layer));
        assertEquals(Arrays.asList("0/1/0", "0/1/1"), mapped);
        assertEquals(1, scan.size());
        scan.tick(4, this::record);
        assertEquals("0/0/0", mapped.get(2));
        assertEquals(0, scan.size());
    }

    @Test
    void continuousBlockChangesCoalesceWithoutStarvingOtherChunks() {
        scan.start(2, Arrays.asList(0L, 1L), 0, 0, 1);
        scan.tick(1, this::record);
        for (int i = 0; i < 100; i++) scan.offer(0);
        scan.tick(4, this::record);
        assertEquals(Arrays.asList("0/0/0", "0/0/1", "0/1/0", "0/1/1"), mapped);
        scan.tick(4, this::record);
        assertEquals(6, mapped.size());
        assertEquals(0, scan.size());
    }

    @Test
    void forgettingARegionOrReloadingAChunkDropsItsPendingPass() {
        scan.start(16, Collections.emptyList(), 0, 0, 4);
        scan.offer(key(-32, -1));
        scan.offer(key(-1, -32));
        scan.offer(key(0, -32));
        scan.offer(key(-33, -32));
        scan.forgetRegion(-1, -1);
        scan.forget(0, -32);
        scan.tick(1, this::record);
        assertEquals(Collections.singletonList("-33/-32/0"), mapped);
        scan.forget(-33, -32);
        scan.tick(4, this::record);
        assertTrue(scan.enabled());
        assertEquals(0, scan.size());
    }

    @Test
    void coldLayerFilesDoNotSendThePlayersChunkBehindTheWholeViewDistance() {
        scan.start(16, Collections.singleton(0L), 0, 0, 12);
        for (int i = 1; i < 625; i++) scan.offer(i);
        boolean[] ready = new boolean[16];
        for (int tick = 0; tick < 32; tick++) {
            scan.tick(4, (x, z, layer) -> {
                if (!ready[layer]) {
                    ready[layer] = true;
                    return BackgroundCaveScan.Result.DEFERRED;
                }
                return record(x, z, layer);
            });
        }
        assertTrue(mapped.contains("0/0/15"));
        assertTrue(scan.size() > 600);
    }

    @Test
    void persistentIoDelaysCannotStarveTheRestOfTheQueue() {
        scan.start(1, Collections.emptyList(), 0, 0, 2);
        for (int i = 0; i < 5; i++) scan.offer(i);
        for (int tick = 0; tick < 5; tick++) {
            scan.tick(4, (x, z, layer) -> z < 4 ? BackgroundCaveScan.Result.DEFERRED : record(x, z, layer));
        }
        assertEquals(Collections.singletonList("0/4/0"), mapped);
        assertEquals(4, scan.size());
    }
}
