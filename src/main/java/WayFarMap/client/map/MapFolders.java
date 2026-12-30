package WayFarMap.client.map;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.integrated.IntegratedServer;

import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;

/** Resolves per-account map folders and migrates older single-player layouts before opening a map. */
final class MapFolders {

    private MapFolders() {}

    /** A link in any layer, even an intermediate caves/ or dimN/, can redirect a delete or upload to another world. */
    static boolean unlinkedLayer(File world, File layer) {
        Path root = world.toPath()
            .toAbsolutePath()
            .normalize();
        Path path = layer.toPath()
            .toAbsolutePath()
            .normalize();
        return path.startsWith(root) && SafeFile.unlinked(layer);
    }

    static File account(Minecraft mc, File root) {
        File world = new File(root, getWorldFolder(mc));
        if (!unlinkedLayer(root, world)) return null;
        File account = accountDirectory(mc, world);
        return unlinkedLayer(root, account) ? account : null;
    }

    /** The caller finishes pending saves before any existing account files are moved. */
    static boolean migrate(Minecraft mc, File root, File directory) {
        if (!unlinkedLayer(root, directory)) return false;
        migrateOldSingleplayerFolder(mc, root, directory);
        return checkSameWorld(mc, directory);
    }

    private static String getWorldFolder(Minecraft mc) {
        IntegratedServer server = mc.getIntegratedServer();
        if (mc.isSingleplayer() && server != null) {
            return "singleplayer" + File.separator + worldFolderName(server.getFolderName());
        }
        ServerData serverData = mc.func_147104_D(); // getCurrentServerData
        String address = serverData != null && serverData.serverIP != null ? serverData.serverIP : "unknown";
        return "multiplayer" + File.separator + sanitize(address);
    }

    private static final String ACCOUNT_PREFIX = "player-";

    /**
     * Each account has its own map and waypoints: several accounts playing from the same game folder (two
     * players on one computer, or one launcher instance) must not see what the other explored. Maps saved before
     * this, directly in the world folder, go to the first account that plays there.
     */
    private static File accountDirectory(Minecraft mc, File worldFolder) {
        String id = mc.getSession()
            .getPlayerID();
        if (id == null || id.isEmpty()) {
            id = mc.getSession()
                .getUsername();
        }
        File account = new File(worldFolder, ACCOUNT_PREFIX + sanitize(id));
        if (SafeFile.unlinked(account) && !account.exists()) {
            File[] legacy = worldFolder.listFiles(
                file -> !Files.isSymbolicLink(file.toPath()) && !file.getName()
                    .startsWith(ACCOUNT_PREFIX));
            if (legacy != null && legacy.length > 0 && account.mkdirs()) {
                for (File file : legacy) {
                    if (!file.renameTo(new File(account, file.getName()))) {
                        WayFarMap.LOG.warn("Could not move {} into {}", file, account);
                    }
                }
                WayFarMap.LOG.info("Moved the map saved before per-account maps to {}", account);
            }
        }
        return account;
    }

    private static final String WORLD_FILE = "world.txt";

    /**
     * A single player world deleted and made again under the same name gets the same save folder, so it would show
     * the old world's map: the seed is saved with the map, and a map of another seed is put aside (not deleted).
     */
    private static boolean checkSameWorld(Minecraft mc, File directory) {
        if (!mc.isSingleplayer()) {
            return true;
        }
        IntegratedServer server = mc.getIntegratedServer();
        String seed = server == null ? null : currentSeed(server);
        return seed != null && ensureSeed(directory, seed);
    }

    /** Do not start the scanners or open the previous account's waypoints until the directory is safe. */
    static boolean ensureSeed(File directory, String seed) {
        if (!SafeFile.unlinked(directory)) return false;
        File file = new File(directory, WORLD_FILE);
        try {
            if (!Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > 128) {
                    throw new IOException("Cannot check map seed " + file);
                }
                String saved = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                if (seed.equals(saved)) {
                    return true;
                }
                if (saved.isEmpty()) {
                    throw new IOException("Empty map seed " + file);
                }
                File aside = new File(
                    directory.getParentFile(),
                    directory.getName() + "-seed" + sanitize(saved) + "-" + System.currentTimeMillis());
                if (!Files.notExists(aside.toPath(), LinkOption.NOFOLLOW_LINKS) || !directory.renameTo(aside)) {
                    throw new IOException("Could not move previous world's map to " + aside);
                }
                BiomePalette.clear();
                WayFarMap.LOG.info("The map in {} is of another world (seed {}), moved to {}", directory, saved, aside);
            }
            SafeFile.replace(file, out -> out.write(seed.getBytes(StandardCharsets.UTF_8)));
            return true;
        } catch (IOException | SecurityException e) {
            WayFarMap.LOG.warn("Deferring map load until the world can be identified in " + directory, e);
            return false;
        }
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /**
     * The map folder of a single player world has the same name as the world's folder in {@code saves}, as Minecraft
     * and other mods (Server Utilities backups) name it: "A B" and "A_B", or worlds named in Chinese, are other
     * worlds and must not share a map. Minecraft already made the name safe for the file system when the world was
     * made; only a name that could leave the {@code singleplayer} folder is changed.
     */
    static String worldFolderName(String folderName) {
        if (folderName == null || folderName.trim()
            .isEmpty() || folderName.equals(".") || folderName.equals("..")) {
            return "_";
        }
        StringBuilder name = new StringBuilder(folderName.length());
        for (int i = 0; i < folderName.length(); i++) {
            char c = folderName.charAt(i);
            name.append(c < 32 || "/\\:*?\"<>|".indexOf(c) >= 0 ? '_' : c);
        }
        return name.toString();
    }

    /**
     * Maps of single player worlds were saved under a name with every character other than {@code a-z A-Z 0-9 . _ -}
     * made {@code _}. This account's map there is moved to the folder named as in {@code saves}, the first time the
     * world is played after the change. Several worlds could have shared that old folder: only a map of this world's
     * seed is taken, the one in use there, or else the newest one put aside by {@link #checkSameWorld}. The 3D
     * pictures cache is moved with it.
     */
    private static void migrateOldSingleplayerFolder(Minecraft mc, File root, File account) {
        IntegratedServer server = mc.getIntegratedServer();
        if (!mc.isSingleplayer() || server == null || account.exists()) {
            return;
        }
        String oldName = sanitize(server.getFolderName());
        File newWorld = account.getParentFile();
        File oldWorld = new File(new File(root, "singleplayer"), oldName);
        if (oldName.equals(newWorld.getName()) || !unlinkedLayer(root, oldWorld) || !oldWorld.isDirectory()) {
            return;
        }
        // Maps saved before per-account maps, directly in the old folder, go to an account first.
        File oldAccount = accountDirectory(mc, oldWorld);
        String seed = currentSeed(server);
        File source = null;
        if (unlinkedLayer(root, oldAccount) && oldAccount.isDirectory()) {
            String saved = savedSeed(oldAccount);
            if (saved == null || seed == null || saved.equals(seed)) {
                source = oldAccount;
            }
        }
        if (source == null && seed != null) {
            // Put aside when another world of the same old name was played: <account>-seed<seed>-<time>.
            String prefix = oldAccount.getName() + "-seed" + sanitize(seed) + "-";
            File[] aside = oldWorld.listFiles(
                file -> Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.getName()
                    .startsWith(prefix));
            long newest = Long.MIN_VALUE;
            if (aside != null) {
                for (File file : aside) {
                    long time;
                    try {
                        time = Long.parseLong(
                            file.getName()
                                .substring(prefix.length()));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    if (time > newest) {
                        newest = time;
                        source = file;
                    }
                }
            }
        }
        if (source == null) {
            return;
        }
        if (!newWorld.isDirectory() && !newWorld.mkdirs()) {
            WayFarMap.LOG.warn("Could not make {} to move the map of {} into", newWorld, source);
            return;
        }
        if (!source.renameTo(account)) {
            WayFarMap.LOG.warn("Could not move the map in {} to {}", source, account);
            return;
        }
        WayFarMap.LOG.info("Moved the map in {} to {}, named as the world's folder in saves", source, account);
        File cache = new File(new File(root, "cache"), "singleplayer");
        File oldCache = new File(new File(cache, oldName), source.getName());
        File newCache = new File(new File(cache, newWorld.getName()), account.getName());
        if (unlinkedLayer(root, oldCache) && unlinkedLayer(root, newCache)
            && oldCache.isDirectory()
            && !newCache.exists()) {
            newCache.getParentFile()
                .mkdirs();
            if (!oldCache.renameTo(newCache)) {
                WayFarMap.LOG.warn("Could not move the 3D map cache {} to {}", oldCache, newCache);
            }
            deleteIfEmpty(oldCache.getParentFile());
        }
        deleteIfEmpty(oldWorld);
    }

    private static void deleteIfEmpty(File directory) {
        String[] files = directory.list();
        if (files != null && files.length == 0 && !directory.delete()) {
            WayFarMap.LOG.warn("Could not delete the empty folder {}", directory);
        }
    }

    private static String currentSeed(IntegratedServer server) {
        if (server.worldServers == null || server.worldServers.length == 0 || server.worldServers[0] == null) {
            return null;
        }
        return String.valueOf(server.worldServers[0].getSeed());
    }

    /** The seed saved with a map by {@link #checkSameWorld}, null if none. */
    private static String savedSeed(File directory) {
        File file = new File(directory, WORLD_FILE);
        if (!file.isFile()) {
            return null;
        }
        try {
            String saved = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
            return saved.isEmpty() ? null : saved;
        } catch (IOException e) {
            WayFarMap.LOG.warn("Could not read {}", file, e);
            return null;
        }
    }
}
