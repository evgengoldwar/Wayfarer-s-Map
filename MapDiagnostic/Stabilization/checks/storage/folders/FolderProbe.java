package WayFarMap.client.map;

import java.io.File;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import net.minecraft.client.Minecraft;

/** Resolve with MapFolders and verify the same region coordinate in twelve independent directories. */
public final class FolderProbe {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory(new File(args[0]).toPath(), "accounts-").toFile();
        for (boolean read : new boolean[] { false, true }) {
            Set<File> folders = new HashSet<>();
            int count = 0;
            for (String host : new String[] { "one.example:25565", "one.example:25566", "two.example:25565" }) {
                for (int user = 1; user <= 2; user++) {
                    Minecraft mc = new Minecraft(host, new UUID(0, user).toString());
                    File account = MapFolders.account(mc, root);
                    if (account == null || !MapFolders.migrate(mc, root, account)) throw new AssertionError(host);
                    for (int dimension : new int[] { -1, 0 }) {
                        File folder = new File(account, "dim" + dimension);
                        if (!folders.add(folder.getCanonicalFile())) throw new AssertionError("Reused " + folder);
                        File image = MapRegion.getFile(folder, -2, 1);
                        int color = 0xff225500 | ++count;
                        if (read) {
                            if (MapRegion.read(image, -2, 1).getPixel(0, 0) != color) throw new AssertionError(image);
                        } else {
                            MapRegion r = new MapRegion(-2, 1);
                            r.setPixel(0, 0, color);
                            MapRegion.write(image, r.snapshotForSave(), new MapRegion.IoTrace());
                        }
                    }
                }
            }
            if (count != 12) throw new AssertionError(count);
        }
        System.out.println("OK 3 server addresses x 2 account UUIDs x 2 dimensions");
    }
}
