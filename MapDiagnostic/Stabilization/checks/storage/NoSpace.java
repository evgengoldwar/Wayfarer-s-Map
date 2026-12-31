package WayFarMap.client.map;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Permission;

/** Inject a file-system exception at two precise stages. Run in a separate disposable Java 8 process. */
public final class NoSpace {
    private static void save(File image, int version) throws IOException {
        MapRegion region = new MapRegion(0, 0);
        region.setPixel(0, 0, 0xff225500 | version, version);
        region.setLight(0, 0, version);
        region.setChunkTime(0, 0, 100 + version, version == 8);
        MapRegion.write(image, region.snapshotForSave(), new MapRegion.IoTrace());
    }

    private static void verify(File image, int version) throws IOException {
        MapRegion read = MapRegion.read(image, 0, 0);
        if (read.getPixel(0, 0) != (0xff225500 | version) || read.getExtra(0, 0) != version
            || read.getLight(0, 0) != version || read.getChunkTime(0, 0) != 100 + version
            || read.isFromTeammate(0, 0) != (version == 8)) throw new AssertionError("Mixed generation");
    }

    // SecurityManager.checkWrite has no checked throws clause. Preserve the exact NIO exception type.
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void fail(Throwable error) throws E {
        throw (E) error;
    }

    private static void test(Path dir, boolean duringPublication) throws Exception {
        Files.createDirectory(dir);
        File image = MapRegion.getFile(dir.toFile(), 0, 0);
        save(image, 1);
        File journal = dir.resolve("r.0.0.png.pending").toFile();
        String target = dir.resolve(duringPublication ? "r.0.0.dat" : "r.0.0.time.tmp").toFile().getAbsolutePath();
        FileSystemException noSpace = new FileSystemException(target, null, "No space left on device");
        if (System.getSecurityManager() != null) throw new IllegalStateException("Use an isolated Java 8 process");
        System.setSecurityManager(new SecurityManager() {
            @Override
            public void checkPermission(Permission permission) {}

            @Override
            public void checkWrite(String path) {
                if (new File(path).getAbsolutePath().equals(target) && journal.isFile() == duringPublication) {
                    NoSpace.<RuntimeException>fail(noSpace);
                }
            }
        });
        try {
            save(image, 8);
            throw new AssertionError("Fault was not observed");
        } catch (FileSystemException error) {
            if (error != noSpace) throw error;
        } finally {
            System.setSecurityManager(null);
        }
        if (journal.isFile() != duringPublication) throw new AssertionError("Unexpected journal state");
        verify(image, duringPublication ? 8 : 1);
        verify(image, duringPublication ? 8 : 1);
        if (dir.toFile().list().length != 4) throw new AssertionError("Recovery left temporary files");
        save(image, 9);
        verify(image, 9);
        System.out.println("OK simulated ENOSPC " + (duringPublication ? "during publication" : "before journal"));
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(new File(args[0]).toPath(), "no-space-");
        test(root.resolve("staging"), false);
        test(root.resolve("publishing"), true);
    }
}
