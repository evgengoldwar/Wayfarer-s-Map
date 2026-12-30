package WayFarMap.client;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import WayFarMap.io.SafeFile;
import WayFarMap.share.BlockTestMode;

/** A run is complete only after its outputs have been closed, archived and read back. */
final class TestReport {

    static final String ZIP = "wayfarmap-test.zip";
    private static final String[] OUTPUTS = { "allblocks.log", "allblocks-layout.tsv", "checks.tsv", "screenshots",
        "wayfarmap-bench", "logs", HudSweep.REPORT, ZIP, "DONE" };

    private TestReport() {}

    /** Keep interrupted runs resumable. Preserve completed results without recursively deleting the test folder. */
    static void prepare(File dir) throws IOException {
        ShotSaver.flush();
        Path root = dir.toPath();
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(
            root.toAbsolutePath()
                .getParent())) {
            throw new IOException("Linked results directory: " + root);
        }
        for (String name : OUTPUTS) {
            if (Files.isSymbolicLink(root.resolve(name))) throw new IOException("Linked test output: " + name);
        }
        if (!Files.isRegularFile(root.resolve("DONE"), LinkOption.NOFOLLOW_LINKS)) return;
        Path previous = Files.createTempDirectory(root, "previous-");
        for (String name : OUTPUTS) {
            Path path = root.resolve(name);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.move(path, previous.resolve(name));
        }
    }

    /** Interrupted PNGs from older builds may exist without a final IEND chunk. */
    static boolean completeShot(File file) {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.length() < 45 || in.readLong() != 0x89504E470D0A1A0AL) return false;
            in.seek(in.length() - 12);
            return in.readInt() == 0 && in.readLong() == 0x49454E44AE426082L;
        } catch (IOException error) {
            System.err.println("Could not check screenshot " + file + ": " + error);
            return false;
        }
    }

    static void publish(File dir, List<String> shots) throws IOException {
        Path root = dir.toPath();
        Path archive = root.resolve(ZIP);
        List<Path> files = new ArrayList<>();
        for (String name : new String[] { "allblocks.log", "allblocks-layout.tsv", "checks.tsv", TestSettings.FILE,
            BlockTestMode.TOGGLE }) {
            Path path = root.resolve(name);
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) files.add(path);
        }
        if (!files.contains(root.resolve("allblocks.log"))) throw new IOException("Missing run log");
        List<String> expected = new ArrayList<>(shots);
        if (TestSettings.sweep) {
            Path timings = root.resolve(HudSweep.REPORT);
            if (!Files.isRegularFile(timings, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing HUD timings");
            try (java.util.stream.Stream<String> rows = Files.lines(timings, StandardCharsets.UTF_8)) {
                if (rows.count() != HudSweep.CYCLES * 2 + 1) throw new IOException("Incomplete HUD timings");
            }
            files.add(timings);
            for (int step = 0; step < HudSweep.PICTURES; step++) expected.add(HudSweep.picture(step));
        }
        for (String sub : new String[] { "logs", "screenshots", "wayfarmap-bench" }) {
            Path path = root.resolve(sub);
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid output: " + path);
            try (java.nio.file.DirectoryStream<Path> entries = Files.newDirectoryStream(path)) {
                for (Path child : entries) {
                    if (sub.equals("screenshots") && child.getFileName()
                        .toString()
                        .startsWith("sweep-")
                        && !expected.contains(
                            child.getFileName()
                                .toString()))
                        continue;
                    if (Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) files.add(child);
                }
            }
        }
        for (String name : expected) {
            Path shot = root.resolve("screenshots")
                .resolve(name);
            if (!completeShot(shot.toFile())) {
                throw new IOException("Missing screenshot: " + name);
            }
        }
        Path temp = Files.createTempFile(root, ".results-", ".tmp");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                for (Path path : files) {
                    zip.putNextEntry(new ZipEntry(entry(root, path)));
                    Files.copy(path, zip);
                    zip.closeEntry();
                }
            }
            verify(root, temp, files);
            if (Files.exists(archive, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Invalid archive destination: " + archive);
            }
            try {
                Files.move(temp, archive, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, archive, StandardCopyOption.REPLACE_EXISTING);
            }
            SafeFile.replace(
                new File(dir, "DONE"),
                out -> out.write(("finished " + new Date() + "\n").getBytes(StandardCharsets.UTF_8)));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String entry(Path root, Path file) {
        return root.getFileName() + "/"
            + root.relativize(file)
                .toString()
                .replace(File.separatorChar, '/');
    }

    static void verify(Path root, Path archive, List<Path> files) throws IOException {
        byte[] buffer = new byte[65536];
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            if (zip.size() != files.size()) throw new IOException("Unexpected report size");
            for (Path path : files) {
                ZipEntry item = zip.getEntry(entry(root, path));
                if (item == null || item.getSize() != Files.size(path))
                    throw new IOException("Incomplete report: " + path);
                CRC32 crc = new CRC32();
                try (InputStream input = zip.getInputStream(item)) {
                    int n;
                    while ((n = input.read(buffer)) != -1) crc.update(buffer, 0, n);
                }
                if (crc.getValue() != item.getCrc()) throw new IOException("Damaged report: " + path);
            }
        }
    }
}
