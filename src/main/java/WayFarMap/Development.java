package WayFarMap;

import java.io.File;

import cpw.mods.fml.common.event.FMLServerStartingEvent;

/** Optional development source set. Normal jars contain no implementation or test world. */
public interface Development {

    Development INSTANCE = load();

    static Development load() {
        String mode = System.getProperty("wayfarmap.3dMapTest");
        if (!Boolean.parseBoolean(mode) && !"file".equalsIgnoreCase(mode) && !Boolean.getBoolean("wayfarmap.devStress"))
            return null;
        try {
            return Class.forName("WayFarMap.DevelopmentTools")
                .asSubclass(Development.class)
                .getDeclaredConstructor()
                .newInstance();
        } catch (ClassNotFoundException e) {
            WayFarMap.LOG.warn("Development tools require a development launch");
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot initialize development tools", e);
        }
    }

    void preInit(File game);

    void clientInit();

    void serverStarting(FMLServerStartingEvent event);

    void step(String what, int cx, int cz, String detail);

    void stepArea(String what, int cx, int cz, int size);
}
