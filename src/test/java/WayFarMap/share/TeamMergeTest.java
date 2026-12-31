package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.share.TeamFiles.StoredChunk;

class TeamMergeTest {

    @TempDir
    File root;

    private void save(File file, int x, long time) throws IOException {
        ChunkRecord record = new ChunkRecord();
        record.chunkX = x;
        record.time = time;
        record.layer = -1;
        TeamFiles.writeRegion(file, time, Collections.singleton(new StoredChunk(record, UUID.randomUUID(), time)));
    }

    @Test
    void incompleteTeamRestartsWithoutRewritingCommittedRegions() throws IOException {
        File shared = new File(root, "everyone");
        File marker = new File(shared, "merged-teams.txt");
        String a = "dim-1/surface/r.0.0.bin", b = "dim-1/surface/r.1.0.bin";
        File first = new File(root, "red/" + a), second = new File(root, "red/" + b);
        save(first, 0, 100);
        save(second, 32, 500);
        TeamMerge.copyRegion(first, new File(shared, a));
        byte[] committed = Files.readAllBytes(new File(shared, a).toPath());
        assertFalse(marker.exists());

        // An unavailable second source must not count as a successful restart.
        byte[] complete = Files.readAllBytes(second.toPath());
        Files.write(second.toPath(), new byte[] { 1 });
        TeamMerge.run(shared);
        assertFalse(marker.exists());

        Files.write(second.toPath(), complete);
        TeamMerge.run(shared);
        assertEquals(Collections.singletonList("red"), Files.readAllLines(marker.toPath(), StandardCharsets.UTF_8));
        assertArrayEquals(committed, Files.readAllBytes(new File(shared, a).toPath()));
        assertEquals(500, TeamFiles.readRegion(new File(shared, b)).chunks.get(0).record.time);
        save(second, 32, 900);
        TeamMerge.run(shared);
        assertEquals(500, TeamFiles.readRegion(new File(shared, b)).chunks.get(0).record.time);
    }
}
