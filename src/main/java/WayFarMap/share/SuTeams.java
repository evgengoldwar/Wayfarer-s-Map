package WayFarMap.share;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;

import WayFarMap.WayFarMap;
import serverutils.lib.data.ForgePlayer;
import serverutils.lib.data.ForgeTeam;
import serverutils.lib.data.Universe;

/** ServerUtilities teams. Only touched when ServerUtilities is installed. */
final class SuTeams {

    private static long nextWarning;

    private SuTeams() {}

    private static void warn(Throwable error) {
        long now = System.currentTimeMillis();
        if (now >= nextWarning) {
            nextWarning = now + 60_000L;
            WayFarMap.LOG.warn("ServerUtilities teams unavailable, sharing paused", error);
        }
    }

    /** Id of the player's team (stable across restarts), or null without a team. */
    static String teamId(EntityPlayerMP player) {
        ForgeTeam team = team(player);
        try {
            return team == null ? null : team.getUIDCode();
        } catch (RuntimeException | LinkageError e) {
            warn(e);
            return null;
        }
    }

    /** Online members of the player's team, the player included; empty without a team. */
    static List<EntityPlayerMP> onlineTeammates(EntityPlayerMP player) {
        ForgeTeam team = team(player);
        try {
            return team == null ? Collections.emptyList() : team.getOnlineMembers();
        } catch (RuntimeException | LinkageError e) {
            warn(e);
            return Collections.emptyList();
        }
    }

    /** A null result means membership is unknown, never permission to erase a team's waypoints. */
    static Set<UUID> members(String teamId) {
        try {
            Universe universe = Universe.getNullable();
            if (universe == null) return null;
            ForgeTeam team = universe.getTeam(teamId);
            if (team == null || !team.isValid() || !teamId.equals(team.getUIDCode())) return null;
            Set<UUID> ids = new HashSet<>();
            for (ForgePlayer player : team.getMembers()) {
                ids.add(player.getId());
            }
            return ids;
        } catch (RuntimeException | LinkageError e) {
            warn(e);
            return null;
        }
    }

    private static ForgeTeam team(EntityPlayerMP player) {
        try {
            Universe universe = Universe.getNullable();
            if (universe == null) {
                return null;
            }
            ForgePlayer forgePlayer = universe.getPlayer(player);
            return forgePlayer != null && forgePlayer.hasTeam() && forgePlayer.team.isValid() ? forgePlayer.team : null;
        } catch (RuntimeException | LinkageError e) {
            warn(e);
            return null;
        }
    }
}
