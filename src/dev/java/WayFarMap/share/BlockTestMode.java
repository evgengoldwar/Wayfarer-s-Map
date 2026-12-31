package WayFarMap.share;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The launcher must explicitly opt in, including when a developer prefers the file switch. */
public final class BlockTestMode {

    public static final String TOGGLE = "ToggleTest.properties";

    public static final String WORLD = "__wayfarmap_allblocks_81b286f0__";
    public static final String MARKER = ".created-by-wayfarmap-allblocks";

    private BlockTestMode() {}

    /** Check the save itself. A displayed world name can also belong to a normal save. */
    public static boolean owns(File world) {
        return world != null && WORLD.equals(world.getName())
            && Files.isDirectory(world.toPath(), LinkOption.NOFOLLOW_LINKS)
            && Files.isRegularFile(new File(world, MARKER).toPath(), LinkOption.NOFOLLOW_LINKS);
    }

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
