package WayFarMap.client.map;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

import WayFarMap.io.SafeFile;

/**
 * Counts or removes only files from a known map layout. Never follow links, erase recovery copies, or recursively
 * delete unknown folders. Run cleanup with the maps closed ({@link MapManager#resetMaps}).
 */
public final class MapCleaner {

    private static final String SPRITES = "iso-sprites.dat";
    private static final String COORDS = "-?\\d+\\.-?\\d+";
    private static final Pattern REGION = Pattern
        .compile("r\\." + COORDS + "\\.(?:png(?:\\.pending)?|dat|light|time)(?:\\.tmp)?");
    private static final Pattern BLOCKS = Pattern.compile("r\\." + COORDS + "\\.wfb");
    private static final Pattern COLUMNS = Pattern.compile("c\\." + COORDS + "\\.wfc");
    private static final Pattern TILES = Pattern.compile(COORDS + "\\.wft");
    private static final Pattern LOG = Pattern
        .compile("(?:2d|3d|view3d)-\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}(?:-\\d+)?\\.log");
    private static final Pattern CACHE = Pattern.compile("3d-pictures\\.dat");

    private MapCleaner() {}

    private static boolean directory(File file) {
        return Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private static long regular(File file, boolean remove) {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0;
        long bytes = file.length();
        return !remove || file.delete() ? bytes : 0;
    }

    private static long files(File folder, Pattern names, boolean recursive, boolean remove) {
        File[] entries = directory(folder) ? folder.listFiles() : null;
        long bytes = 0;
        if (entries != null) {
            for (File file : entries) {
                if (recursive && directory(file)) {
                    bytes += files(file, names, true, remove);
                } else if (names.matcher(file.getName())
                    .matches()) {
                        bytes += regular(file, remove);
                    }
            }
        }
        return bytes;
    }

    private static long diagnostics(File folder, boolean remove) {
        if (!SafeFile.unlinked(folder)) return 0;
        return "cache".equals(folder.getName()) ? files(folder, CACHE, true, remove)
            : files(folder, LOG, false, remove);
    }

    /** Rotate only recognised logs. A new session in the same second must not truncate an existing file. */
    public static File nextLog(File directory, String prefix, int keep) throws IOException {
        if (keep < 1 || !("2d".equals(prefix) || "3d".equals(prefix) || "view3d".equals(prefix))) {
            throw new IllegalArgumentException("Invalid log rotation settings");
        }
        if (!SafeFile.unlinked(directory) || (!directory(directory) && !directory.mkdirs())) {
            throw new IOException("Cannot safely create the map log folder " + directory);
        }
        File[] old = directory.listFiles(
            file -> file.getName()
                .startsWith(prefix + "-")
                && LOG.matcher(file.getName())
                    .matches()
                && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS));
        if (old != null && old.length >= keep) {
            Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i <= old.length - keep; i++) {
                Files.deleteIfExists(old[i].toPath());
            }
        }
        String stem = prefix + "-" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date());
        File target = new File(directory, stem + ".log");
        for (int i = 1; Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS); i++) {
            target = new File(directory, stem + "-" + i + ".log");
        }
        return target;
    }

    public static long clearLogs(File folder) {
        return diagnostics(folder, true);
    }

    public static long sizeLogs(File folder) {
        return diagnostics(folder, false);
    }

    private static long surface(File layer, boolean remove) {
        if (!directory(layer)) return 0;
        return files(layer, REGION, false, remove) + files(new File(layer, "bare"), REGION, false, remove);
    }

    private static long flat(File dimension, boolean remove) {
        if (!SafeFile.unlinked(dimension) || !directory(dimension)) return 0;
        long bytes = surface(dimension, remove);
        File biomes = new File(dimension, "biomes");
        if (directory(biomes)) {
            bytes += files(biomes, REGION, false, remove);
            bytes += regular(new File(biomes, "biome-palette.txt"), remove);
        }
        File caves = new File(dimension, "caves");
        if (directory(caves)) {
            for (int i = 0; i < 16; i++) bytes += surface(new File(caves, Integer.toString(i)), remove);
        }
        return bytes;
    }

    private static long iso(File dimension, boolean remove) {
        if (!SafeFile.unlinked(dimension) || !directory(dimension)) return 0;
        return files(new File(dimension, "blocks"), BLOCKS, false, remove)
            + files(new File(dimension, "columns"), COLUMNS, false, remove)
            + files(new File(dimension, "iso"), TILES, true, remove);
    }

    public static long delete2d(File dimension) {
        return flat(dimension, true);
    }

    public static long delete3d(File dimension) {
        return iso(dimension, true);
    }

    public static long size2d(File dimension) {
        return flat(dimension, false);
    }

    public static long size3d(File dimension) {
        return iso(dimension, false);
    }

    /** The flat or 3D map of every dimension of a world (3D includes the legacy pictures of blocks). */
    public static long deleteAll(File worldDirectory, boolean iso) {
        if (!SafeFile.unlinked(worldDirectory) || !directory(worldDirectory)) return 0;
        long freed = 0;
        for (File dimension : dimensions(worldDirectory)) {
            freed += iso ? delete3d(dimension) : delete2d(dimension);
        }
        if (iso) freed += regular(new File(worldDirectory, SPRITES), true);
        return freed;
    }

    public static File[] dimensions(File worldDirectory) {
        if (!SafeFile.unlinked(worldDirectory) || !directory(worldDirectory)) return new File[0];
        File[] found = worldDirectory.listFiles(
            f -> directory(f) && f.getName()
                .matches("dim-?\\d+"));
        return found == null ? new File[0] : found;
    }

    /** Includes unrelated files in the total so the UI can attribute them to other data. */
    public static long size(File file) {
        return SafeFile.unlinked(file) ? treeSize(file) : 0;
    }

    private static long treeSize(File file) {
        if (!directory(file)) return regular(file, false);
        long sum = 0;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) sum += treeSize(child);
        }
        return sum;
    }
}
