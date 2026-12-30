package net.minecraftforge.common;

public class DimensionManager {
    public static boolean isDimensionRegistered(int dimension) {
        return dimension == -1 || dimension == 0;
    }
}
