package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import net.minecraft.world.biome.BiomeGenBase;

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

    /** Use an extended id without registering it in the game's global biome array. */
    private static BiomeGenBase extended() {
        BiomeGenBase biome = new BiomeGenBase(300, false) {};
        biome.biomeName = "Test hills";
        return biome;
    }

    @Test
    void failedWriteNeverPublishesAnInMemoryOnlyMapping(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("wayfarmap/biomes"));
        Path file = folder.resolve("biome-palette.txt");
        BiomePalette palette = BiomePalette.of(folder.toFile());
        BiomeGenBase biome = extended();
        assertEquals(1, palette.valueOf(BiomeGenBase.getBiomeGenArray()[0]));
        Files.createDirectory(file);
        assertEquals(0, palette.valueOf(biome));
        Files.delete(file);
        int value = palette.valueOf(biome);
        assertTrue(value > 0);
        assertSame(biome, palette.biome(value));
        assertTrue(
            Files.readAllLines(file, StandardCharsets.UTF_8)
                .contains(value + " 300 Test hills"));
        assertEquals(value, palette.valueOf(biome));
        assertEquals(
            2,
            Files.readAllLines(file, StandardCharsets.UTF_8)
                .size());
    }

    @Test
    void retryAfterReadFailureRespectsRecoveredMappingsAndComments(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("wayfarmap/biomes"));
        Path file = Files.createDirectory(folder.resolve("biome-palette.txt"));
        BiomePalette palette = BiomePalette.of(folder.toFile());
        BiomeGenBase biome = extended();
        assertEquals(0, palette.valueOf(biome));
        Files.delete(file);
        String old = "# keep this\r\n255 600 Other hills";
        Files.write(file, old.getBytes(StandardCharsets.UTF_8));
        int value = palette.valueOf(biome);
        assertTrue(value > 0);
        assertNotEquals(255, value);
        assertEquals(
            old + "\n" + value + " 300 Test hills\n",
            new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    @Test
    void linkedPaletteIsNeverAppendedTo(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("wayfarmap/biomes"));
        byte[] keep = "# keep\n".getBytes(StandardCharsets.UTF_8);
        Path external = Files.write(temp.resolve("external"), keep);
        Files.createSymbolicLink(folder.resolve("biome-palette.txt"), external);
        int value = BiomePalette.of(folder.toFile())
            .valueOf(extended());
        assertArrayEquals(keep, Files.readAllBytes(external));
        assertEquals(0, value);
    }

    @Test
    void anExternalChangeIsNotOverwrittenByACachedPalette(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("wayfarmap/biomes"));
        Path file = Files.write(folder.resolve("biome-palette.txt"), "# initial\n".getBytes(StandardCharsets.UTF_8));
        BiomePalette palette = BiomePalette.of(folder.toFile());
        assertEquals(1, palette.valueOf(BiomeGenBase.getBiomeGenArray()[0]));
        byte[] changed = "255 600 Other hills\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, changed);
        assertEquals(0, palette.valueOf(extended()));
        assertArrayEquals(changed, Files.readAllBytes(file));
    }

    @Test
    void fullPaletteStillUsesUnknownIdWhileFailedStorageSkipsThePixel(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("wayfarmap/biomes"));
        Path file = Files.createDirectory(folder.resolve("biome-palette.txt"));
        BiomePalette palette = BiomePalette.of(folder.toFile());
        BiomeGenBase biome = extended();
        assertEquals(-1, palette.valueForScan(biome));
        Files.delete(file);
        StringBuilder all = new StringBuilder();
        for (int i = 1; i <= 255; i++) all.append(i)
            .append(" 600 Other hills\n");
        Files.write(
            file,
            all.toString()
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(0, palette.valueForScan(biome));
    }
}
