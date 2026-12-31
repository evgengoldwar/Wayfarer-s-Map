package WayFarMap.client.map.iso;

import java.io.File;

import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;

/**
 * Files of earlier versions of the mod that took pictures of block sides from the game for the 3D map: the pictures
 * of a world ({@code iso-sprites.dat}) and what was learned of them ({@code wayfarmap/cache/<world>/3d-pictures.dat}).
 * Nothing reads them any more; they are deleted when the world is joined.
 */
final class OldPictures {

    private OldPictures() {}

    static void delete(File gameDirectory, File worldDirectory) {
        delete(new File(worldDirectory, "iso-sprites.dat"));
        delete(cacheFile(gameDirectory, worldDirectory));
    }

    private static void delete(File file) {
        if (file.isFile() && SafeFile.unlinked(file)) {
            long bytes = file.length();
            if (file.delete()) {
                IsoLog.log("OLD_PICTURES deleted " + file + " (" + (bytes >> 10) + " KB)");
            } else {
                WayFarMap.LOG.debug("Could not delete {}", file);
            }
        }
    }

    /** Where the cache of the world's pictures was kept. */
    private static File cacheFile(File gameDirectory, File worldDirectory) {
        File root = new File(gameDirectory, "wayfarmap");
        String rootPath = root.getAbsoluteFile()
            .toPath()
            .normalize()
            .toString();
        String worldPath = worldDirectory.getAbsoluteFile()
            .toPath()
            .normalize()
            .toString();
        String world = worldPath.startsWith(rootPath + File.separator) ? worldPath.substring(rootPath.length() + 1)
            : worldDirectory.getName() + "-" + Integer.toHexString(worldPath.hashCode());
        return new File(new File(new File(root, "cache"), world), "3d-pictures.dat");
    }
}
