package WayFarMap;

import java.io.File;

import WayFarMap.client.AllBlocksTest;
import WayFarMap.share.AllBlocksWorld;
import WayFarMap.share.BlockTestMode;
import WayFarMap.share.StressTools;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

public final class DevelopmentTools implements Development {

    private boolean blockTest;

    @Override
    public void preInit(File game) {
        blockTest = BlockTestMode.enabled(game, System.getProperty("wayfarmap.3dMapTest"));
        if (blockTest) AllBlocksWorld.register();
    }

    @Override
    public void clientInit() {
        if (blockTest) AllBlocksTest.register();
    }

    @Override
    public void serverStarting(FMLServerStartingEvent event) {
        if (StressTools.ENABLED) event.registerServerCommand(new StressTools.Command());
    }

    @Override
    public void step(String what, int cx, int cz, String detail) {
        StressTools.step(what, cx, cz, detail);
    }

    @Override
    public void stepArea(String what, int cx, int cz, int size) {
        StressTools.stepArea(what, cx, cz, size);
    }
}
