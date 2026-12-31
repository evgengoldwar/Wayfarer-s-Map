package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import net.minecraft.command.WrongUsageException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StressToolsTest {

    @TempDir
    Path game;

    @Test
    void malformedToggleNeverEnablesFileMode() throws IOException {
        Path toggle = Files.createDirectories(game.resolve("wayfarmap/Test"))
            .resolve(BlockTestMode.TOGGLE);
        Files.write(toggle, "test=true\ninvalid=\\u12ZZ".getBytes(StandardCharsets.UTF_8));
        assertFalse(BlockTestMode.enabled(game.toFile(), "file"));
        assertTrue(BlockTestMode.enabled(game.toFile(), "true"));
        assertFalse(BlockTestMode.enabled(game.toFile(), "false"));
    }

    @Test
    void writesRequireTheDisposableWorldOrExplicitDevelopmentType() throws IOException {
        Path normal = Files.createDirectory(game.resolve("normal"));
        Path reserved = Files.createDirectory(game.resolve(BlockTestMode.WORLD));
        Files.createFile(normal.resolve(BlockTestMode.MARKER));
        assertThrows(WrongUsageException.class, () -> StressTools.checkWorld(normal.toFile(), "flat", 0));
        assertThrows(WrongUsageException.class, () -> StressTools.checkWorld(reserved.toFile(), "flat", 0));
        Files.createFile(reserved.resolve(BlockTestMode.MARKER));
        StressTools.checkWorld(reserved.toFile(), "flat", 0);
        StressTools.checkWorld(normal.toFile(), "wfm_allblocks", 0);
        assertThrows(WrongUsageException.class, () -> StressTools.checkWorld(reserved.toFile(), "flat", -1));
    }

    @Test
    void emptySelectionAndInvalidBoundsAreRejectedBeforeClearingChunks() {
        assertThrows(WrongUsageException.class, () -> StressTools.gridWidth(0));
        assertEquals(1, StressTools.gridWidth(256));
        assertEquals(2, StressTools.gridWidth(257));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(0, 0, 0, 1));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(0, 0, 1, 33));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(Integer.MAX_VALUE, 0, 1, 1));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(0, Integer.MIN_VALUE, 1, 1));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(-1875000, 0, 1, 1));
        assertThrows(WrongUsageException.class, () -> StressTools.checkArea(0, 1874999, 1, 1));
        StressTools.checkArea(-1874999, 1874998, 1, 1);
    }
}
