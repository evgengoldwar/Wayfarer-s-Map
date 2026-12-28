package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BiomePaletteTest {

    @Test
    void openMapsRefetchThePaletteWhenAFolderIsReused(@TempDir Path folder) {
        MapDimension existing = new MapDimension(0, folder.toFile(), null);
        BiomePalette previous = existing.biomePalette();
        assertSame(previous, BiomePalette.of(folder.toFile()));
        BiomePalette.clear();
        MapDimension reopened = new MapDimension(0, folder.toFile(), null);
        assertNotSame(previous, reopened.biomePalette());
        assertSame(reopened.biomePalette(), existing.biomePalette());
        BiomePalette.clear();
    }
}
