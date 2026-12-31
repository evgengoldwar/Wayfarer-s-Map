package WayFarMap.client;

/**
 * While the 3D map test runs, the game draws every tile entity's own model (chests, signs, machines) however far it
 * is from the camera, not only within its render distance (64 blocks for most): the test's in-game shots are taken from
 * farther. Done by telling the game's drawing, on the client's thread only, that each tile entity is where the camera
 * is ({@code MixinTileEntity}): the game and Angelica both compare that distance with the tile entity's own.
 */
public final class TilesEverywhere {

    private static volatile Thread client;

    private TilesEverywhere() {}

    /** On from the calling thread (the client's), for the test. */
    static void on() {
        client = Thread.currentThread();
    }

    static void off() {
        client = null;
    }

    /** Whether a tile entity's distance asked now is taken as none. */
    public static boolean now() {
        return client != null && Thread.currentThread() == client;
    }
}
