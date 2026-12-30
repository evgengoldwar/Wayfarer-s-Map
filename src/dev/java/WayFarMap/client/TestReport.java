package WayFarMap.client;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import WayFarMap.io.SafeFile;
import WayFarMap.share.BlockTestMode;

/** A run is complete only after its outputs have been closed, archived and read back. */
final class TestReport {

    static final String ZIP = "wayfarmap-test.zip";
    static final String NEW_LAYOUT = "allblocks-building.tsv";
    private static final String PLAN = "resume-plan.sha256";
    private static final String[] OUTPUTS = { "allblocks.log", NEW_LAYOUT, PLAN, "allblocks-layout.tsv", "checks.tsv",
        "screenshots", "wayfarmap-bench", "logs", HudSweep.REPORT, ZIP, "DONE" };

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

    /** Filenames alone repeat across different selections. Bind reusable frames to this actual, completed layout. */
    static void bindPlan(File dir, int width, int height, int scale, List<AllBlocksTest.Shot> shots)
        throws IOException {
        Path root = dir.toPath(), layout = root.resolve(NEW_LAYOUT), plan = root.resolve(PLAN);
        if (!SafeFile.unlinked(layout.toFile()) || !SafeFile.unlinked(plan.toFile())) {
            throw new IOException("Linked resume data");
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        field(digest, "1 " + width + " " + height + " " + scale);
        Properties settings = TestSettings.settings();
        for (String key : new TreeSet<>(settings.stringPropertyNames())) {
            field(digest, key);
            field(digest, settings.getProperty(key));
        }
        field(digest, Integer.toString(shots.size()));
        for (AllBlocksTest.Shot s : shots) {
            field(digest, s.name);
            field(digest, s.x + " " + s.z + " " + s.yaw + " " + s.pitch + " " + s.scale + " " + s.cut + " " + s.night);
        }
        try (InputStream input = Files.newInputStream(layout, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        byte[] current = digest.digest();
        boolean same = Files.isRegularFile(plan, LinkOption.NOFOLLOW_LINKS) && Files.size(plan) == current.length
            && Arrays.equals(Files.readAllBytes(plan), current);
        if (!same) {
            Path previous = null;
            // Keep the new layout and the open session log. Move the old marker before any old frames.
            for (String name : OUTPUTS) {
                if (name.equals(NEW_LAYOUT) || name.equals("allblocks.log")) continue;
                Path path = root.resolve(name);
                if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) continue;
                if (previous == null) previous = Files.createTempDirectory(root, "previous-");
                Files.move(path, previous.resolve(name));
            }
        }
        Files.move(layout, root.resolve("allblocks-layout.tsv"), StandardCopyOption.REPLACE_EXISTING);
        if (!same) SafeFile.replace(plan.toFile(), output -> output.write(current));
    }

    private static void field(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (bytes.length >>> shift));
        digest.update(bytes);
    }

    /** Check the PNG stream before resuming or publishing, without decoding another full frame into heap. */
    static boolean completeShot(File file) {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        try (DataInputStream in = new DataInputStream(
            new BufferedInputStream(Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)))) {
            if (in.readLong() != 0x89504E470D0A1A0AL) return false;
            byte[] buffer = new byte[16384];
            CRC32 crc = new CRC32();
            boolean header = false, data = false;
            while (true) {
                int length = in.readInt();
                int type = in.readInt();
                if (length < 0 || !header && type != 0x49484452) return false;
                if (type == 0x49484452) {
                    if (header || length != 13) return false;
                    header = true;
                } else if (type == 0x49444154 && length > 0) {
                    data = true;
                }
                crc.reset();
                for (int shift = 24; shift >= 0; shift -= 8) crc.update(type >>> shift);
                for (int left = length; left > 0;) {
                    int n = Math.min(buffer.length, left);
                    in.readFully(buffer, 0, n);
                    crc.update(buffer, 0, n);
                    left -= n;
                }
                if ((int) crc.getValue() != in.readInt()) return false;
                if (type == 0x49454E44) return length == 0 && data && in.read() == -1;
            }
        } catch (IOException error) {
            System.err.println("Could not check screenshot " + file + ": " + error);
            return false;
        }
    }

    static boolean gameLog(String name) {
        return name.equals("fml-client-latest.log") || name.equals("latest.log")
            || name.equals("ForgeModLoader-client-0.log")
            || name.matches("(?:view3d|3d|2d)-[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(?:-\\d+)?\\.log");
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
        Path logs = root.resolve("logs");
        if (Files.isDirectory(logs, LinkOption.NOFOLLOW_LINKS)) {
            try (java.nio.file.DirectoryStream<Path> entries = Files.newDirectoryStream(logs)) {
                for (Path child : entries) {
                    if (gameLog(
                        child.getFileName()
                            .toString())
                        && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                        files.add(child);
                    }
                }
            }
        }
        if (TestSettings.bench && !AllBlocksTest.NO_GRID) {
            Path bench = root.resolve("wayfarmap-bench");
            Path log = bench.resolve("bench.log");
            if (!SafeFile.unlinked(log.toFile())) throw new IOException("Linked benchmark log");
            boolean done = false;
            int pictures = 0;
            try (java.io.BufferedReader in = Files.newBufferedReader(log, StandardCharsets.UTF_8)) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.startsWith("snap failed")) throw new IOException(line);
                    if (line.startsWith("snap ")) {
                        String name = line.substring(5);
                        if (!name.matches("[a-zA-Z0-9-]+")) throw new IOException("Bad benchmark name: " + name);
                        Path shot = bench.resolve(name + ".png");
                        if (!completeShot(shot.toFile())) throw new IOException("Incomplete benchmark shot " + shot);
                        files.add(shot);
                        pictures++;
                    }
                    done = line.equals("DONE");
                }
            }
            if (!done || pictures == 0) throw new IOException("Incomplete camera benchmark");
            files.add(log);
        }
        for (String name : expected) {
            Path shot = root.resolve("screenshots")
                .resolve(name);
            if (!SafeFile.unlinked(shot.toFile()) || !completeShot(shot.toFile())) {
                throw new IOException("Missing screenshot: " + name);
            }
            files.add(shot);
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
