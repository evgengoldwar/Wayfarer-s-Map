package WayFarMap.client.waypoint;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import WayFarMap.Config;
import WayFarMap.WayFarMap;
import WayFarMap.client.ClientJson;
import WayFarMap.io.SafeFile;

/**
 * Waypoints and groups of the current world or server, saved to {@code waypoints.json}. Teammates' shared waypoints
 * are kept among them (see {@link TeamWaypoints}), each marked with its owner; every save tells the server what
 * changed in the player's own shared ones.
 */
public class WaypointManager {

    public static final WaypointManager INSTANCE = new WaypointManager();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
        .create();

    /** On-disk format. */
    private static class Data {

        List<WaypointGroup> groups = new ArrayList<>();
        List<Waypoint> waypoints = new ArrayList<>();
        boolean ungroupedVisible = true;
    }

    private ClientJson store;
    private boolean unsaved;
    private long retryAt;
    private Data data = new Data();
    /** Goes up each time waypoints are loaded, so the death group's name is checked against the language again. */
    private int loads;
    /** Goes up when teammates' waypoints change, so an open list knows to show them anew. */
    private int teamRevision;

    private WaypointManager() {}

    public boolean isLoaded() {
        return store != null && store.writable();
    }

    public void load(File worldDirectory) {
        File file = new File(worldDirectory, "waypoints.json");
        if (store != null && store.targets(file)) {
            return;
        }
        unload();
        store = new ClientJson(file);
        read();
    }

    private void read() {
        Data loaded = store.load(Data.class);
        if (!store.writable()) {
            return;
        }
        loads++;
        if (loaded != null) {
            // Waypoints placed while the disk was unavailable have not been saved or shared yet.
            Data pending = data;
            data = loaded;
            if (data.groups == null) data.groups = new ArrayList<>();
            if (data.waypoints == null) data.waypoints = new ArrayList<>();
            data.groups.removeIf(g -> g == null || g.name == null);
            data.waypoints.removeIf(w -> w == null);
            for (Waypoint waypoint : data.waypoints) {
                if (waypoint.name == null) waypoint.name = "";
                if (waypoint.group != null && getGroup(waypoint.group) == null) waypoint.group = null;
            }
            for (WaypointGroup group : pending.groups) {
                if (getGroup(group.name) == null) data.groups.add(group);
            }
            data.waypoints.addAll(pending.waypoints);
        }
        if (unsaved) save();
    }

    /** Retry from the client tick. Never send an empty team list while the file is unavailable. */
    public void retry() {
        if (store == null) return;
        if (store.shouldRead()) {
            read();
        } else if (unsaved && store.writable() && System.currentTimeMillis() >= retryAt) {
            save();
        }
    }

    public void unload() {
        if (unsaved && isLoaded()) save();
        store = null;
        unsaved = false;
        data = new Data();
    }

    public void save() {
        if (store == null) return;
        unsaved = !store.saveWithBackup(data);
        if (unsaved) {
            retryAt = System.currentTimeMillis() + 5000;
        } else {
            TeamWaypoints.INSTANCE.localChanged();
        }
    }

    public List<Waypoint> getWaypoints() {
        return Collections.unmodifiableList(data.waypoints);
    }

    public List<WaypointGroup> getGroups() {
        return Collections.unmodifiableList(data.groups);
    }

    public WaypointGroup getGroup(String name) {
        if (name == null) {
            return null;
        }
        for (WaypointGroup group : data.groups) {
            if (group.name.equals(name)) {
                return group;
            }
        }
        return null;
    }

    public List<Waypoint> getWaypointsInGroup(String group) {
        List<Waypoint> result = new ArrayList<>();
        for (Waypoint waypoint : data.waypoints) {
            if (group == null ? waypoint.group == null : group.equals(waypoint.group)) {
                result.add(waypoint);
            }
        }
        return result;
    }

    /** Whether the waypoint should be drawn: it and its group are both enabled. */
    public boolean isVisible(Waypoint waypoint) {
        return waypoint.enabled && isGroupVisible(waypoint);
    }

    /** Whether the waypoint's group (or the ungrouped ones) is shown. */
    private boolean isGroupVisible(Waypoint waypoint) {
        if (waypoint.group == null) {
            return data.ungroupedVisible;
        }
        WaypointGroup group = getGroup(waypoint.group);
        return group == null || group.visible;
    }

    /** Waypoints to draw in the given dimension. */
    public List<Waypoint> getVisibleWaypoints(int dimension) {
        List<Waypoint> result = new ArrayList<>();
        for (Waypoint waypoint : data.waypoints) {
            if (waypoint.dimension == dimension && isVisible(waypoint)) {
                result.add(waypoint);
            }
        }
        return result;
    }

    /**
     * Waypoints for the world map in the given dimension: disabled ones too (the map draws them faded, so they can
     * be turned on again from it), but not those of hidden groups.
     */
    public List<Waypoint> getMapWaypoints(int dimension) {
        List<Waypoint> result = new ArrayList<>();
        for (Waypoint waypoint : data.waypoints) {
            if (waypoint.dimension == dimension && isGroupVisible(waypoint)) {
                result.add(waypoint);
            }
        }
        return result;
    }

    public boolean isUngroupedVisible() {
        return data.ungroupedVisible;
    }

    public void setUngroupedVisible(boolean visible) {
        data.ungroupedVisible = visible;
        save();
    }

    public void setGroupVisible(WaypointGroup group, boolean visible) {
        group.visible = visible;
        save();
    }

    public void addWaypoint(Waypoint waypoint) {
        data.waypoints.add(waypoint);
        save();
    }

    /**
     * Writes the player's own waypoints and groups (not the teammates') to the file, as the waypoints file is kept;
     * returns how many waypoints, -1 if it could not be written.
     */
    public int exportTo(File target) {
        Data out = new Data();
        out.ungroupedVisible = data.ungroupedVisible;
        out.groups.addAll(data.groups);
        for (Waypoint waypoint : data.waypoints) {
            if (!waypoint.isForeign()) {
                out.waypoints.add(waypoint);
            }
        }
        try {
            SafeFile.replace(target, stream -> {
                try (Writer writer = new OutputStreamWriter(stream, StandardCharsets.UTF_8)) {
                    GSON.toJson(out, writer);
                }
            });
            return out.waypoints.size();
        } catch (Exception e) {
            WayFarMap.LOG.warn("Could not export waypoints to " + target, e);
            return -1;
        }
    }

    /**
     * Adds the waypoints of an exported file to this world's: those already here (same name, place and dimension)
     * are left out, missing groups are made. They come in not shared with the team (another server's team, or the
     * same waypoints shared twice). Returns {added, skipped}, or null if the file could not be read.
     */
    public int[] importFrom(File source) {
        Data in;
        try (Reader reader = new InputStreamReader(new FileInputStream(source), StandardCharsets.UTF_8)) {
            in = GSON.fromJson(reader, Data.class);
        } catch (Exception e) {
            WayFarMap.LOG.warn("Could not import waypoints from " + source, e);
            return null;
        }
        if (in == null || in.waypoints == null) {
            return null;
        }
        if (in.groups != null) {
            for (WaypointGroup group : in.groups) {
                if (group != null && group.name != null
                    && !group.name.trim()
                        .isEmpty()
                    && getGroup(group.name) == null) {
                    WaypointGroup made = new WaypointGroup(group.name.trim());
                    made.visible = group.visible;
                    made.incoming = group.incoming;
                    data.groups.add(made);
                }
            }
        }
        int added = 0, skipped = 0;
        for (Waypoint waypoint : in.waypoints) {
            if (waypoint == null || waypoint.isForeign()) {
                continue;
            }
            if (waypoint.name == null) {
                waypoint.name = "";
            }
            if (has(waypoint)) {
                skipped++;
                continue;
            }
            if (waypoint.group != null && getGroup(waypoint.group) == null) {
                waypoint.group = null;
            }
            waypoint.shareId = null;
            data.waypoints.add(waypoint);
            added++;
        }
        save();
        return new int[] { added, skipped };
    }

    /** Whether one of the player's own waypoints has this name, place and dimension. */
    private boolean has(Waypoint other) {
        for (Waypoint w : data.waypoints) {
            if (!w.isForeign() && w.x == other.x
                && w.y == other.y
                && w.z == other.z
                && w.dimension == other.dimension
                && w.name.equals(other.name)) {
                return true;
            }
        }
        return false;
    }

    /** Save the imported group and points together, including any still pending from a failed attempt. */
    public boolean saveImported(File worldDirectory, String group, Collection<Waypoint> waypoints) {
        if (!isLoaded() || !store.targets(new File(worldDirectory, "waypoints.json"))) {
            return false;
        }
        if (!waypoints.isEmpty()) {
            if (getGroup(group) == null) data.groups.add(new WaypointGroup(group));
            addWaypoints(waypoints);
        } else if (unsaved) {
            save();
        }
        return !unsaved;
    }

    /** Adds several waypoints with one save (waypoints copied from another map). */
    public void addWaypoints(Collection<Waypoint> waypoints) {
        data.waypoints.addAll(waypoints);
        save();
    }

    /**
     * Adds a death marker to the death group (created again if it was deleted), moves all death markers into it and
     * removes the oldest ones beyond {@code keep}. The death group of another language ({@code oldNames}: its name in
     * every language), left empty when the markers moved to the group of the current one, is removed.
     */
    public void addDeathWaypoint(Waypoint waypoint, String groupName, Set<String> oldNames, int keep) {
        String group = groupName.trim();
        if (getGroup(group) == null) {
            data.groups.add(new WaypointGroup(group));
        }
        waypoint.death = true;
        data.waypoints.add(waypoint);
        int deaths = 0;
        for (int i = data.waypoints.size() - 1; i >= 0; i--) {
            Waypoint other = data.waypoints.get(i);
            if (!other.death) {
                continue;
            }
            if (++deaths > keep) {
                data.waypoints.remove(i);
            } else {
                other.group = group;
            }
        }
        data.groups.removeIf(
            g -> !g.name.equals(group) && oldNames.contains(g.name.trim()) && getWaypointsInGroup(g.name).isEmpty());
        save();
    }

    public int getLoads() {
        return loads;
    }

    /**
     * Gives the death group the name it has in the current language ({@code name}): the death group under its name in
     * another language ({@code allNames}: its name in every language) is renamed, or merged into the group already
     * called so. Returns whether anything changed.
     */
    public boolean renameDeathGroup(String name, Set<String> allNames) {
        String target = name.trim();
        boolean changed = false;
        WaypointGroup current = getGroup(target);
        for (WaypointGroup group : new ArrayList<>(data.groups)) {
            if (group == current || !allNames.contains(group.name.trim())) {
                continue;
            }
            if (current == null) {
                // The first one found takes the new name, with its waypoints.
                for (Waypoint waypoint : data.waypoints) {
                    if (group.name.equals(waypoint.group)) {
                        waypoint.group = target;
                    }
                }
                group.name = target;
                current = group;
            } else {
                // Another language's one besides it: its waypoints move over, and it goes.
                for (Waypoint waypoint : data.waypoints) {
                    if (group.name.equals(waypoint.group)) {
                        waypoint.group = target;
                    }
                }
                data.groups.remove(group);
            }
            changed = true;
        }
        if (changed) {
            save();
        }
        return changed;
    }

    /** Death markers still named as in another language ({@code allNames}) take the name of the current one. */
    public void renameDeathMarkers(String name, Set<String> allNames) {
        boolean changed = false;
        for (Waypoint waypoint : data.waypoints) {
            if (waypoint.death && !waypoint.name.equals(name) && allNames.contains(waypoint.name.trim())) {
                waypoint.name = name;
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    /** Teammates' waypoints stay: only their owners remove them. */
    public void removeWaypoint(Waypoint waypoint) {
        if (!waypoint.isForeign()) {
            data.waypoints.remove(waypoint);
            save();
        }
    }

    public void removeWaypoints(Collection<Waypoint> waypoints) {
        data.waypoints.removeIf(waypoint -> !waypoint.isForeign() && waypoints.contains(waypoint));
        save();
    }

    // ---- Shared with the team ----

    /** Shares the player's own waypoint with the team, or stops sharing it; call {@link #waypointChanged} after. */
    public static void setShared(Waypoint waypoint, boolean shared) {
        if (shared && waypoint.shareId == null) {
            waypoint.shareId = UUID.randomUUID()
                .toString();
        } else if (!shared) {
            waypoint.shareId = null;
        }
    }

    public void setShareNew(WaypointGroup group, boolean shareNew) {
        group.shareNew = shareNew;
        save();
    }

    public void setIncoming(WaypointGroup group, int incoming) {
        group.incoming = incoming;
        save();
    }

    /** Shares all of the player's own waypoints in the group; returns how many were not shared before. */
    public int shareGroup(WaypointGroup group) {
        int count = 0;
        for (Waypoint waypoint : data.waypoints) {
            if (group.name.equals(waypoint.group) && !waypoint.isForeign() && !waypoint.death && !waypoint.isShared()) {
                setShared(waypoint, true);
                count++;
            }
        }
        if (count > 0) {
            save();
        }
        return count;
    }

    /** Whether a teammate's new waypoint coming into the group (null for none) is shown at once. */
    private boolean showsIncoming(String groupName) {
        WaypointGroup group = getGroup(groupName);
        int incoming = group == null ? WaypointGroup.INCOMING_DEFAULT : group.incoming;
        return incoming == WaypointGroup.INCOMING_DEFAULT ? Config.teamWaypointsShown
            : incoming == WaypointGroup.INCOMING_SHOWN;
    }

    /**
     * Teammates' waypoints as the server tells them: those whose id {@code removed} takes are dropped, and
     * {@code puts} are added or replace what was known of them. A new one goes into its owner's group (made if
     * missing), shown or not as that group and the settings say; a known one stays as shown, and in the group the
     * player moved it to unless its owner moved it too.
     */
    public void applyTeam(List<Waypoint> puts, Predicate<String> removed) {
        boolean changed = data.waypoints.removeIf(waypoint -> waypoint.isForeign() && removed.test(waypoint.shareId));
        for (Waypoint put : puts) {
            Waypoint existing = null;
            for (Waypoint waypoint : data.waypoints) {
                if (waypoint.isForeign() && put.shareId.equals(waypoint.shareId)) {
                    existing = waypoint;
                    break;
                }
            }
            String group = put.group;
            put.ownerGroup = group;
            if (existing != null && Objects.equals(group, existing.ownerGroup)) {
                put.group = existing.group;
            } else if (group != null && getGroup(group) == null) {
                data.groups.add(new WaypointGroup(group));
            }
            if (existing == null) {
                put.enabled = showsIncoming(group);
                data.waypoints.add(put);
            } else {
                put.enabled = existing.enabled;
                existing.copyFrom(put);
            }
            changed = true;
        }
        if (changed) {
            teamRevision++;
            save();
        }
    }

    /** The teammate's waypoint this one is a copy of, or null if it is no copy or that one is no longer shared. */
    public Waypoint getOriginal(Waypoint copy) {
        if (copy.copyOf == null || copy.isForeign()) {
            return null;
        }
        for (Waypoint waypoint : data.waypoints) {
            if (waypoint.isForeign() && copy.copyOf.equals(waypoint.shareId)) {
                return waypoint;
            }
        }
        return null;
    }

    public int getTeamRevision() {
        return teamRevision;
    }

    /**
     * Keeps a teammate's waypoint as the player's own, to change as they like. The teammate's one is hidden, not to
     * show twice, and the copy remembers which one it was made of. Returns the copy.
     */
    public Waypoint saveAsOwn(Waypoint foreign) {
        Waypoint copy = foreign.copy();
        copy.makeOwn();
        copy.copyOf = foreign.shareId;
        copy.copyOfOwner = foreign.ownerName;
        copy.enabled = true;
        foreign.enabled = false;
        data.waypoints.add(copy);
        save();
        return copy;
    }

    /** Moves the waypoint into the named group, or out of any group for null. */
    public void moveToGroup(Waypoint waypoint, String group) {
        waypoint.group = group != null && getGroup(group) != null ? group : null;
        save();
    }

    /** Call after changing a waypoint's fields. */
    public void waypointChanged() {
        save();
    }

    /** @return the new group, or the existing one with that name. */
    public WaypointGroup createGroup(String name) {
        name = name.trim();
        WaypointGroup existing = getGroup(name);
        if (existing != null) {
            return existing;
        }
        WaypointGroup group = new WaypointGroup(name);
        data.groups.add(group);
        save();
        return group;
    }

    /** @return false if another group already has the new name */
    public boolean renameGroup(WaypointGroup group, String newName) {
        newName = newName.trim();
        if (newName.isEmpty() || (getGroup(newName) != null && getGroup(newName) != group)) {
            return false;
        }
        for (Waypoint waypoint : data.waypoints) {
            if (group.name.equals(waypoint.group)) {
                waypoint.group = newName;
            }
        }
        group.name = newName;
        save();
        return true;
    }

    /** Deletes the group; its waypoints are kept and moved to "no group". */
    public void removeGroup(WaypointGroup group) {
        for (Waypoint waypoint : data.waypoints) {
            if (group.name.equals(waypoint.group)) {
                waypoint.group = null;
            }
        }
        data.groups.remove(group);
        save();
    }

    public void moveGroup(WaypointGroup group, int offset) {
        int index = data.groups.indexOf(group);
        int target = index + offset;
        if (index < 0 || target < 0 || target >= data.groups.size()) {
            return;
        }
        Collections.swap(data.groups, index, target);
        save();
    }
}
