package WayFarMap.share;

import java.io.File;

import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.config.Configuration;

import WayFarMap.WayFarMap;

/**
 * The server's own settings, in the world's folder: {@code <world>/wayfarmap/configs.cfg}. Only the server reads them
 * (in single player, the game's own server); players' settings stay in the game's config.
 */
public final class ServerConfig {

    private static final String FILE = "configs.cfg";
    private static final String CATEGORY = "map";

    /** Every player's map goes into one shared map, whatever their team. Waypoints stay per team. */
    public static boolean shareMapWithEveryone;
    /** When the shared map is first used, the maps teams gathered before are copied into it. */
    public static boolean mergeTeamMapsIntoShared = true;

    private static boolean loaded;

    private ServerConfig() {}

    /** Reads the file once per world, writing it with the defaults the first time. */
    public static void load() {
        if (loaded) {
            return;
        }
        File root = DimensionManager.getCurrentSaveRootDirectory();
        if (root == null) {
            return;
        }
        loaded = true;
        File file = new File(new File(root, "wayfarmap"), FILE);
        try {
            Configuration config = new Configuration(file);
            config.load();
            config.addCustomCategoryComment(
                CATEGORY,
                "Wayfarer's Map: settings of this server (world), not of players");
            shareMapWithEveryone = config.getBoolean(
                "shareMapWithEveryone",
                CATEGORY,
                false,
                "Share the map with every player on the server, whatever their ServerUtilities team (or with none). "
                    + "Only the map: waypoints shared with the team stay within the team.");
            mergeTeamMapsIntoShared = config.getBoolean(
                "mergeTeamMapsIntoShared",
                CATEGORY,
                true,
                "With shareMapWithEveryone on: copy the maps teams gathered before into the shared map, so nothing "
                    + "explored goes missing. Each team's map is copied once; the team maps themselves are kept.");
            if (config.hasChanged()) {
                config.save();
            }
            WayFarMap.LOG.info(
                "Server settings from {}: shareMapWithEveryone={}, mergeTeamMapsIntoShared={}",
                file,
                shareMapWithEveryone,
                mergeTeamMapsIntoShared);
        } catch (RuntimeException e) {
            WayFarMap.LOG.warn("Could not read the server settings " + file, e);
        }
    }

    /** Forgets them (server stopping): the next world reads its own. */
    public static void reset() {
        loaded = false;
        shareMapWithEveryone = false;
        mergeTeamMapsIntoShared = true;
    }
}
