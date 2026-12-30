package WayFarMap.client.map;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Permission;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import WayFarMap.client.map.export.TilePyramid;

public final class Durability {
    private static void write(File root, int x, int n) throws Exception {
        MapRegion region = new MapRegion(x, 0);
        region.setPixel(0, 0, 0xff223300 | n, n);
        region.setLight(0, 0, n);
        region.setChunkTime(0, 0, 100 + n, n % 2 == 0);
        MapRegion.write(MapRegion.getFile(root, x, 0), region.snapshotForSave(), new MapRegion.IoTrace());
    }

    private static void verify(File root, int x, int n) throws Exception {
        MapRegion read = MapRegion.read(MapRegion.getFile(root, x, 0), x, 0);
        if (read.getPixel(0, 0) != (0xff223300 | n) || read.getExtra(0, 0) != n || read.getLight(0, 0) != n
            || read.getChunkTime(0, 0) != 100 + n || read.isFromTeammate(0, 0) != (n % 2 == 0)) {
            throw new AssertionError("Inconsistent generation " + n);
        }
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        if ("init".equals(args[1])) {
            write(root, 0, 1);
        } else if ("crash".equals(args[1])) {
            // Isolated Java 8 process. Stop at a target rename, after the previous part is already visible.
            final File marker = new File(root, "r.0.0.png.pending");
            final String next = new File(root, "r.0.0." + args[2]).getAbsolutePath();
            System.setSecurityManager(new SecurityManager() {
                public void checkPermission(Permission permission) {}
                public void checkWrite(String path) {
                    if (new File(path).getAbsolutePath().equals(next) && marker.isFile()) Runtime.getRuntime().halt(86);
                }
            });
            write(root, 0, 8);
            throw new AssertionError("Required interruption not observed");
        } else if ("denied".equals(args[1])) {
            try {
                write(root, 0, 7);
                throw new AssertionError("Permission failure not observed");
            } catch (IOException expected) {
                System.out.println("denied " + expected.getClass().getName());
                verify(root, 0, 1);
            }
        } else if ("verify".equals(args[1])) {
            verify(root, 0, 8);
            verify(root, 0, 8);
            if (root.list().length != 4) throw new AssertionError("Orphaned files");
            System.out.println("recovered " + args[2]);
        } else if ("export".equals(args[1])) {
            File map = new File(root, "dim0");
            write(map, 0, 8);
            TilePyramid.Progress go = new TilePyramid.Progress() {
                public boolean cancelled() { return false; }
                public void progress(long done, long total) {}
            };
            TilePyramid.Progress stop = new TilePyramid.Progress() {
                public boolean cancelled() { return true; }
                public void progress(long done, long total) {}
            };
            long[] times = new long[30];
            for (int i = 0; i < times.length + 1; i++) {
                MapDimension dimension = new MapDimension(0, map, null);
                File target = new File(root, "out" + i + ".png");
                try {
                    TilePyramid.writePicture(new FlatExport(dimension, 1), target, stop);
                    throw new AssertionError("Cancelled image accepted");
                } catch (TilePyramid.CancelledException expected) {
                    if (target.exists()) throw new AssertionError("Unexpected output");
                }
                long start = System.nanoTime();
                TilePyramid.writePicture(new FlatExport(dimension, 1), target, go);
                long elapsed = System.nanoTime() - start;
                if (i > 0) times[i - 1] = elapsed;
                else System.out.printf(Locale.ROOT, "cold=%.3f ", elapsed / 1e6);
                if (ImageIO.read(target).getRGB(0, 0) != 0xff223308) throw new AssertionError("Old pixels");
            }
            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "export p50=%.3f p95=%.3f max=%.3f%n", times[15]/1e6, times[28]/1e6, times[29]/1e6);
        } else if ("stress".equals(args[1])) {
            for (int i = 0; i < 128; i++) write(root, i - 64, 1 + (i % 14));
            for (int i = 127; i >= 0; i--) verify(root, i - 64, 1 + (i % 14));
            System.out.println("reopened=128 files=" + root.list().length);
        }
    }
}
