package WayFarMap.share;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;

import WayFarMap.WayFarMap;

/**
 * Waypoints the members of a team share with it, kept on the server so teammates who join later get them too. A
 * waypoint belongs to the player who shared it: that player's client is where it lives and is edited, and after
 * joining it tells which ones it shares, so the server only stores them and passes the changes on. The others can't
 * change it.
 * <p>
 * Stored in {@code <world>/wayfarmap/teams/<team>/waypoints.bin}. Server thread only; driven by
 * {@link TeamMapServer}.
 */
final class TeamWaypointServer {

    private static final int MAX_PER_PLAYER = 512;

    private static final class Store {

        final File file;
        final Map<UUID, SharedWaypoint> waypoints;
        boolean dirty;

        Store(File file, Map<UUID, SharedWaypoint> waypoints) {
            this.file = file;
            this.waypoints = waypoints;
        }
    }

    private final TeamMapServer server;
    private final Map<String, Store> stores = new HashMap<>();

    TeamWaypointServer(TeamMapServer server) {
        this.server = server;
    }

    /** Everything the teammates share, for a player who joined the server or the team. */
    void sendAll(EntityPlayerMP player, String teamId) {
        Store store = store(teamId);
        if (store == null) {
            return;
        }
        prune(teamId, store);
        UUID id = player.getUniqueID();
        ShareNetwork.Waypoints first = new ShareNetwork.Waypoints();
        first.full = true;
        List<SharedWaypoint> theirs = new ArrayList<>();
        for (SharedWaypoint waypoint : store.waypoints.values()) {
            if (!id.equals(waypoint.owner)) {
                first.ids.add(waypoint.id);
                theirs.add(waypoint);
            }
        }
        ShareNetwork.sendTo(first, player);
        for (ShareNetwork.Waypoints part : parts(new ArrayList<>(), theirs)) {
            ShareNetwork.sendTo(part, player);
        }
    }

    /** A player's own shared waypoints changed. */
    void receive(EntityPlayerMP player, String teamId, ShareNetwork.Waypoints message) {
        UUID owner = player.getUniqueID();
        Store store = store(teamId);
        if (store == null) {
            return;
        }
        List<UUID> removed = new ArrayList<>();
        List<SharedWaypoint> changed = new ArrayList<>();
        if (message.full) {
            Set<UUID> keep = new HashSet<>(message.ids);
            Iterator<SharedWaypoint> it = store.waypoints.values()
                .iterator();
            while (it.hasNext()) {
                SharedWaypoint waypoint = it.next();
                if (owner.equals(waypoint.owner) && !keep.contains(waypoint.id)) {
                    it.remove();
                    removed.add(waypoint.id);
                }
            }
        } else {
            for (UUID id : message.ids) {
                SharedWaypoint waypoint = store.waypoints.get(id);
                if (waypoint != null && owner.equals(waypoint.owner)) {
                    store.waypoints.remove(id);
                    removed.add(id);
                }
            }
        }
        int owned = 0;
        for (SharedWaypoint waypoint : store.waypoints.values()) {
            if (owner.equals(waypoint.owner)) {
                owned++;
            }
        }
        for (SharedWaypoint put : message.puts) {
            SharedWaypoint existing = store.waypoints.get(put.id);
            if (existing != null ? !owner.equals(existing.owner) : owned >= MAX_PER_PLAYER) {
                continue;
            }
            put.owner = owner;
            put.ownerName = player.getCommandSenderName();
            if (existing != null && existing.sameAs(put)) {
                continue;
            }
            if (existing == null) {
                owned++;
            }
            store.waypoints.put(put.id, put);
            changed.add(put);
        }
        if (removed.isEmpty() && changed.isEmpty()) {
            return;
        }
        store.dirty = true;
        for (ShareNetwork.Waypoints part : parts(removed, changed)) {
            server.sendToTeam(teamId, owner, part);
        }
    }

    /** Includes offline members, whose departure never produced a team-change event on this server. */
    void prune(String teamId) {
        Store store = store(teamId);
        if (store != null) prune(teamId, store);
    }

    private void prune(String teamId, Store store) {
        if (store.waypoints.isEmpty()) return;
        Set<UUID> members = SuTeams.members(teamId);
        if (members == null) return;
        List<UUID> removed = new ArrayList<>();
        Iterator<SharedWaypoint> it = store.waypoints.values().iterator();
        while (it.hasNext()) {
            SharedWaypoint waypoint = it.next();
            if (!members.contains(waypoint.owner)) {
                it.remove();
                removed.add(waypoint.id);
            }
        }
        if (removed.isEmpty()) return;
        store.dirty = true;
        for (ShareNetwork.Waypoints part : parts(removed, new ArrayList<>())) {
            server.sendToTeam(teamId, null, part);
        }
    }

    private static List<ShareNetwork.Waypoints> parts(List<UUID> removed, List<SharedWaypoint> changed) {
        List<ShareNetwork.Waypoints> parts = new ArrayList<>();
        if (!removed.isEmpty()) {
            ShareNetwork.Waypoints part = new ShareNetwork.Waypoints();
            part.ids.addAll(removed);
            parts.add(part);
        }
        for (int i = 0; i < changed.size(); i += ShareNetwork.Waypoints.MAX_PUTS) {
            ShareNetwork.Waypoints part = new ShareNetwork.Waypoints();
            part.puts.addAll(changed.subList(i, Math.min(changed.size(), i + ShareNetwork.Waypoints.MAX_PUTS)));
            parts.add(part);
        }
        return parts;
    }

    void save() {
        for (Store store : stores.values()) {
            if (store.dirty) {
                store.dirty = false;
                write(store);
            }
        }
    }

    void reset() {
        stores.clear();
    }

    private Store store(String teamId) {
        Store store = stores.get(teamId);
        if (store == null) {
            File file = new File(server.teamDirectory(teamId), "waypoints.bin");
            Map<UUID, SharedWaypoint> waypoints = TeamFiles.readWaypoints(file);
            if (waypoints == null) {
                return null;
            }
            store = new Store(file, waypoints);
            stores.put(teamId, store);
            prune(teamId, store);
        }
        return store;
    }

    private static void write(Store store) {
        try {
            TeamFiles.writeWaypoints(store.file, store.waypoints.values());
        } catch (IOException e) {
            WayFarMap.LOG.warn("Team waypoints: could not save " + store.file, e);
            store.dirty = true;
        }
    }
}
