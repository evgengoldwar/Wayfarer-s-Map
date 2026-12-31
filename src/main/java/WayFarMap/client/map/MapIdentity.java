package WayFarMap.client.map;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import WayFarMap.io.SafeFile;

/** The local map, not the player account, determines what has already been downloaded. */
final class MapIdentity {

    private static final Logger LOG = Logger.getLogger(MapIdentity.class.getName());

    private MapIdentity() {}

    static UUID load(File folder) {
        File file = new File(folder, "team-map-id.dat");
        SafeFile.Result<UUID> read = SafeFile.read(file, stream -> {
            DataInputStream input = new DataInputStream(stream);
            UUID id = new UUID(input.readLong(), input.readLong());
            if (input.read() != -1) throw new IOException("Unknown map ID format");
            return id;
        });
        if (read.state == SafeFile.State.OK) return read.value;
        UUID id = UUID.randomUUID();
        if (read.state == SafeFile.State.MISSING || read.state == SafeFile.State.DAMAGED && SafeFile.setAside(file)) {
            try {
                SafeFile.replace(file, stream -> {
                    DataOutputStream output = new DataOutputStream(stream);
                    output.writeLong(id.getMostSignificantBits());
                    output.writeLong(id.getLeastSignificantBits());
                });
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Using a temporary map ID, could not save " + file, e);
            }
        } else {
            LOG.log(Level.WARNING, "Using a temporary map ID, could not read " + file, read.error);
        }
        return id;
    }
}
