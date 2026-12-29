package WayFarMap.share;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The launcher must explicitly opt in, including when a developer prefers the file switch. */
public final class BlockTestMode {

    public static final String TOGGLE = "ToggleTest.properties";

    private BlockTestMode() {}

    public static boolean enabled(File gameDirectory, String mode) {
        if (Boolean.parseBoolean(mode)) return true;
        if (!"file".equalsIgnoreCase(mode)) return false;
        File toggle = new File(gameDirectory, "wayfarmap/Test/" + TOGGLE);
        if (!toggle.isFile()) return false;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(toggle.toPath(), StandardCharsets.UTF_8)) {
            properties.load(reader);
            return Boolean.parseBoolean(
                properties.getProperty("test", "")
                    .trim());
        } catch (IOException | IllegalArgumentException e) {
            Logger.getLogger(BlockTestMode.class.getName())
                .log(Level.WARNING, "Cannot read " + toggle, e);
            return false;
        }
    }
}
