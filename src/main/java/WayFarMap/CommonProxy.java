package WayFarMap;

import WayFarMap.share.AllBlocksWorld;
import WayFarMap.share.BlockTestMode;
import WayFarMap.share.ChunkLoadServer;
import WayFarMap.share.DevStress;
import WayFarMap.share.ServerServices;
import WayFarMap.share.ShareNetwork;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerAboutToStartEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;
import cpw.mods.fml.common.network.simpleimpl.IMessage;

public class CommonProxy {

    protected boolean blockTest;

    // The map itself is client-side. On a server (dedicated or the integrated one) the mod shares maps between the
    // members of a ServerUtilities team.
    public void preInit(FMLPreInitializationEvent event) {
        Config.synchronizeConfiguration(event.getSuggestedConfigurationFile());
        WayFarMap.LOG.info("WayFarMap version " + Tags.VERSION);
        ShareNetwork.register();
        blockTest = BlockTestMode.enabled(event.getModConfigurationDirectory().getParentFile(),
            System.getProperty("wayfarmap.3dMapTest"));
        if (blockTest) AllBlocksWorld.register();
    }

    public void init(FMLInitializationEvent event) {
        FMLCommonHandler.instance()
            .bus()
            .register(ServerServices.INSTANCE);
    }

    public void postInit(FMLPostInitializationEvent event) {}

    public void serverAboutToStart(FMLServerAboutToStartEvent event) {
        ServerServices.INSTANCE.start();
    }

    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new ChunkLoadServer.Command());
        if (DevStress.ENABLED) {
            event.registerServerCommand(new DevStress.Command());
        }
        ChunkLoadServer.INSTANCE.start();
    }

    public void serverStopping(FMLServerStoppingEvent event) {
        ServerServices.INSTANCE.stop();
    }

    /** A team map message for the client; only the client proxy handles it. */
    public void receiveTeamMap(IMessage message) {}

    /** A batch of {@code /wf chunkload} for the client; only the client proxy handles it. */
    public void receiveChunkLoad(IMessage message) {}

    /** AE2 wireless access points for the client; only the client proxy handles them. */
    public void receiveWireless(IMessage message) {}

    /** Wireless chargers or drone centres for the client; only the client proxy handles them. */
    public void receiveMachines(IMessage message) {}
}
