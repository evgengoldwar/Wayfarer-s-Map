package WayFarMap.share;

import WayFarMap.Development;

/** Timing hooks for the optional development command. */
public final class DevStress {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.devStress") && Development.INSTANCE != null;

    private DevStress() {}

    public static void step(String what, int cx, int cz) {
        step(what, cx, cz, "");
    }

    public static void step(String what, int cx, int cz, String detail) {
        if (ENABLED) Development.INSTANCE.step(what, cx, cz, detail);
    }

    public static void stepArea(String what, int cx, int cz, int size) {
        if (ENABLED) Development.INSTANCE.stepArea(what, cx, cz, size);
    }
}
