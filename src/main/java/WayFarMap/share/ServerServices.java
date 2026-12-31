package WayFarMap.share;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/** One event-bus registration for all server worlds, including successive integrated servers in one JVM. */
public final class ServerServices {

    public static final ServerServices INSTANCE = new ServerServices();
    private boolean teams, wireless, machines;

    private ServerServices() {}

    /** A crash can skip stop(). Never write state from a previous world into the one about to open. */
    public void start() {
        ShareNetwork.HelloToServer.reset();
        ChunkLoadServer.INSTANCE.reset();
        TeamMapServer.INSTANCE.reset();
        TeleportServer.INSTANCE.stop();
        WirelessServer.INSTANCE.stop();
        MachineServer.INSTANCE.stop();
        teams = TeamMapServer.isActive();
        wireless = WirelessServer.isActive();
        // Mod integrations are resolved only after postInit.
        machines = MachineServer.isActive();
    }

    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent event) {
        ChunkLoadServer.INSTANCE.onServerTick(event);
        TeleportServer.INSTANCE.onServerTick(event);
        if (teams) TeamMapServer.INSTANCE.onServerTick(event);
        if (wireless) WirelessServer.INSTANCE.onServerTick(event);
        if (machines) MachineServer.INSTANCE.onServerTick(event);
    }

    @SubscribeEvent
    public void login(PlayerEvent.PlayerLoggedInEvent event) {
        ChunkLoadServer.INSTANCE.onPlayerLogin(event);
    }

    @SubscribeEvent
    public void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (teams) TeamMapServer.INSTANCE.onLogout(event);
    }

    public void stop() {
        ShareNetwork.HelloToServer.reset();
        try {
            ChunkLoadServer.INSTANCE.stop();
        } finally {
            TeleportServer.INSTANCE.stop();
            WirelessServer.INSTANCE.stop();
            MachineServer.INSTANCE.stop();
            if (teams) TeamMapServer.INSTANCE.stop();
        }
    }
}
