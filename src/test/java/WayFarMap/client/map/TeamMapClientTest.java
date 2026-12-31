package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class TeamMapClientTest {

    @Test
    void surfaceAndAllCaveLayersHaveDistinctUploadKeysAcrossNeighbouringChunks() {
        Set<Long> keys = new HashSet<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                for (int layer = -1; layer <= 15; layer++) {
                    assertTrue(keys.add(TeamMapClient.uploadKey(x, z, layer)));
                }
            }
        }
    }
}
