package WayFarMap.client.waypoint;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.client.Minecraft;

import WayFarMap.client.ClientJson;

/**
 * Presets of quick waypoints: the look of a waypoint (name, icon, outline, beam, group) kept to put down again with a
 * click on the map, only where it is new (ore veins, miners). The same in every world, saved to
 * {@code wayfarmap/waypoint_presets.json}.
 */
public final class WaypointPresets {

    public static final WaypointPresets INSTANCE = new WaypointPresets();

    private final List<Waypoint> presets = new ArrayList<>();
    private ClientJson store;
    private boolean unsaved;
    private long retryAt;

    private WaypointPresets() {}

    /** The presets, in their order; read from the file on first use. */
    public List<Waypoint> all() {
        if (store == null) {
            File directory = new File(Minecraft.getMinecraft().mcDataDir, "wayfarmap");
            store = new ClientJson(new File(directory, "waypoint_presets.json"));
        }
        if (store.shouldRead()) {
            Waypoint[] read = store.load(Waypoint[].class);
            if (read != null) {
                int index = 0;
                for (Waypoint preset : read) {
                    if (preset != null) {
                        if (preset.name == null) preset.name = "";
                        presets.add(index++, preset);
                    }
                }
            }
        }
        if (unsaved && store.writable() && System.currentTimeMillis() >= retryAt) {
            save();
        }
        return Collections.unmodifiableList(presets);
    }

    /** Adds the preset at the end, or keeps the change made to one already there; saves. */
    public void put(Waypoint preset) {
        all();
        if (!presets.contains(preset)) {
            presets.add(preset);
        }
        save();
    }

    public void remove(Waypoint preset) {
        all();
        presets.remove(preset);
        save();
    }

    private void save() {
        unsaved = !store.saveWithBackup(presets);
        if (unsaved) retryAt = System.currentTimeMillis() + 5000;
    }

    /**
     * Puts down a waypoint of the preset at the block, in the dimension: its look, name and group, the player's own and
     * shown; shared with the team if its group shares its new ones. Returns it.
     */
    public static Waypoint place(Waypoint preset, int x, int y, int z, int dimension) {
        Waypoint waypoint = preset.copy();
        waypoint.x = x;
        waypoint.y = y;
        waypoint.z = z;
        waypoint.dimension = dimension;
        waypoint.enabled = true;
        waypoint.death = false;
        waypoint.diedAt = 0;
        waypoint.makeOwn();
        if (waypoint.name == null || waypoint.name.trim()
            .isEmpty()) {
            waypoint.name = x + ", " + y + ", " + z;
        }
        WaypointManager manager = WaypointManager.INSTANCE;
        if (waypoint.group != null) {
            // The group the preset puts its waypoints in, made in this world if it isn't there yet.
            WaypointGroup group = manager.createGroup(waypoint.group);
            waypoint.group = group.name;
            if (group.shareNew && TeamWaypoints.INSTANCE.isAvailable()) {
                WaypointManager.setShared(waypoint, true);
            }
        }
        manager.addWaypoint(waypoint);
        return waypoint;
    }
}
