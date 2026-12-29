package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockTestModeTest {

    @Test
    void fileSwitchRequiresExplicitOptInAndNeverCreatesFiles(@TempDir File game) throws IOException {
        File toggle = new File(game, "wayfarmap/Test/ToggleTest.properties");
        assertFalse(BlockTestMode.enabled(game, null));
        assertFalse(BlockTestMode.enabled(game, "file"));
        assertTrue(BlockTestMode.enabled(game, "true"));
        assertFalse(new File(game, "wayfarmap").exists());
        Files.createDirectories(
            toggle.getParentFile()
                .toPath());
        byte[] source = "test=true\n".getBytes(StandardCharsets.UTF_8);
        Files.write(toggle.toPath(), source);
        assertFalse(BlockTestMode.enabled(game, null));
        assertFalse(BlockTestMode.enabled(game, "false"));
        assertTrue(BlockTestMode.enabled(game, "file"));
        assertArrayEquals(source, Files.readAllBytes(toggle.toPath()));
        Files.write(toggle.toPath(), "test=false\n".getBytes(StandardCharsets.UTF_8));
        assertFalse(BlockTestMode.enabled(game, "file"));
    }
}
