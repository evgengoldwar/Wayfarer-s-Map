package WayFarMap.client.map.iso;

import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

/** The game's world a block access of the 3D map stands for, for other mods' renderers that look the world up. */
public final class LiveWorld {

    private LiveWorld() {}

    /** The game's world for the 3D map's own access (where it has one), any other access as it is. */
    public static IBlockAccess of(IBlockAccess access) {
        if (access instanceof FreeAccess) {
            World live = ((FreeAccess) access).live;
            if (live != null) {
                return live;
            }
        }
        return access;
    }
}
