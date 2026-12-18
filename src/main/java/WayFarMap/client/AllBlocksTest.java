package WayFarMap.client;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.event.terraingen.SaplingGrowTreeEvent;
import net.minecraftforge.fluids.FluidRegistry;

import WayFarMap.Config;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.map.iso.IsoProjection;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameRegistry;
import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * Dev-only test for a full modpack ({@code -Dwayfarmap.allBlocksTest=true}): makes a flat creative world, places every
 * block item of every mod (each sub-type as a pair, so connected textures, pipes and fences join), a pool of every fluid
 * (under a barrier lid, so gases don't spread), the blocks whose tile entity draws far past them apart south of the grid,
 * then photographs the same regions in game and on the 3D map and quits. Everything it makes goes into one folder,
 * {@code wayfarmap-test} in the game directory (pictures in {@code screenshots}, {@code allblocks-layout.tsv} for what
 * stands where, its log, the camera bench, the 3D map's logs), which is also packed into {@code wayfarmap-test.zip}. Far from the grid stands a lighting scene of large plain
 * forms of one light block (steps, overhangs, diagonal walls, a pyramid, an arch, a room, corners, a cylinder, a
 * sphere, a ramp, glass), photographed on its own by day, by night and cut open; {@code -Dwayfarmap.allBlocksTest.lightOnly=true} builds and photographs only that. The ground round both
 * is cleared of what the world's generation put there. Nothing grows: random block
 * ticks are off and trees may not grow, so saplings stay saplings. The in-game camera looks along the map's own view
 * (heading, tilt, the same middle and about the same width of world), narrow, so both pictures line up.
 */
public final class AllBlocksTest {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.allBlocksTest");

    /** The one folder that holds every result of a run. */
    static File out() {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "wayfarmap-test");
        dir.mkdirs();
        return dir;
    }

    private long startedAt;

    public static final boolean LIGHT_ONLY = Boolean.getBoolean("wayfarmap.allBlocksTest.lightOnly");

    static final int OX = 2000, OZ = 2000, G = 63, ROW = 120, PER_ITEM = 400;
    /** The lighting scene: far enough east that it is in no picture of the grid. */
    static final int LX = 2900, LZ = 2130;

    private static final AllBlocksTest INSTANCE = new AllBlocksTest();

    public static void register() {
        if (ENABLED) {
            FMLCommonHandler.instance()
                .bus()
                .register(INSTANCE);
            MinecraftForge.TERRAIN_GEN_BUS.register(INSTANCE);
        }
    }

    private enum State {
        MENU, WAIT_WORLD, WAIT_BUILT, SETTLE, INGAME, OPEN_MAP, SHOTS, BENCH, MOTION, DONE
    }

    private State state = State.MENU;
    private int ticks, menuTicks;
    private volatile boolean buildRequested, built;
    private volatile int maxX = OX, maxZ = OZ;
    private PrintWriter log;
    private final ConcurrentLinkedQueue<Runnable> serverTasks = new ConcurrentLinkedQueue<>();

    /** A region photographed: its middle on the ground, the view's azimuth, tilt, zoom, cut and time of day. */
    private static final class Shot {

        final String name;
        final double x, z, yaw, scale;
        double pitch = 30;
        int cut = FreeView.NO_CUT;
        boolean night;

        Shot(String name, double x, double z, double yaw, double scale) {
            this.name = name;
            this.x = x;
            this.z = z;
            this.yaw = yaw;
            this.scale = scale;
        }

        Shot pitch(double p) {
            pitch = p;
            return this;
        }

        Shot cut(int y) {
            cut = y;
            return this;
        }

        Shot night() {
            night = true;
            return this;
        }

        /** The lighting scene's shots are of another place: the client needs a while there to get its chunks. */
        String area() {
            return name.startsWith("light-") ? "light" : "grid";
        }
    }

    private final List<Shot> shots = new ArrayList<>();
    private int shotIndex = -1, shotFrames, settledFrames, ingameWait;
    private boolean snapPending, nightNow;
    private String lastArea;

    private void log(String s) {
        System.out.println("[wayfarmap allblocks] " + s);
        if (log != null) {
            log.println(s);
            log.flush();
        }
    }

    /** Where each mod's blocks start in the grid, in placing order (filled by the server). */
    private final Map<String, List<int[]>> modSpots = new java.util.concurrent.ConcurrentHashMap<>();

    private static final String[] CLOSE_MODS = { "minecraft", "gregtech", "chisel", "BiblioCraft", "malisisdoors",
        "Botania", "Thaumcraft", "IC2", "EnderIO", "appliedenergistics2", "CarpentersBlocks", "ForgeMicroblock",
        "Railcraft", "ProjRed|Illumination", "ProjRed|Transmission", "LogisticsPipes", "BuildCraft|Transport",
        "OpenComputers", "StorageDrawers", "TConstruct", "Forestry", "ArchitectureCraft", "bartworks", "miscutils",
        "tectech", "etfuturum", "~fluids" };

    private void plan() {
        if (!LIGHT_ONLY) {
            planGrid();
        }
        planLight();
        log("planned " + shots.size() + " shots");
    }

    /** The scene's shots: the whole of it from four sides, above and by night, then each part close. */
    private void planLight() {
        double ox = LX + 15, oz = LZ - 12;
        for (int yaw : new int[] { 45, 135, 225, 315 }) {
            shots.add(new Shot("light-overview-yaw" + yaw, ox, oz, yaw, 4));
        }
        shots.add(new Shot("light-overview-pitch60", ox, oz, 45, 4).pitch(60));
        shots.add(new Shot("light-overview-night", ox, oz, 45, 4).night());
        Object[][] spots = { { "cube-steps", LX - 30, LZ - 34 }, { "tower-overhang", LX - 12, LZ - 40 },
            { "diagonal-45", LX - 32, LZ - 4 }, { "diagonal-2to1", LX, LZ - 9 }, { "diagonal-3to1", LX + 38, LZ - 8 },
            { "pyramid", LX + 24, LZ - 34 }, { "arch", LX + 41, LZ - 35 }, { "room", LX + 53, LZ - 38 },
            { "corner", LX + 72, LZ - 17 }, { "cylinder", LX - 30, LZ + 22 }, { "sphere", LX, LZ + 22 },
            { "ramp", LX + 20, LZ + 19 }, { "corridor-glass", LX + 46, LZ + 16 } };
        for (Object[] sp : spots) {
            String n = (String) sp[0];
            double x = ((Number) sp[1]).doubleValue(), z = ((Number) sp[2]).doubleValue();
            shots.add(new Shot("light-" + n + "-yaw45", x, z, 45, 12));
            shots.add(new Shot("light-" + n + "-yaw225", x, z, 225, 12));
        }
        shots.add(new Shot("light-diagonal-45-yaw0", LX - 32, LZ - 4, 0, 12));
        shots.add(new Shot("light-diagonal-45-yaw90", LX - 32, LZ - 4, 90, 12));
        shots.add(new Shot("light-cube-steps-yaw135", LX - 30, LZ - 34, 135, 12));
        shots.add(new Shot("light-tower-overhang-pitch15", LX - 12, LZ - 40, 45, 12).pitch(15));
        shots.add(new Shot("light-room-cut70-yaw45", LX + 53, LZ - 38, 45, 12).cut(70));
        shots.add(new Shot("light-room-cut70-yaw225", LX + 53, LZ - 38, 225, 12).cut(70));
        shots.add(new Shot("light-corridor-cut66-yaw45", LX + 46, LZ + 19, 45, 12).cut(66));
        shots.add(new Shot("light-overview-cut68", ox, oz, 45, 4).cut(68));
        shots.add(new Shot("light-tower-overhang-night", LX - 12, LZ - 40, 45, 12).night());
        shots.add(new Shot("light-room-cut70-night", LX + 53, LZ - 38, 45, 12).cut(70)
            .night());
        shots.add(new Shot("light-corridor-cut66-night", LX + 46, LZ + 19, 45, 12).cut(66)
            .night());
    }

    private void planGrid() {
        double step = 120;
        for (double z = OZ + step / 2; z < maxZ + step / 2; z += step) {
            for (double x = OX + step / 2; x < maxX + step / 2; x += step) {
                shots.add(new Shot(String.format("overview-x%d-z%d", (int) x, (int) z), x, z, 45, 8));
            }
        }
        for (String mod : CLOSE_MODS) {
            List<int[]> spots = modSpots.get(mod);
            if (spots == null || spots.isEmpty()) {
                log("no blocks of " + mod);
                continue;
            }
            int n = mod.equals("gregtech") || mod.equals("chisel") ? Math.min(3, (spots.size() + 299) / 300) : 1;
            for (int i = 0; i < n; i++) {
                int[] p = spots.get(Math.min(spots.size() - 1, i * 300 + 5));
                String name = mod.replaceAll("[^A-Za-z0-9~]", "_") + "-" + (i + 1);
                shots.add(new Shot("close-" + name + "-yaw45", p[0] + 14, p[1] + 2, 45, 24));
                shots.add(new Shot("close-" + name + "-yaw225", p[0] + 14, p[1] + 2, 225, 24));
            }
        }
        if (!far.isEmpty()) {
            // The blocks that draw far, apart south of the grid: their first ones close.
            int z0 = OZ + (entries.size() / ROW + 1) * 2 + FAR_GAP;
            shots.add(new Shot("close-drawsfar-yaw45", OX + 24, z0 + 2, 45, 12));
            shots.add(new Shot("close-drawsfar-yaw225", OX + 24, z0 + 2, 225, 12));
        }
        double cx = (OX + maxX) / 2.0, cz = (OZ + maxZ) / 2.0;
        shots.add(new Shot("far-scale2", cx, cz, 45, 2));
        shots.add(new Shot("far-scale1", cx, cz, 45, 1));
        shots.add(new Shot("far-scale0.5", cx, cz, 45, 0.5));
        shots.add(new Shot("far-scale0.25", cx, cz, 45, 0.25));
        log("planned grid shots over " + OX + ".." + maxX + " x " + OZ + ".." + maxZ);
    }

    /** Day or night for a shot, set on the server; the client hears of it within a second. */
    private void setNight(boolean night) {
        if (night == nightNow) {
            return;
        }
        nightNow = night;
        serverTasks.add(() -> MinecraftServer.getServer()
            .worldServerForDimension(0)
            .setWorldTime(night ? 18000 : 6000));
    }

    /** Saplings stay saplings (those of mods that ask Forge first too). */
    @SubscribeEvent
    public void saplingGrow(SaplingGrowTreeEvent event) {
        event.setResult(Event.Result.DENY);
    }

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        ticks++;
        try {
            switch (state) {
                case MENU:
                    if (mc.theWorld == null && mc.currentScreen != null) {
                        menuTicks++;
                    }
                    if (menuTicks > 100) {
                        // A finished run's results make way for a new run; a stopped one's stay, to go on from.
                        File outDir = new File(mc.mcDataDir, "wayfarmap-test");
                        if (new File(outDir, "DONE").isFile()) {
                            org.apache.commons.io.FileUtils.deleteQuietly(outDir);
                            org.apache.commons.io.FileUtils
                                .deleteQuietly(new File(mc.mcDataDir, "wayfarmap-test.zip"));
                        }
                        startedAt = System.currentTimeMillis();
                        log = new PrintWriter(new FileWriter(new File(out(), "allblocks.log"), true));
                        Config.record3d = true;
                        Config.isoWholeChunks = true;
                        Config.logView3d = true;
                        Config.setMapMode(true, Config.DISPLAY_BLOCKS);
                        mc.gameSettings.pauseOnLostFocus = false;
                        mc.gameSettings.renderDistanceChunks = 16;
                        mc.gameSettings.clouds = false;
                        mc.getSaveLoader()
                            .deleteWorldDirectory("wfall");
                        // The map's pictures of an earlier run's world, else they show where this one has nothing.
                        File[] saved = new File(mc.mcDataDir, "wayfarmap/singleplayer").listFiles();
                        for (File f : saved == null ? new File[0] : saved) {
                            if (f.getName()
                                .startsWith("wfall")) {
                                org.apache.commons.io.FileUtils.deleteQuietly(f);
                            }
                        }
                        WorldSettings ws = new WorldSettings(1234L, WorldSettings.GameType.CREATIVE, false, false,
                            WorldType.FLAT);
                        ws.enableCommands();
                        ws.func_82750_a("2;7,59x1,3x3,2;1;");
                        log("launching world from " + mc.currentScreen.getClass()
                            .getName());
                        mc.launchIntegratedServer("wfall", "wfall", ws);
                        state = State.WAIT_WORLD;
                        ticks = 0;
                    }
                    break;
                case WAIT_WORLD:
                    if (mc.theWorld != null && mc.thePlayer != null && ticks > 100) {
                        if (mc.currentScreen != null) {
                            mc.displayGuiScreen(null);
                        }
                        buildRequested = true;
                        state = State.WAIT_BUILT;
                        ticks = 0;
                    }
                    break;
                case WAIT_BUILT:
                    if (built) {
                        log("built; area " + OX + ".." + maxX + " x " + OZ + ".." + maxZ);
                        if (LIGHT_ONLY) {
                            teleport(LX, G + 40, LZ, 0, 90);
                        } else {
                            teleport((OX + maxX) / 2.0, G + 40, (OZ + maxZ) / 2.0, 0, 90);
                        }
                        state = State.SETTLE;
                        ticks = 0;
                    }
                    break;
                case SETTLE:
                    if (mc.currentScreen != null) {
                        mc.displayGuiScreen(null);
                    }
                    // Long enough for the client to get and record every chunk around.
                    if (ticks > (LIGHT_ONLY ? 400 : 1200)) {
                        plan();
                        shotIndex = -1;
                        state = State.INGAME;
                        nextIngame(mc);
                    }
                    break;
                case INGAME:
                    if (mc.currentScreen != null) {
                        mc.displayGuiScreen(null);
                    }
                    if (++ingameWait > ingameNeed) {
                        mc.gameSettings.hideGUI = true;
                        snapPending = true; // taken at the end of the next frame
                    }
                    break;
                case OPEN_MAP:
                    if (ticks > 80 && mc.currentScreen instanceof GuiWorldMap) {
                        shotIndex = -1;
                        nextMapShot((GuiWorldMap) mc.currentScreen);
                        state = State.SHOTS;
                    }
                    break;
                case SHOTS:
                    if (!(mc.currentScreen instanceof GuiWorldMap)) {
                        log("map closed unexpectedly: " + mc.currentScreen);
                        mc.displayGuiScreen(new GuiWorldMap());
                    }
                    break;
                case BENCH:
                    if (!(mc.currentScreen instanceof GuiWorldMap)) {
                        break;
                    }
                    if (field("bench").get(mc.currentScreen) == null) {
                        log("bench finished");
                        motionFrame = 0;
                        state = State.MOTION;
                    }
                    break;
                case DONE:
                    if (ticks > 20) {
                        log("DONE");
                        log.close();
                        collect(mc);
                        mc.shutdown();
                    }
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            log("error: " + t);
        }
    }

    private int ingameNeed = 100;

    /** Whether a picture was taken by an earlier run that stopped: the next run goes on from where it stopped. */
    private boolean done(String kind, Shot s) {
        File f = new File(new File(out(), "screenshots"),
            String.format("ab-%03d-%s-%s.png", shotIndex + 1, kind, s.name));
        return f.isFile();
    }

    /**
     * The in-game camera lined up with the map's: looking along the map's rays (heading {@code 180 - azimuth}, pitch
     * the map's tilt) at the point the map has in its middle, from as far as makes the screen's height hold as much
     * world as the map's does. The field of view is narrow, so it is nearly the map's flat projection; never farther
     * than 110 blocks, inside the fog.
     */
    private void nextIngame(Minecraft mc) {
        shotIndex++;
        ingameWait = 0;
        if (shotIndex >= shots.size()) {
            mc.gameSettings.hideGUI = false;
            mc.gameSettings.fovSetting = 70;
            setNight(false);
            mc.displayGuiScreen(new GuiWorldMap());
            state = State.OPEN_MAP;
            ticks = 0;
            return;
        }
        Shot s = shots.get(shotIndex);
        // The scene's are taken again all the same: the client has to go there for the map to have it.
        if (done("game", s) && s.area()
            .equals("grid")) {
            nextIngame(mc);
            return;
        }
        if (s.scale < 4 || s.cut != FreeView.NO_CUT) { // far views and cuts: nothing in game to compare
            nextIngame(mc);
            return;
        }
        setNight(s.night);
        ingameNeed = s.area()
            .equals(lastArea) ? 100 : 500;
        lastArea = s.area();
        mc.gameSettings.viewBobbing = false;
        // World blocks the map's screen holds from top to bottom, across the view (the map is a true orthographic view).
        double high = mc.displayHeight / (double) ScaledScreen.factor(mc) / s.scale;
        double fov = Math.max(12, Math.toDegrees(2 * Math.atan(high / 2 / 110)));
        double d = high / 2 / Math.tan(Math.toRadians(fov / 2));
        // Flying widens the view by a tenth.
        mc.gameSettings.fovSetting = (float) (fov / 1.1);
        double a = Math.toRadians(s.yaw), e = Math.toRadians(s.pitch);
        double eyeX = s.x + Math.sin(a) * Math.cos(e) * d, eyeZ = s.z + Math.cos(a) * Math.cos(e) * d;
        double eyeY = IsoProjection.REFERENCE_Y + Math.sin(e) * d;
        log(String.format("ingame %s: fov %.1f, %.1f blocks away", s.name, fov, d));
        teleport(eyeX, eyeY - 1.62, eyeZ, (float) (180 - s.yaw), (float) s.pitch);
    }

    private void teleport(double x, double y, double z, float yaw, float pitch) {
        serverTasks.add(() -> {
            for (Object o : MinecraftServer.getServer()
                .getConfigurationManager().playerEntityList) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                p.capabilities.isFlying = true;
                p.capabilities.disableDamage = true;
                p.sendPlayerAbilities();
                p.playerNetServerHandler.setPlayerLocation(x, y, z, yaw, pitch);
            }
        });
    }

    @SubscribeEvent
    public void renderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        try {
            if (state == State.INGAME && snapPending && mc.currentScreen == null) {
                Shot s = shots.get(shotIndex);
                ScreenShotHelper.saveScreenshot(
                    out(),
                    String.format("ab-%03d-game-%s.png", shotIndex + 1, s.name),
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                snapPending = false;
                nextIngame(mc);
                return;
            }
            if (state == State.MOTION && mc.currentScreen instanceof GuiWorldMap) {
                motion(mc, (GuiWorldMap) mc.currentScreen);
                return;
            }
            if (state != State.SHOTS || !(mc.currentScreen instanceof GuiWorldMap)) {
                return;
            }
            GuiWorldMap map = (GuiWorldMap) mc.currentScreen;
            if (snapPending) {
                Shot s = shots.get(shotIndex);
                ScreenShotHelper.saveScreenshot(
                    out(),
                    String.format("ab-%03d-map-%s.png", shotIndex + 1, s.name),
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                log(String.format("map %s after %d frames (settled=%b)", s.name, shotFrames, settledFrames >= 20));
                snapPending = false;
                nextMapShot(map);
                return;
            }
            apply(map, shots.get(shotIndex));
            shotFrames++;
            boolean idle = FreeView.INSTANCE.backlog() == 0 && !FreeView.INSTANCE.stats.pending;
            settledFrames = idle ? settledFrames + 1 : 0;
            if ((shotFrames > 40 && settledFrames >= 10) || shotFrames > 120) {
                snapPending = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            log("error: " + t);
            snapPending = false;
        }
    }

    private void nextMapShot(GuiWorldMap map) {
        shotIndex++;
        shotFrames = 0;
        settledFrames = 0;
        if (shotIndex >= shots.size()) {
            setNight(false);
            if (LIGHT_ONLY) {
                state = State.DONE;
                ticks = 0;
                return;
            }
            startBench(map);
            return;
        }
        if (done("map", shots.get(shotIndex))) {
            nextMapShot(map);
            return;
        }
        setNight(shots.get(shotIndex).night);
        try {
            apply(map, shots.get(shotIndex));
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private int motionFrame;

    /** Starts the mod's own camera bench (turn, tilt, zoom, pan, cut) on the middle of the test grid. */
    private void startBench(GuiWorldMap map) {
        try {
            apply(map, new Shot("bench", (OX + maxX) / 2.0, (OZ + maxZ) / 2.0, 45, 8));
            Method cam = GuiWorldMap.class.getDeclaredMethod("benchCamera");
            cam.setAccessible(true);
            Object camera = cam.invoke(map);
            Class<?> benchClass = Class.forName("WayFarMap.client.gui.IsoBench");
            Class<?> camClass = Class.forName("WayFarMap.client.gui.IsoBench$Camera");
            java.lang.reflect.Constructor<?> c = benchClass.getDeclaredConstructor(camClass, File.class);
            c.setAccessible(true);
            field("bench").set(map, c.newInstance(camera, out()));
            log("bench started");
            state = State.BENCH;
        } catch (Throwable t) {
            t.printStackTrace();
            log("bench failed to start: " + t);
            motionFrame = 0;
            state = State.MOTION;
        }
    }

    /**
     * Camera moves as a player makes them, photographed while they go (not waiting for the map to settle): a turn all
     * the way round, a zoom from the farthest to the nearest and back, a tilt, and a fast pan, every few frames.
     */
    private void motion(Minecraft mc, GuiWorldMap map) throws Exception {
        double cx = (OX + maxX) / 2.0, cz = (OZ + maxZ) / 2.0;
        int f = motionFrame++;
        String name = null;
        int seg = 240;
        if (f < seg) { // turn
            double t = f / (double) seg;
            apply(map, new Shot("turn", cx, cz, 45 + 360 * t, 8));
            if (f % 20 == 10) {
                name = String.format("turn-%03d", (int) (360 * t));
            }
        } else if (f < 2 * seg) { // zoom out to 1/8 and in to 64
            double t = (f - seg) / (double) seg;
            double scale = t < 0.5 ? 8 * Math.pow(0.125 / 8, t * 2) : 0.125 * Math.pow(64 / 0.125, (t - 0.5) * 2);
            apply(map, new Shot("zoom", cx, cz, 45, scale));
            if (f % 20 == 10) {
                name = String.format("zoom-%07.3f", scale);
            }
        } else if (f < 3 * seg) { // tilt 15..90 at a near zoom
            double t = (f - 2 * seg) / (double) seg;
            apply(map, new Shot("tilt", cx, cz, 45, 16));
            field("isoPitch").setDouble(null, 15 + 75 * t);
            if (f % 30 == 15) {
                name = String.format("tilt-%02d", (int) (15 + 75 * t));
            }
        } else if (f < 4 * seg) { // fast pan across the grid
            double t = (f - 3 * seg) / (double) seg;
            apply(map, new Shot("pan", OX + (maxX - OX) * t, cz, 45, 4));
            if (f % 30 == 15) {
                name = String.format("pan-%03d", (int) (100 * t));
            }
        } else if (f < 4 * seg + 400) { // settle at the end and photograph
            apply(map, new Shot("end", cx, cz, 45, 8));
            if (f == 4 * seg + 399) {
                name = "after-motion-settled";
            }
        } else {
            state = State.DONE;
            ticks = 0;
            return;
        }
        if (name != null) {
            ScreenShotHelper.saveScreenshot(
                out(),
                "ab-motion-" + name + ".png",
                mc.displayWidth,
                mc.displayHeight,
                mc.getFramebuffer());
        }
    }

    /** Copies the logs written elsewhere during the run into the results folder, marks it done and zips it. */
    private void collect(Minecraft mc) {
        File dir = out();
        File logs = new File(dir, "logs");
        try {
            File[] view = new File(mc.mcDataDir, "wayfarmap/logs").listFiles();
            for (File f : view == null ? new File[0] : view) {
                if (f.isFile() && f.lastModified() >= startedAt) {
                    org.apache.commons.io.FileUtils.copyFileToDirectory(f, logs);
                }
            }
            for (String name : new String[] { "logs/fml-client-latest.log", "logs/latest.log",
                "ForgeModLoader-client-0.log" }) {
                File f = new File(mc.mcDataDir, name);
                if (f.isFile()) {
                    org.apache.commons.io.FileUtils.copyFileToDirectory(f, logs);
                }
            }
            org.apache.commons.io.FileUtils.write(new File(dir, "DONE"), "finished " + new java.util.Date() + "\n");
            zip(dir, new File(mc.mcDataDir, "wayfarmap-test.zip"));
            System.out.println("[wayfarmap allblocks] results in " + dir + " and wayfarmap-test.zip");
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] collecting results failed: " + t);
        }
    }

    private static void zip(File dir, File to) throws java.io.IOException {
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(to))) {
            for (File f : org.apache.commons.io.FileUtils.listFiles(dir, null, true)) {
                String name = dir.getName() + "/" + dir.toURI()
                    .relativize(f.toURI())
                    .getPath();
                z.putNextEntry(new java.util.zip.ZipEntry(name));
                org.apache.commons.io.FileUtils.copyFile(f, z);
                z.closeEntry();
            }
        }
    }

    private static Field field(String name) throws Exception {
        Field f = GuiWorldMap.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private void apply(GuiWorldMap map, Shot s) throws Exception {
        field("welcome").setBoolean(map, false);
        field("welcomeWindowClosed").setBoolean(map, true);
        field("isoYaw").setDouble(null, s.yaw);
        field("isoPitch").setDouble(null, s.pitch);
        field("isoCut").setInt(null, s.cut);
        field("scale").setDouble(map, s.scale);
        field("zooming").setBoolean(map, false);
        field("followPaused").setBoolean(map, true);
        field("glideYaw").setDouble(map, Double.NaN);
        Method centerOn = GuiWorldMap.class.getDeclaredMethod("centerOn", double.class, double.class, double.class);
        centerOn.setAccessible(true);
        centerOn.invoke(map, s.x, G + 1.0, s.z);
    }

    // ---------------------------------------------------------------- server side

    /** One thing to place: a block item stack, or a fluid's block. */
    private static final class Entry {

        final String mod, label;
        final ItemStack stack;
        final Block fluid;

        Entry(String mod, String label, ItemStack stack, Block fluid) {
            this.mod = mod;
            this.label = label;
            this.stack = stack;
            this.fluid = fluid;
        }
    }

    private List<Entry> entries;
    private int placed;
    private PrintWriter layout;

    @SubscribeEvent
    public void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Runnable r;
        while ((r = serverTasks.poll()) != null) {
            try {
                r.run();
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
        if (built && ++sweepTicks % 20 == 0) {
            sweepBlockEntities();
        }
        if (!buildRequested || built) {
            return;
        }
        try {
            WorldServer w = MinecraftServer.getServer()
                .worldServerForDimension(0);
            if (entries == null) {
                w.getGameRules()
                    .setOrCreateGameRule("doDaylightCycle", "false");
                w.getGameRules()
                    .setOrCreateGameRule("doMobSpawning", "false");
                w.getGameRules()
                    .setOrCreateGameRule("doFireTick", "false");
                w.setWorldTime(6000);
                stopRandomTicks();
                entries = LIGHT_ONLY ? new ArrayList<>() : collect();
                layout = new PrintWriter(new FileWriter(new File(out(),
                    "allblocks-layout.tsv")));
                layout.println("x\tz\tmod\tname");
                System.out.println("[wayfarmap allblocks] entries: " + entries.size());
            }
            FakePlayer fake = FakePlayerFactory.getMinecraft(w);
            // The ground is cleared first, far round, then the grid placed on it.
            if (!clearClean(w, fake)) {
                return;
            }
            long end = System.nanoTime() + 40_000_000L;
            while (placed < entries.size() && System.nanoTime() < end) {
                Entry e = entries.get(placed);
                int col = placed % ROW, row = placed / ROW;
                int x = OX + col * 3, z = OZ + row * 2;
                maxX = Math.max(maxX, x + 2);
                maxZ = Math.max(maxZ, z + 1);
                for (int cx = (x >> 4); cx <= ((x + 1) >> 4); cx++) {
                    w.theChunkProviderServer.loadChunk(cx, z >> 4);
                }
                try {
                    if (e.fluid != null) {
                        // Sunk in the ground, glass under, a barrier lid over: gases rise and spread (steam's cloud
                        // covered the blocks round it), and nothing flows out.
                        Block lid = block("etfuturum:barrier", Blocks.glass);
                        for (int dx = 0; dx < 2; dx++) {
                            w.setBlock(x + dx, G - 1, z, Blocks.glass, 0, 2);
                            w.setBlock(x + dx, G, z, e.fluid, 0, 2);
                            w.setBlock(x + dx, G + 1, z, lid, 0, 2);
                        }
                    } else {
                        ItemBlock ib = (ItemBlock) e.stack.getItem();
                        int meta = ib.getMetadata(e.stack.getItemDamage());
                        for (int dx = 0; dx < 2; dx++) {
                            ItemStack copy = e.stack.copy();
                            fake.setCurrentItemOrArmor(0, copy);
                            ib.placeBlockAt(copy, fake, w, x + dx, G + 1, z, 1, 0.5F, 1F, 0.5F, meta);
                        }
                        if (drawsFar(w, x, z)) {
                            // Its picture would cover its neighbours': taken away, placed apart after the grid.
                            clearSpot(w, x, z);
                            far.add(e);
                            layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tMOVED (draws far)");
                            placed++;
                            continue;
                        }
                    }
                    layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label);
                    modSpots.computeIfAbsent(e.stack == null ? "~fluids" : e.mod, k -> new ArrayList<>())
                        .add(new int[] { x, z });
                } catch (Throwable t) {
                    layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tFAILED " + t);
                }
                placed++;
            }
            layout.flush();
            if (placed >= entries.size() && !placeFar(w, fake)) {
                return;
            }
            if (placed >= entries.size()) {
                buildScene(w, fake);
                removeMobs(w);
                w.theChunkProviderServer.unloadAllChunks();
                layout.close();
                System.out.println("[wayfarmap allblocks] placed " + placed);
                built = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("[wayfarmap allblocks] build failed: " + t);
            built = true;
        }
    }

    /** Blocks whose tile entity draws well past its own block, taken out of the grid. */
    private final List<Entry> far = new ArrayList<>();
    private int farPlaced;
    /** Apart from each other and from the grid: room for what they draw round them. */
    static final int FAR_STEP = 16, FAR_GAP = 24;

    /**
     * Whether a tile entity at the grid spot (the pair, and what they put above) draws more than two blocks past its
     * own block, or everywhere: a sphere, a beam, a hologram that would cover the blocks round it.
     */
    private static boolean drawsFar(WorldServer w, int x, int z) {
        for (int dx = 0; dx < 2; dx++) {
            for (int y = G + 1; y <= G + 4; y++) {
                net.minecraft.tileentity.TileEntity te = w.getTileEntity(x + dx, y, z);
                if (te == null) {
                    continue;
                }
                try {
                    net.minecraft.util.AxisAlignedBB b = te.getRenderBoundingBox();
                    if (b == null) {
                        continue;
                    }
                    if (b == net.minecraft.tileentity.TileEntity.INFINITE_EXTENT_AABB) {
                        return true;
                    }
                    double reach = Math.max(
                        Math.max(te.xCoord - b.minX, b.maxX - te.xCoord - 1),
                        Math.max(Math.max(te.zCoord - b.minZ, b.maxZ - te.zCoord - 1), b.maxY - te.yCoord - 1));
                    if (reach > 2) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    // A client-only lookup on the server's tile entity: left where it is.
                }
            }
        }
        return false;
    }

    /** Empties a grid spot: the pair and what they stand up into. */
    private static void clearSpot(WorldServer w, int x, int z) {
        for (int dx = 0; dx < 2; dx++) {
            for (int y = G + 4; y >= G + 1; y--) {
                w.removeTileEntity(x + dx, y, z);
                w.setBlock(x + dx, y, z, Blocks.air, 0, 2);
            }
        }
    }

    /**
     * Places the blocks that draw far south of the grid, each pair {@link #FAR_STEP} from the next, a share each tick.
     * True once done.
     */
    private boolean placeFar(WorldServer w, FakePlayer fake) {
        int perRow = ROW * 3 / FAR_STEP, z0 = OZ + (entries.size() / ROW + 1) * 2 + FAR_GAP;
        long end = System.nanoTime() + 40_000_000L;
        while (farPlaced < far.size() && System.nanoTime() < end) {
            Entry e = far.get(farPlaced);
            int x = OX + (farPlaced % perRow) * FAR_STEP, z = z0 + (farPlaced / perRow) * FAR_STEP;
            maxX = Math.max(maxX, x + 2);
            maxZ = Math.max(maxZ, z + 1);
            for (int cx = (x >> 4); cx <= ((x + 1) >> 4); cx++) {
                w.theChunkProviderServer.loadChunk(cx, z >> 4);
                clearChunk(w, cx, z >> 4);
            }
            try {
                ItemBlock ib = (ItemBlock) e.stack.getItem();
                int meta = ib.getMetadata(e.stack.getItemDamage());
                for (int dx = 0; dx < 2; dx++) {
                    ItemStack copy = e.stack.copy();
                    fake.setCurrentItemOrArmor(0, copy);
                    ib.placeBlockAt(copy, fake, w, x + dx, G + 1, z, 1, 0.5F, 1F, 0.5F, meta);
                }
                layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tdraws far");
                modSpots.computeIfAbsent(e.mod, k -> new ArrayList<>())
                    .add(new int[] { x, z });
            } catch (Throwable t) {
                layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tdraws far, FAILED " + t);
            }
            farPlaced++;
        }
        if (farPlaced < far.size()) {
            return false;
        }
        if (!far.isEmpty() && farLogged++ == 0) {
            System.out.println("[wayfarmap allblocks] " + far.size() + " blocks that draw far placed apart");
        }
        return true;
    }

    private int farLogged;

    /**
     * No block gets random ticks from here on: saplings don't grow, crops don't ripen, grass and leaves stay as they
     * are, ice doesn't melt. A chunk section counts its blocks that want them as they are placed, so this is done before
     * anything is placed.
     */
    private static void stopRandomTicks() {
        Field f = ReflectionHelper.findField(Block.class, "needsRandomTick", "field_149789_z");
        int n = 0;
        for (Object o : Block.blockRegistry) {
            try {
                if (f.getBoolean(o)) {
                    f.setBoolean(o, false);
                    n++;
                }
            } catch (Throwable ignored) {}
        }
        System.out.println("[wayfarmap allblocks] random ticks stopped for " + n + " blocks");
    }

    private final java.util.Set<Long> cleared = new java.util.HashSet<>();
    private List<int[]> toClear, toLoad;
    private boolean unloaded;

    /**
     * Clears the ground round the grid and the scenes far out (what the cameras see up to the fog), a share each tick.
     * True once done.
     */
    private boolean clearClean(WorldServer w, FakePlayer fake) {
        if (toClear == null) {
            toClear = new ArrayList<>();
            toLoad = new ArrayList<>();
            int pad = 8;
            if (!LIGHT_ONLY) {
                int gridX = OX + ROW * 3, gridZ = OZ + (entries.size() / ROW + 1) * 2;
                for (int cx = (OX >> 4) - pad; cx <= (gridX >> 4) + pad; cx++) {
                    for (int cz = (OZ >> 4) - pad; cz <= (gridZ >> 4) + pad; cz++) {
                        toClear.add(new int[] { cx, cz });
                    }
                }
            }
            pad = 10;
            for (int cx = ((LX - 60) >> 4) - pad; cx <= ((LX + 90) >> 4) + pad; cx++) {
                for (int cz = ((LZ - 60) >> 4) - pad; cz <= ((LZ + 40) >> 4) + pad; cz++) {
                    toClear.add(new int[] { cx, cz });
                }
            }
            // First every chunk and those round it, so the world has decorated them (trees come then), then clear.
            java.util.Set<Long> seen = new java.util.HashSet<>();
            for (int[] c : toClear) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (seen.add(((long) (c[0] + dx) << 32) ^ ((c[1] + dz) & 0xffffffffL))) {
                            toLoad.add(new int[] { c[0] + dx, c[1] + dz });
                        }
                    }
                }
            }
            System.out.println("[wayfarmap allblocks] loading " + toLoad.size() + ", clearing " + toClear.size()
                + " chunks");
        }
        long end = System.nanoTime() + 40_000_000L;
        while (!toLoad.isEmpty() && System.nanoTime() < end) {
            int[] c = toLoad.remove(toLoad.size() - 1);
            w.theChunkProviderServer.loadChunk(c[0], c[1]);
        }
        if (!toLoad.isEmpty()) {
            return false;
        }
        while (!toClear.isEmpty() && System.nanoTime() < end) {
            int[] c = toClear.remove(toClear.size() - 1);
            w.theChunkProviderServer.loadChunk(c[0], c[1]);
            clearChunk(w, c[0], c[1]);
        }
        if (toClear.isEmpty() && !unloaded) {
            // A thousand chunks held for nothing: the game ran out of memory with them.
            unloaded = true;
            w.theChunkProviderServer.unloadAllChunks();
        }
        return toClear.isEmpty();
    }

    private int sweepTicks;

    /**
     * Entities that carry a block and set it down again (OpenBlocks' lifted blocks, falling sand): a block placed
     * by one, through a fake player, crashed the server in another mod's place handler. They go as soon as seen.
     */
    private static void sweepBlockEntities() {
        WorldServer w = MinecraftServer.getServer()
            .worldServerForDimension(0);
        if (w == null) {
            return;
        }
        for (Object o : new ArrayList<Object>(w.loadedEntityList)) {
            if (o instanceof net.minecraft.entity.item.EntityFallingBlock || o.getClass()
                .getSimpleName()
                .endsWith("EntityBlock")) {
                ((net.minecraft.entity.Entity) o).setDead();
            }
        }
    }

    /** Mobs and animals the world's generation put there: away, so none stands in a picture. */
    private static void removeMobs(WorldServer w) {
        int n = 0;
        for (Object o : new ArrayList<Object>(w.loadedEntityList)) {
            if (o instanceof net.minecraft.entity.EntityLiving) {
                ((net.minecraft.entity.Entity) o).setDead();
                n++;
            }
        }
        System.out.println("[wayfarmap allblocks] removed " + n + " mobs");
    }

    /** An item by its registry name, or the first whose name holds {@code part} (a door item before its block). */
    private static Item item(String exact, String mod, String part) {
        Object o = exact == null ? null : Item.itemRegistry.getObject(exact);
        if (o instanceof Item) {
            return (Item) o;
        }
        Item block = null;
        for (Object k : Item.itemRegistry.getKeys()) {
            String name = String.valueOf(k);
            if (name.startsWith(mod + ":") && name.toLowerCase()
                .contains(part.toLowerCase())) {
                Item it = (Item) Item.itemRegistry.getObject(name);
                if (!(it instanceof ItemBlock)) {
                    return it;
                }
                if (block == null) {
                    block = it;
                }
            }
        }
        return block;
    }

    /**
     * Uses a stack as a player would, standing two blocks back and looking along {@code yaw} (Minecraft's: 0 south, 90
     * west, 180 north, 270 east): a block item goes right at x y z, anything else (doors) onto the top of the block
     * under it.
     */
    private static boolean use(WorldServer w, FakePlayer fake, ItemStack stack, int x, int y, int z, float yaw) {
        if (stack == null || stack.getItem() == null) {
            return false;
        }
        double r = Math.toRadians(yaw);
        fake.setLocationAndAngles(x + 0.5 + Math.sin(r) * 2, y, z + 0.5 - Math.cos(r) * 2, yaw, 10);
        fake.rotationYawHead = yaw;
        ItemStack copy = stack.copy();
        fake.setCurrentItemOrArmor(0, copy);
        try {
            if (copy.getItem() instanceof ItemBlock) {
                return copy.tryPlaceItemIntoWorld(fake, w, x, y, z, 1, 0.5F, 0.5F, 0.5F);
            }
            return copy.tryPlaceItemIntoWorld(fake, w, x, y - 1, z, 1, 0.5F, 1F, 0.5F);
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] using " + stack + " at " + x + " " + y + " " + z + " failed: " + t);
            return false;
        }
    }

    /** An ArchitectureCraft shape of a base block, by the shape's name; null without the mod. */
    private static ItemStack shape(String shapeName, String base, int baseMeta) {
        Item it = item("ArchitectureCraft:shape", "ArchitectureCraft", "shape");
        if (it == null) {
            return null;
        }
        try {
            Class<?> c = Class.forName("gcewing.architecture.common.shape.Shape");
            for (Object v : c.getEnumConstants()) {
                if (((Enum<?>) v).name()
                    .equals(shapeName)) {
                    ItemStack st = new ItemStack(it);
                    net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                    tag.setInteger("Shape", c.getField("id")
                        .getInt(v));
                    tag.setString("BaseName", base);
                    tag.setInteger("BaseData", baseMeta);
                    st.setTagCompound(tag);
                    return st;
                }
            }
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] no shape " + shapeName + ": " + t);
        }
        return null;
    }

    private static Block block(String name, Block fallback) {
        Object b = Block.blockRegistry.getObject(name);
        return b instanceof Block && b != Blocks.air ? (Block) b : fallback;
    }

    /** Takes away what the world's generation put on the flat ground (mods' trees and buildings), once a chunk. */
    private void clearChunk(WorldServer w, int cx, int cz) {
        if (!cleared.add(((long) cx << 32) ^ (cz & 0xffffffffL))) {
            return;
        }
        for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                int h = w.getHeightValue(x, z);
                for (int y = h; y > G; y--) {
                    if (!w.isAirBlock(x, y, z)) {
                        w.setBlock(x, y, z, Blocks.air, 0, 2);
                    }
                }
            }
        }
    }

    private static void set(WorldServer w, int x, int y, int z, Block b, int meta) {
        w.setBlock(x, y, z, b, meta, 2);
    }

    private static void column(WorldServer w, int x, int z, int y0, int y1, Block b, int meta) {
        for (int y = y0; y <= y1; y++) {
            set(w, x, y, z, b, meta);
        }
    }

    private static void fill(WorldServer w, int x0, int y0, int z0, int x1, int y1, int z1, Block b, int meta) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    set(w, x, y, z, b, meta);
                }
            }
        }
    }

    /**
     * The lighting scene round {@link #LX}, {@link #LZ}: large plain forms of one light block (white concrete), so that
     * light and shade alone show: a cube with a wall stepping down its side, a tower under a wide overhang, walls
     * running at 45 degrees, 2 to 1 and 3 to 1, a stepped pyramid, an arch, a closed room lit inside, an L of walls (an
     * inner and an outer corner), a cylinder, a sphere, a ramp of ArchitectureCraft roof tiles, a corridor half roofed
     * with glass, and walls of glass before and among them.
     */
    private void buildScene(WorldServer w, FakePlayer fake) {
        for (int cx = (LX - 60) >> 4; cx <= (LX + 90) >> 4; cx++) {
            for (int cz = (LZ - 60) >> 4; cz <= (LZ + 40) >> 4; cz++) {
                w.theChunkProviderServer.loadChunk(cx, cz);
            }
        }
        Block m = block("etfuturum:concrete", Blocks.quartz_block);
        int mm = 0;
        Block glass = Blocks.stained_glass, light = Blocks.glowstone;
        int y0 = G + 1, x = LX, z = LZ;
        // Cube 20 x 20 x 16, a wall along its east side stepping down a block a block.
        fill(w, x - 44, y0, z - 44, x - 25, y0 + 15, z - 25, m, mm);
        for (int i = 0; i < 20; i++) {
            fill(w, x - 24, y0, z - 44 + i, x - 24, y0 + 15 - i, z - 44 + i, m, mm);
        }
        // Glass wall before the cube.
        fill(w, x - 44, y0, z - 21, x - 25, y0 + 7, z - 21, glass, 3);
        // Tower 8 x 8 x 24 under an overhang 20 x 20, 4 thick, a light under it.
        fill(w, x - 16, y0, z - 44, x - 9, y0 + 23, z - 37, m, mm);
        fill(w, x - 22, y0 + 20, z - 50, x - 3, y0 + 23, z - 31, m, mm);
        set(w, x - 5, y0, z - 33, light, 0);
        // Walls 12 high, one block thick: 45 degrees, 2 to 1, 3 to 1.
        for (int i = 0; i < 24; i++) {
            fill(w, x - 44 + i, y0, z - 16 + i, x - 44 + i, y0 + 11, z - 16 + i, m, mm);
        }
        for (int i = 0; i < 15; i++) {
            fill(w, x - 16 + 2 * i, y0, z - 16 + i, x - 15 + 2 * i, y0 + 11, z - 16 + i, m, mm);
        }
        for (int i = 0; i < 15; i++) {
            fill(w, x + 16 + 3 * i, y0, z - 16 + i, x + 18 + 3 * i, y0 + 11, z - 16 + i, m, mm);
        }
        // Stepped pyramid 21 x 21, ten steps.
        for (int k = 0; k < 10; k++) {
            fill(w, x + 14 + k, y0 + k, z - 44 + k, x + 34 - k, y0 + k, z - 24 - k, m, mm);
        }
        // Arch: two pillars and a span 3 thick.
        fill(w, x + 40, y0, z - 44, x + 42, y0 + 9, z - 42, m, mm);
        fill(w, x + 40, y0, z - 28, x + 42, y0 + 9, z - 26, m, mm);
        fill(w, x + 40, y0 + 10, z - 44, x + 42, y0 + 12, z - 26, m, mm);
        // Closed room 12 x 12, a door to the south, a slit window to the east, a light inside.
        fill(w, x + 48, y0, z - 44, x + 59, y0 + 8, z - 33, m, mm);
        fill(w, x + 49, y0, z - 43, x + 58, y0 + 7, z - 34, Blocks.air, 0);
        fill(w, x + 53, y0, z - 33, x + 54, y0 + 2, z - 33, Blocks.air, 0);
        fill(w, x + 59, y0 + 2, z - 40, x + 59, y0 + 5, z - 40, Blocks.air, 0);
        set(w, x + 50, y0, z - 42, light, 0);
        // An L of walls 10 high, 2 thick: an inner and an outer corner.
        fill(w, x + 66, y0, z - 24, x + 81, y0 + 9, z - 23, m, mm);
        fill(w, x + 66, y0, z - 24, x + 67, y0 + 9, z - 9, m, mm);
        // Cylinder of radius 8, 14 high; a sphere of radius 7 on the ground.
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                if (dx * dx + dz * dz <= 64 + 4) {
                    fill(w, x - 30 + dx, y0, z + 22 + dz, x - 30 + dx, y0 + 13, z + 22 + dz, m, mm);
                }
                for (int dy = -7; dy <= 7; dy++) {
                    if (dx * dx + dy * dy + dz * dz <= 49 + 3) {
                        set(w, x + dx, y0 + 7 + dy, z + 22 + dz, m, mm);
                    }
                }
            }
        }
        // A ramp: roof tiles of the same concrete rising toward the north, solid under.
        String base = String.valueOf(Block.blockRegistry.getNameForObject(m));
        for (int k = 0; k < 8; k++) {
            for (int px = x + 15; px <= x + 26; px++) {
                int pz = z + 22 - k;
                if (k > 0) {
                    fill(w, px, y0, pz, px, y0 + k - 1, pz, m, mm);
                }
                // ArchitectureCraft takes only some blocks as a shape's material: the nearest light one it takes.
                for (String[] mat : new String[][] { { base, "0" }, { "minecraft:quartz_block", "0" },
                    { "minecraft:wool", "0" }, { "minecraft:stone", "0" } }) {
                    if (use(w, fake, shape("RoofTile", mat[0], Integer.parseInt(mat[1])), px, y0 + k, pz, 180)
                        && !w.isAirBlock(px, y0 + k, pz)) {
                        break;
                    }
                }
            }
        }
        // A screen of glass panes.
        fill(w, x + 30, y0, z + 10, x + 45, y0 + 5, z + 10, Blocks.glass_pane, 0);
        // Corridor 24 long, closed and lit at its west end, roofed with concrete then glass.
        fill(w, x + 35, y0, z + 18, x + 58, y0 + 3, z + 21, m, mm);
        fill(w, x + 36, y0, z + 19, x + 58, y0 + 2, z + 20, Blocks.air, 0);
        fill(w, x + 47, y0 + 3, z + 19, x + 58, y0 + 3, z + 20, glass, 0);
        set(w, x + 36, y0, z + 19, light, 0);
        System.out.println("[wayfarmap allblocks] scene built at " + LX + " " + LZ + " of " + base);
    }

    /** Blocks that act on the world by themselves: blow up, spread, eat blocks, open portals, spawn mobs. */
    private static final java.util.regex.Pattern UNSAFE = java.util.regex.Pattern.compile(
        "(?i)hole|tnt|nuke|nuclear_bomb|explos|bomb|charge|fire|portal|taint|flux|spawner|rift|eldritch|void_?gate|"
            + "teleport|anchor|meteor|blackhole|singularity_?bomb|mine$|landmine|hungry|creative_?dimension|vortex|golden_?egg");

    /** Every block item sub-type and every fluid block, grouped by mod. */
    private static List<Entry> collect() {
        Map<String, List<Entry>> byMod = new TreeMap<>();
        for (Object o : Item.itemRegistry) {
            if (!(o instanceof ItemBlock)) {
                continue;
            }
            Item item = (Item) o;
            Block block = Block.getBlockFromItem(item);
            if (block == null || block == Blocks.air || block instanceof BlockLiquid) {
                continue;
            }
            String id = Item.itemRegistry.getNameForObject(item);
            if (id != null && UNSAFE.matcher(id + " " + block.getUnlocalizedName()).find()) {
                System.out.println("[wayfarmap allblocks] skipped (acts by itself): " + id);
                continue;
            }
            String mod = id == null || id.indexOf(':') < 0 ? "minecraft" : id.substring(0, id.indexOf(':'));
            List<ItemStack> subs = new ArrayList<>();
            try {
                item.getSubItems(item, item.getCreativeTab(), subs);
            } catch (Throwable t) {
                subs.clear();
            }
            if (subs.isEmpty()) {
                subs.add(new ItemStack(item));
            }
            List<Entry> list = byMod.computeIfAbsent(mod, k -> new ArrayList<>());
            int n = 0;
            for (ItemStack s : subs) {
                if (s == null || s.getItem() != item) {
                    continue;
                }
                if (++n > PER_ITEM) {
                    System.out.println("[wayfarmap allblocks] " + id + ": only the first " + PER_ITEM + " of "
                        + subs.size());
                    break;
                }
                list.add(new Entry(mod, id + "@" + s.getItemDamage(), s, null));
            }
        }
        for (Fluid f : FluidRegistry.getRegisteredFluids()
            .values()) {
            Block b = f.getBlock();
            if (b == null) {
                continue;
            }
            GameRegistry.UniqueIdentifier u = GameRegistry.findUniqueIdentifierFor(b);
            String mod = u == null ? "minecraft" : u.modId;
            byMod.computeIfAbsent("~fluids", k -> new ArrayList<>())
                .add(new Entry(mod, "fluid:" + f.getName(), null, b));
        }
        List<Entry> all = new ArrayList<>();
        for (List<Entry> l : byMod.values()) {
            all.addAll(l);
        }
        return all;
    }
}
