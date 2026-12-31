package WayFarMap.io;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.zip.ZipException;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SafeFileTest {

    @TempDir
    Path folder;

    @Test
    void newFilesRespectUmaskAndReplacementsKeepTheirPermissions() throws IOException {
        Assumptions.assumeTrue(Files.getFileAttributeView(folder, PosixFileAttributeView.class) != null);
        Path reference = Files.createFile(folder.resolve("reference"));
        Path path = folder.resolve("data");
        SafeFile.replace(path.toFile(), out -> out.write(42));
        assertEquals(Files.getPosixFilePermissions(reference), Files.getPosixFilePermissions(path));
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-r-----"));
        SafeFile.replace(path.toFile(), out -> out.write(24));
        assertEquals(PosixFilePermissions.fromString("rw-r-----"), Files.getPosixFilePermissions(path));
        assertArrayEquals(new byte[] { 24 }, Files.readAllBytes(path));
    }

    @Test
    void publishesOnlyFinishedWrites() throws IOException {
        File target = folder.resolve("nested/data")
            .toFile();
        SafeFile.replace(target, out -> out.write(42));
        assertThrows(IOException.class, () -> SafeFile.replace(target, out -> {
            out.write(8);
            throw new IOException("disk full");
        }));
        assertEquals(
            1,
            target.getParentFile()
                .list().length);
        assertArrayEquals(new byte[] { 42 }, Files.readAllBytes(target.toPath()));
        SafeFile.replace(target, out -> {
            try (OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
                writer.write("new");
            }
        });
        assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));
    }

    @Test
    void distinguishesMissingFromUnreadable() throws IOException {
        File target = folder.resolve("region")
            .toFile();
        assertEquals(SafeFile.State.MISSING, SafeFile.read(target, in -> in.read()).state);
        Files.write(target.toPath(), new byte[] { 11 });
        for (IOException failure : new IOException[] { new IOException("try later"),
            new IOException("newer format") }) {
            assertEquals(SafeFile.State.UNAVAILABLE, SafeFile.read(target, in -> { throw failure; }).state);
        }
        for (IOException failure : new IOException[] { new EOFException(), new ZipException(),
            new SafeFile.Damaged("magic") }) {
            assertEquals(SafeFile.State.DAMAGED, SafeFile.read(target, in -> { throw failure; }).state);
        }
        SafeFile.Result<Integer> retry = SafeFile.read(target, in -> in.read());
        assertEquals(SafeFile.State.OK, retry.state);
        assertEquals(11, retry.value);
    }

    @Test
    void preservesEveryBadCopy() throws IOException {
        File target = folder.resolve("data")
            .toFile();
        assertFalse(SafeFile.setAside(folder.toFile()));
        for (int i = 0; i < 5; i++) {
            Files.write(target.toPath(), new byte[] { (byte) i });
            assertTrue(SafeFile.setAside(target));
            assertFalse(target.exists());
        }
        boolean[] found = new boolean[5];
        for (File copy : folder.toFile()
            .listFiles()) {
            assertTrue(
                copy.getName()
                    .startsWith("data.bad-"));
            found[Files.readAllBytes(copy.toPath())[0]] = true;
        }
        for (boolean value : found) {
            assertTrue(value);
        }
    }
}
