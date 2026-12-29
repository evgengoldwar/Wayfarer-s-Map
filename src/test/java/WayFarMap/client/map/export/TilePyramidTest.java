package WayFarMap.client.map.export;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static final class TestSource implements TilePyramid.Source {

        final int distance;
        volatile boolean active;
        boolean failRender;
        int closed;

        TestSource(int distance) {
            this.distance = distance;
        }

        public void begin(TilePyramid.Progress progress) {
            assertFalse(active);
            active = true;
        }

        public void end() {
            assertTrue(active);
            active = false;
            closed++;
        }

        public int tileSize() {
            return 16;
        }

        public int threads() {
            return 1;
        }

        public Set<Long> tiles() {
            assertTrue(active);
            return new HashSet<>(
                Arrays.asList(TilePyramid.key(-1, 0), TilePyramid.key(0, 0), TilePyramid.key(distance, distance)));
        }

        public int[] render(int x, int y) throws IOException {
            assertTrue(active);
            if (failRender) {
                throw new IOException("render failed");
            }
            if (x == -1) {
                return null;
            }
            int[] pixels = new int[256];
            pixels[0] = 0xff123456;
            return pixels;
        }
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
        TestSource map = new TestSource(500000);
        File file = new File(folder, "picture.png");
        assertThrows(IOException.class, () -> TilePyramid.writePicture(map, file, PROGRESS));
        assertFalse(file.exists());
        assertFalse(map.active);
        assertEquals(1, map.closed);
        assertEquals(2, TilePyramid.write(map, new TilePyramid.Info(), folder, PROGRESS));
        assertFalse(map.active);
        assertEquals(2, map.closed);
        assertTrue(new File(folder, "preview.png").isFile());
        assertTrue(new File(folder, "index.html").isFile());
        assertFalse(new File(folder, "overview.png").exists());
        assertFalse(
            Files.readAllLines(new File(folder, "map.js").toPath())
                .stream()
                .anyMatch(s -> s.contains("overview:")));
    }

    @Test
    void failureAndCancellationReleaseTheSource() {
        TestSource map = new TestSource(1);
        File file = new File(folder, "picture.png");
        map.failRender = true;
        assertThrows(IOException.class, () -> TilePyramid.writePicture(map, file, PROGRESS));
        assertFalse(file.exists());
        assertFalse(map.active);
        assertEquals(1, map.closed);
        map.failRender = false;
        TilePyramid.Progress cancelled = new TilePyramid.Progress() {

            public boolean cancelled() {
                return true;
            }

            public void progress(long done, long total) {}
        };
        assertThrows(
            TilePyramid.CancelledException.class,
            () -> TilePyramid.write(map, new TilePyramid.Info(), folder, cancelled));
        assertFalse(map.active);
        assertEquals(2, map.closed);
    }

    @Test
    void nearbyTilesStillGetBothPictures() throws IOException {
        TestSource map = new TestSource(1);
        File file = new File(folder, "picture.png");
        assertEquals(2, TilePyramid.writePicture(map, file, PROGRESS));
        assertTrue(file.isFile());
        assertEquals(2, TilePyramid.write(map, new TilePyramid.Info(), folder, PROGRESS));
        assertFalse(map.active);
        assertEquals(2, map.closed);
        assertTrue(new File(folder, "overview.png").isFile());
    }
}
