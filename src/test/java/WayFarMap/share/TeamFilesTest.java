package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.io.SafeFile;
import WayFarMap.share.TeamFiles.StoredChunk;
import WayFarMap.share.TeamFiles.StoredRegion;

class TeamFilesTest {

    private static final int MAP_MAGIC = 0x57464D54, WAYPOINT_MAGIC = 0x57465750;
    private static final UUID OWNER = new UUID(7, 11);

    @TempDir
    File folder;

    private static StoredChunk chunk() {
        ChunkRecord record = new ChunkRecord();
        record.chunkX = -2;
        record.chunkZ = 1;
        record.layer = -1;
        record.time = 123;
        record.colors[4] = 0xFF0099AA;
        record.extra[42] = 92;
        record.biomes = new byte[ChunkRecord.AREA];
        record.biomes[17] = 3;
        return new StoredChunk(record, OWNER, 456);
    }

    private static byte[] region(int magic, int version, int count) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(magic);
            out.writeInt(version);
            out.writeLong(456);
            out.writeInt(count);
            out.writeLong(OWNER.getMostSignificantBits());
            out.writeLong(OWNER.getLeastSignificantBits());
            if (version >= 2) {
                out.writeLong(456);
            }
            chunk().record.write(out);
        }
        return bytes.toByteArray();
    }

    private static void assertPreserved(File file, byte[] original) throws IOException {
        File[] copies = file.getParentFile()
            .listFiles((dir, name) -> name.startsWith(file.getName() + ".bad-"));
        assertNotNull(copies);
        assertEquals(1, copies.length);
        assertArrayEquals(original, Files.readAllBytes(copies[0].toPath()));
    }

    @Test
    void regionRoundTripAndLegacyTime() throws IOException {
        File file = new File(folder, "region.bin");
        StoredChunk saved = chunk();
        TeamFiles.writeRegion(file, 456, Collections.singleton(saved));
        byte[] original = Files.readAllBytes(file.toPath());
        assertEquals(456, TeamFiles.readNewest(file));
        StoredRegion data = TeamFiles.readRegion(file);
        assertEquals(456, data.newest);
        StoredChunk restored = data.chunks.get(62);
        assertEquals(OWNER, restored.author);
        assertEquals(456, restored.received);
        assertEquals(123, restored.record.time);
        assertArrayEquals(saved.record.colors, restored.record.colors);
        assertArrayEquals(saved.record.extra, restored.record.extra);
        assertArrayEquals(saved.record.biomes, restored.record.biomes);
        assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        byte[] legacy = region(MAP_MAGIC, 1, 1);
        Files.write(file.toPath(), legacy);
        assertEquals(123, TeamFiles.readRegion(file).chunks.get(62).received);
        assertArrayEquals(legacy, Files.readAllBytes(file.toPath()));
    }

    @Test
    void preserveDamageBeforeStartingAnEmptyRegion() throws IOException {
        byte[] valid = region(MAP_MAGIC, 2, 1);
        byte[][] cases = { region(0, 2, 1), region(MAP_MAGIC, 2, 1025), region(MAP_MAGIC, 2, -1),
            region(MAP_MAGIC, 2, 2), Arrays.copyOf(valid, valid.length - 1), Arrays.copyOf(valid, valid.length / 2) };
        for (int i = 0; i < cases.length; i++) {
            File file = new File(folder, "region" + i + ".bin");
            Files.write(file.toPath(), cases[i]);
            assertTrue(TeamFiles.readRegion(file).chunks.isEmpty());
            TeamFiles.writeRegion(file, 456, Collections.singleton(chunk()));
            assertPreserved(file, cases[i]);
        }
    }

    @Test
    void unavailableFileCannotBeUsedForUploadsAndCanBeReadAgain() throws IOException {
        File file = new File(folder, "region.bin");
        byte[] future = region(MAP_MAGIC, 3, 1);
        Files.write(file.toPath(), future);
        assertNull(TeamFiles.readRegion(file));
        assertArrayEquals(future, Files.readAllBytes(file.toPath()));

        byte[] valid = region(MAP_MAGIC, 2, 1);
        Files.write(file.toPath(), valid);
        StoredRegion interrupted = TeamFiles.load(file, stream -> {
            TeamFiles.decodeRegion(stream);
            throw new IOException("Temporary read failure");
        }, StoredRegion::new);
        assertNull(interrupted);
        assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
        assertEquals(1, TeamFiles.readRegion(file).chunks.size());
    }

    @Test
    void teamWaypointFailureKeepsThePreviousFileAndAllowsRetry() throws IOException {
        File file = new File(folder, "waypoints.bin");
        SharedWaypoint waypoint = new SharedWaypoint();
        waypoint.owner = OWNER;
        waypoint.id = new UUID(24, 42);
        waypoint.name = "Home";
        TeamFiles.writeWaypoints(file, Collections.singleton(waypoint));
        byte[] valid = Files.readAllBytes(file.toPath());
        waypoint.name = new String(new char[70000]).replace('\0', 'a');
        assertThrows(IOException.class, () -> TeamFiles.writeWaypoints(file, Collections.singleton(waypoint)));
        assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
        assertEquals(
            "Home",
            TeamFiles.readWaypoints(file)
                .get(waypoint.id).name);
        waypoint.name = "Changed";
        TeamFiles.writeWaypoints(file, Collections.singleton(waypoint));
        assertTrue(
            waypoint.sameAs(
                TeamFiles.readWaypoints(file)
                    .get(waypoint.id)));
        byte[] truncated = Arrays.copyOf(valid, valid.length - 1);
        Files.write(file.toPath(), truncated);
        assertTrue(
            TeamFiles.readWaypoints(file)
                .isEmpty());
        assertPreserved(file, truncated);
    }

    @Test
    void doNotReplaceNewerTeamWaypoints() throws IOException {
        File file = new File(folder, "waypoints.bin");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(WAYPOINT_MAGIC);
            out.writeInt(2);
        }
        Files.write(file.toPath(), bytes.toByteArray());
        assertNull(TeamFiles.readWaypoints(file));
        assertArrayEquals(bytes.toByteArray(), Files.readAllBytes(file.toPath()));
    }

    @Test
    void distinguishMalformedPlayerNbtFromReadFailures() {
        ByteArrayInputStream malformed = new ByteArrayInputStream(new byte[] { 10, 0, 0 });
        assertThrows(
            SafeFile.Damaged.class,
            () -> TeamFiles.players(malformed, input -> { throw new IOException("invalid NBT type"); }));

        IOException unavailable = new IOException("temporary disk failure");
        InputStream broken = new InputStream() {

            private boolean first = true;

            @Override
            public int read() throws IOException {
                if (!first) throw unavailable;
                first = false;
                return 10;
            }
        };
        IOException failure = assertThrows(IOException.class, () -> TeamFiles.players(broken, input -> {
            input.read();
            return input.read();
        }));
        assertSame(unavailable, failure);
    }
}
