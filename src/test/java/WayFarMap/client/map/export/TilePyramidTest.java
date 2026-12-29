package WayFarMap.client.map.export;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TilePyramidTest {

    @TempDir
    File folder;

    private static final TilePyramid.Progress PROGRESS = new TilePyramid.Progress() {

        public boolean cancelled() {
            return false;
        }

        public void progress(long done, long total) {}
    };

    private static TilePyramid.Source source(int distance) {
        return new TilePyramid.Source() {

            public int tileSize() {
                return 16;
            }

            public int threads() {
                return 1;
            }

            public Set<Long> tiles() {
                return new HashSet<>(Arrays.asList(TilePyramid.key(0, 0), TilePyramid.key(distance, distance)));
            }

            public int[] render(int x, int y) {
                int[] pixels = new int[256];
                pixels[0] = 0xff123456;
                return pixels;
            }
        };
    }

    @Test
    void checksSizesWithoutIntegerOverflow() {
        assertTrue(TilePyramid.fitsOverview(65536, 32768));
        assertFalse(TilePyramid.fitsOverview(65536, 32769));
        assertFalse(TilePyramid.fitsOverview(Long.MAX_VALUE, Long.MAX_VALUE));
        assertFalse(TilePyramid.fitsOverview(0, 0));
        Set<Long> tiles = new HashSet<>(
            Arrays.asList(TilePyramid.key(Integer.MIN_VALUE, 0), TilePyramid.key(Integer.MAX_VALUE, 0)));
        assertArrayEquals(new long[] { 1L << 41, 512 }, TilePyramid.pictureSize(tiles, 512));
    }

    @Test
    void sparseMapStillGetsAPageAndPreview() throws IOException {
        TilePyramid.Source map = source(500000);
        File file = new File(folder, "picture.png");
        assertThrows(IOException.class, () -> TilePyramid.writePicture(map, file, PROGRESS));
        assertFalse(file.exists());
        TilePyramid.write(map, new TilePyramid.Info(), folder, PROGRESS);
        assertTrue(new File(folder, "preview.png").isFile());
        assertTrue(new File(folder, "index.html").isFile());
        assertFalse(new File(folder, "overview.png").exists());
        assertFalse(
            Files.readAllLines(new File(folder, "map.js").toPath())
                .stream()
                .anyMatch(s -> s.contains("overview:")));
    }

    @Test
    void nearbyTilesStillGetBothPictures() throws IOException {
        TilePyramid.Source map = source(1);
        File file = new File(folder, "picture.png");
        TilePyramid.writePicture(map, file, PROGRESS);
        assertTrue(file.isFile());
        TilePyramid.write(map, new TilePyramid.Info(), folder, PROGRESS);
        assertTrue(new File(folder, "overview.png").isFile());
    }
}
