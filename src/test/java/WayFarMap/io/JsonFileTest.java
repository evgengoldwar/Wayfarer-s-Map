package WayFarMap.io;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonFileTest {

    @TempDir
    Path folder;

    /** Same JSON shape and field names, without Minecraft's item types. */
    private static class Saved {

        List<Point> waypoints;
    }

    private static class Point {

        String name;
        int dimension, x;
    }

    private static final String ORIGINAL = "{\"waypoints\":[{\"name\":\"Дом\",\"dimension\":-1,\"x\":-8}]}";

    @Test
    void waypointRoundTripPreservesPreviousBytes() throws IOException {
        Path path = folder.resolve("waypoints.json");
        byte[] before = ORIGINAL.getBytes(StandardCharsets.UTF_8);
        Files.write(path, before);
        JsonFile store = new JsonFile(path.toFile());
        Saved saved = store.load(Saved.class).value;
        assertEquals(-8, saved.waypoints.get(0).x);
        saved.waypoints.get(0).x = 46;
        store.saveWithBackup(saved);
        assertArrayEquals(before, Files.readAllBytes(folder.resolve("waypoints.json.bak")));
        Saved read = store.load(Saved.class).value;
        assertEquals("Дом", read.waypoints.get(0).name);
        assertEquals(46, read.waypoints.get(0).x);
        assertEquals(-1, read.waypoints.get(0).dimension);
    }

    @ParameterizedTest
    @ValueSource(
        strings = { "", "null", "{\"waypoints\":[{", "INVALID", "[]", "{\"waypoints\":-1}",
            "{\"waypoints\":[{\"x\":9223372036854775807}]}", "{}{}" })
    void damagedDocumentIsPreservedBeforeStartingOver(String json) throws IOException {
        Path path = folder.resolve("waypoints.json");
        Path backup = folder.resolve("waypoints.json.bak");
        byte[] before = json.getBytes(StandardCharsets.UTF_8);
        Files.write(path, before);
        Files.write(backup, ORIGINAL.getBytes(StandardCharsets.UTF_8));
        JsonFile store = new JsonFile(path.toFile());
        assertEquals(SafeFile.State.DAMAGED, store.load(Saved.class).state);
        assertFalse(Files.exists(path));
        store.saveWithBackup(new Saved());
        assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(backup));
        try (Stream<Path> paths = Files.list(folder)) {
            Path preserved = paths.filter(
                p -> p.getFileName()
                    .toString()
                    .startsWith("waypoints.json.bad-"))
                .findFirst()
                .get();
            assertArrayEquals(before, Files.readAllBytes(preserved));
        }
    }

    @Test
    void readFailurePartwayThroughIsNotSyntaxDamage() throws IOException {
        Path path = folder.resolve("waypoints.json");
        byte[] before = ORIGINAL.getBytes(StandardCharsets.UTF_8);
        Files.write(path, before);
        SafeFile.Result<Saved> read = SafeFile.read(path.toFile(), input -> {
            InputStream failing = new FilterInputStream(input) {

                private boolean read;

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (read) throw new IOException("Temporary read failure");
                    read = true;
                    return super.read(b, off, Math.min(len, 7));
                }
            };
            return JsonFile.decode(failing, Saved.class);
        });
        assertEquals(SafeFile.State.UNAVAILABLE, read.state);
        assertArrayEquals(before, Files.readAllBytes(path));
    }

    @Test
    void unavailableFileBlocksSavingUntilReadSucceeds() throws IOException {
        Path path = Files.createDirectory(folder.resolve("waypoints.json"));
        JsonFile store = new JsonFile(path.toFile());
        assertEquals(SafeFile.State.UNAVAILABLE, store.load(Saved.class).state);
        assertFalse(store.writable());
        assertThrows(IOException.class, () -> store.saveWithBackup(new Saved()));
        assertTrue(Files.isDirectory(path));
        Files.move(path, folder.resolve("unavailable"));
        Files.write(path, ORIGINAL.getBytes(StandardCharsets.UTF_8));
        Saved saved = store.load(Saved.class).value;
        store.saveWithBackup(saved);
        assertArrayEquals(
            ORIGINAL.getBytes(StandardCharsets.UTF_8),
            Files.readAllBytes(folder.resolve("waypoints.json.bak")));
    }

    @Test
    void presetsRetryAfterBackupFails() throws IOException {
        Path path = folder.resolve("waypoint_presets.json");
        JsonFile store = new JsonFile(path.toFile());
        assertEquals(SafeFile.State.MISSING, store.load(Point[].class).state);
        Point point = new Point();
        point.name = "Mine";
        store.saveWithBackup(new Point[] { point });
        byte[] before = Files.readAllBytes(path);
        Path backup = Files.createDirectory(folder.resolve("waypoint_presets.json.bak"));
        point.name = "Farm";
        assertThrows(IOException.class, () -> store.saveWithBackup(new Point[] { point }));
        assertArrayEquals(before, Files.readAllBytes(path));
        Files.move(backup, folder.resolve("old"));
        store.saveWithBackup(new Point[] { point });
        assertEquals("Farm", store.load(Point[].class).value[0].name);
        assertArrayEquals(before, Files.readAllBytes(backup));
    }
}
