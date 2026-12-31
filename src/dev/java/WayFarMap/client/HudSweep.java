package WayFarMap.client;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;

import WayFarMap.Config;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.MapManager;
import WayFarMap.io.SafeFile;

/** Optional real HUD and full-screen map exercise, exclusively in the disposable development world. */
final class HudSweep {

    static final String REPORT = "hud-sweep.tsv";
    static final int CYCLES = 100, PICTURES = 27 * 2;
    private static final int[] SIZES = { 48, 100, 256 }, ZOOMS = { 0, 3, 5 };
    private static final int CAVE = (AllBlocksTest.G - 6) >> 4;
    private static final int RELOAD_CYCLE = 21;

    /** All fields varied by this test, including the minimap's own overrides. */
    static final class Settings {

        private final boolean enabled = Config.minimapEnabled, rotate = Config.minimapRotate,
            ownView = Config.minimapOwnView, ownGrid = Config.minimapOwnGrid, iso = Config.isometric,
            plants = Config.showPlants, grid = Config.chunkGrid, follow = Config.mapFollowPlayer;
        private final int shape = Config.minimapShape, size = Config.minimapSize, zoom = Config.minimapZoom,
            light = Config.mapLightMode, caves = Config.caveMode, display = Config.mapDisplayMode;

        void restore() {
            Config.minimapEnabled = enabled;
            Config.minimapRotate = rotate;
            Config.minimapOwnView = ownView;
            Config.minimapOwnGrid = ownGrid;
            Config.isometric = iso;
            Config.showPlants = plants;
            Config.chunkGrid = grid;
            Config.mapFollowPlayer = follow;
            Config.minimapShape = shape;
            Config.minimapSize = size;
            Config.minimapZoom = zoom;
            Config.mapLightMode = light;
            Config.caveMode = caves;
            Config.mapDisplayMode = display;
        }

        /** A save during the sweep must still pass through the enclosing test's original-settings hook. */
        void write(Consumer<Runnable> outer, Runnable write) {
            Settings temporary = new Settings();
            try {
                restore();
                if (outer == null) write.run();
                else outer.accept(write);
            } finally {
                temporary.restore();
            }
        }
    }

    /** The first 27 cycles cover the full Cartesian product of shape, size and zoom. */
    static String configure(int cycle) {
        if (cycle < 0 || cycle >= CYCLES) throw new IllegalArgumentException("Invalid HUD cycle: " + cycle);
        Config.isometric = false;
        Config.minimapEnabled = true;
        Config.minimapOwnView = false;
        Config.minimapOwnGrid = false;
        Config.minimapShape = cycle / 9 % 3;
        Config.minimapSize = SIZES[cycle / 3 % 3];
        Config.minimapZoom = ZOOMS[cycle % 3];
        Config.minimapRotate = (cycle & 1) != 0;
        Config.mapLightMode = cycle / 3 % 3;
        Config.chunkGrid = cycle % 4 < 2;
        Config.mapFollowPlayer = true;
        int view = cycle % 5;
        Config.caveMode = view == 4 ? Config.CAVES_ON : cycle % 2 == 0 ? Config.CAVES_AUTO : Config.CAVES_OFF;
        Config.mapDisplayMode = view == 2 ? Config.DISPLAY_TOPO
            : view == 3 ? Config.DISPLAY_BIOMES : Config.DISPLAY_BLOCKS;
        Config.showPlants = view != 1;
        switch (view) {
            case 1:
                return "bare";
            case 2:
                return "topo";
            case 3:
                return "biomes";
            case 4:
                return "caves";
            default:
                return "flat";
        }
    }

    static String picture(int step) {
        if (step < 0 || step >= PICTURES) throw new IllegalArgumentException("Invalid HUD picture: " + step);
        return String.format(Locale.ROOT, "sweep-%02d-%s.png", step / 2, step % 2 == 0 ? "hud" : "map");
    }

    private final Settings settings = new Settings();
    private final Consumer<Runnable> outer = Config.savingAs;
    private final int layer = MapManager.INSTANCE.getCaveLayerOverride();
    private final Field lastDraw, chunkView;
    private final boolean wasChunkView, debug;
    private final float yaw, pitch;
    private final double x, z;
    private int step = -1, ticks, frames, opened, closed, captures, hudFrames;
    private long started, firstFrame, previousDraw, reloadNs;
    private String mode;
    private final List<String> rows = new ArrayList<>();

    HudSweep(Minecraft mc, double x, double z) throws ReflectiveOperationException {
        this.x = x;
        this.z = z;
        debug = mc.gameSettings.showDebugInfo;
        yaw = mc.thePlayer.rotationYaw;
        pitch = mc.thePlayer.rotationPitch;
        // Observe actual draws, not merely render ticks with the HUD selected.
        lastDraw = MinimapRenderer.class.getDeclaredField("lastZoomFrame");
        lastDraw.setAccessible(true);
        chunkView = GuiWorldMap.class.getDeclaredField("chunkloadView");
        chunkView.setAccessible(true);
        wasChunkView = chunkView.getBoolean(null);
        Config.savingAs = write -> settings.write(outer, write);
        rows.add(
            "step\tfirstFrameNs\tshape\tsize\tzoom\tdisplay\tcaves\tlight\tview\trotate\tgrid\tlayer\tframes\telapsedNs\treloadNs");
    }

    void restore(Minecraft mc) {
        Config.savingAs = outer;
        settings.restore();
        MapManager.INSTANCE.setCaveLayerOverride(layer);
        mc.gameSettings.showDebugInfo = debug;
        if (mc.thePlayer != null) {
            mc.thePlayer.rotationYaw = yaw;
            mc.thePlayer.rotationPitch = pitch;
        }
        try {
            chunkView.setBoolean(null, wasChunkView);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One transition per client tick, with a bound even if the HUD or an expected screen never appears. */
    boolean tick(Minecraft mc) throws Exception {
        if (++ticks > 400 || mc.thePlayer == null || mc.theWorld == null) {
            throw new IOException("HUD test did not reach step " + step);
        }
        if (step < 0) {
            mc.gameSettings.hideGUI = false;
            mc.gameSettings.showDebugInfo = false;
            if (mc.currentScreen != null) mc.displayGuiScreen(null);
            if (mc.thePlayer.getDistanceSq(x, AllBlocksTest.G + 40, z) > 4) return false;
        } else {
            if (frames < requiredFrames()) return false;
            rows.add(
                step + "\t"
                    + firstFrame
                    + "\t"
                    + Config.minimapShape
                    + "\t"
                    + Config.minimapSize
                    + "\t"
                    + Config.minimapZoom
                    + "\t"
                    + Config.mapDisplayMode
                    + "\t"
                    + Config.caveMode
                    + "\t"
                    + Config.mapLightMode
                    + "\t"
                    + mode
                    + "\t"
                    + Config.minimapRotate
                    + "\t"
                    + Config.chunkGrid
                    + "\t"
                    + MapManager.INSTANCE.getActiveCaveLayer()
                    + "\t"
                    + frames
                    + "\t"
                    + (System.nanoTime() - started)
                    + "\t"
                    + reloadNs);
            if (step % 2 == 1) {
                if (!(mc.currentScreen instanceof GuiWorldMap)) throw new IOException("Map closed prematurely");
                mc.displayGuiScreen(null);
                closed++;
            }
        }
        if (++step == CYCLES * 2) {
            if (opened != CYCLES || closed != CYCLES || captures != PICTURES || rows.size() != CYCLES * 2 + 1) {
                throw new IOException("Incomplete HUD run: " + summary());
            }
            SafeFile.replace(
                new java.io.File(AllBlocksTest.out(), REPORT),
                out -> out.write((String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8)));
            return true;
        }
        ticks = frames = 0;
        reloadNs = 0;
        int cycle = step / 2;
        mode = configure(cycle);
        MapManager.INSTANCE.setCaveLayerOverride(Config.caveMode == Config.CAVES_ON ? CAVE : -1);
        mc.thePlayer.rotationYaw = cycle * 31.0f;
        mc.thePlayer.rotationPitch = 65;
        if (step == RELOAD_CYCLE * 2) {
            // Same client reload as F3+T, after exercising all shapes and before the last diorama pictures.
            long before = System.nanoTime();
            mc.refreshResources();
            reloadNs = System.nanoTime() - before;
        }
        previousDraw = lastDraw.getLong(null);
        started = System.nanoTime();
        if (step % 2 == 1) {
            // Display the loading overlay only if offered by the server. No area is selected or requested.
            boolean chunks = cycle == 25 && ChunkLoadView.isAllowed();
            chunkView.setBoolean(null, chunks);
            if (chunks) mode = "chunkload";
            GuiWorldMap map = new GuiWorldMap();
            mc.displayGuiScreen(map);
            AllBlocksTest.apply(map, new AllBlocksTest.Shot("sweep", x, z, 45, 4));
            opened++;
        }
        return false;
    }

    private int requiredFrames() {
        return step < PICTURES ? 10 : 2;
    }

    void frame(Minecraft mc) throws IllegalAccessException {
        if (step < 0 || step >= CYCLES * 2) return;
        if (step % 2 == 0) {
            long draw = lastDraw.getLong(null);
            if (mc.currentScreen != null || draw == previousDraw) return;
            previousDraw = draw;
            hudFrames++;
        } else if (!(mc.currentScreen instanceof GuiWorldMap)) return;
        if (Config.caveMode == Config.CAVES_ON && MapManager.INSTANCE.getActiveCaveLayer() != CAVE) return;
        if (++frames == 1) firstFrame = System.nanoTime() - started;
        if (step < PICTURES && frames == requiredFrames()) {
            ShotSaver.save(AllBlocksTest.out(), picture(step), mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            captures++;
        }
    }

    String summary() {
        return "HUD_SWEEP opened=" + opened + " closed=" + closed + " hudFrames=" + hudFrames + " pictures=" + captures;
    }

    int cycle() {
        return Math.min(CYCLES, step / 2 + 1);
    }
}
