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
 * block item of every mod (each sub-type as a pair, so connected textures, pipes and fences join), a pool of every fluid,
 * then photographs the same regions in game and on the 3D map ({@code screenshots/ab-*.png}), writes
 * {@code allblocks-layout.tsv} (what stands where) and quits. Far from the grid stands a lighting scene (walls of many
 * materials, diagonal walls, a roof, a closed room, a dark corridor), photographed on its own by day, by night and cut
 * open; {@code -Dwayfarmap.allBlocksTest.lightOnly=true} builds and photographs only that. Nothing grows: random block
 * ticks are off and trees may not grow, so saplings stay saplings. The in-game camera looks along the map's own view
 * (heading, tilt, the same middle and about the same width of world), narrow, so both pictures line up.
 */
public final class AllBlocksTest {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.allBlocksTest");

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

    private void planLight() {
        double ox = LX + 8, oz = LZ + 2;
        for (int yaw : new int[] { 45, 135, 225, 315 }) {
            shots.add(new Shot("light-overview-yaw" + yaw, ox, oz, yaw, 6));
        }
        shots.add(new Shot("light-overview-pitch60", ox, oz, 45, 6).pitch(60));
        shots.add(new Shot("light-overview-night", ox, oz, 45, 6).night());
        Object[][] spots = { { "walls", LX, LZ - 24 }, { "diagonals", LX - 22, LZ + 0 },
            { "roof", LX + 8.5, LZ - 3.5 }, { "room", LX + 24, LZ - 4 }, { "corridor", LX + 46, LZ - 4.5 },
            { "lava-ring", LX + 4, LZ + 15 }, { "stairs-slabs", LX - 8, LZ + 28 } };
        for (Object[] sp : spots) {
            String n = (String) sp[0];
            double x = ((Number) sp[1]).doubleValue(), z = ((Number) sp[2]).doubleValue();
            shots.add(new Shot("light-" + n + "-yaw45", x, z, 45, 16));
            shots.add(new Shot("light-" + n + "-yaw225", x, z, 225, 16));
        }
        shots.add(new Shot("light-diagonals-yaw0", LX - 22, LZ, 0, 16));
        shots.add(new Shot("light-diagonals-yaw90", LX - 22, LZ, 90, 16));
        shots.add(new Shot("light-room-cut67-yaw45", LX + 24, LZ - 4, 45, 16).cut(67));
        shots.add(new Shot("light-room-cut67-yaw225", LX + 24, LZ - 4, 225, 16).cut(67));
        shots.add(new Shot("light-corridor-cut66-yaw45", LX + 46, LZ - 4.5, 45, 16).cut(66));
        shots.add(new Shot("light-corridor-cut66-yaw225", LX + 46, LZ - 4.5, 225, 16).cut(66));
        shots.add(new Shot("light-diagonals-night", LX - 22, LZ, 45, 16).night());
        shots.add(new Shot("light-roof-night", LX + 8.5, LZ - 3.5, 45, 16).night());
        shots.add(new Shot("light-walls-night", LX, LZ - 24, 45, 16).night());
        shots.add(new Shot("light-room-cut67-night", LX + 24, LZ - 4, 45, 16).cut(67)
            .night());
        shots.add(new Shot("light-corridor-cut66-night", LX + 46, LZ - 4.5, 45, 16).cut(66)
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
                        log = new PrintWriter(new FileWriter(new File(mc.mcDataDir, "allblocks.log")));
                        Config.record3d = true;
                        Config.isoWholeChunks = true;
                        Config.logView3d = true;
                        Config.setMapMode(true, Config.DISPLAY_BLOCKS);
                        mc.gameSettings.pauseOnLostFocus = false;
                        mc.gameSettings.renderDistanceChunks = 16;
                        mc.getSaveLoader()
                            .deleteWorldDirectory("wfall");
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
                    mc.mcDataDir,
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
                    mc.mcDataDir,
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
            field("bench").set(map, c.newInstance(camera, Minecraft.getMinecraft().mcDataDir));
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
                mc.mcDataDir,
                "ab-motion-" + name + ".png",
                mc.displayWidth,
                mc.displayHeight,
                mc.getFramebuffer());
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
                layout = new PrintWriter(new FileWriter(new File(Minecraft.getMinecraft().mcDataDir,
                    "allblocks-layout.tsv")));
                layout.println("x\tz\tmod\tname");
                System.out.println("[wayfarmap allblocks] entries: " + entries.size());
            }
            FakePlayer fake = FakePlayerFactory.getMinecraft(w);
            long end = System.nanoTime() + 40_000_000L;
            while (placed < entries.size() && System.nanoTime() < end) {
                Entry e = entries.get(placed);
                int col = placed % ROW, row = placed / ROW;
                int x = OX + col * 3, z = OZ + row * 2;
                maxX = Math.max(maxX, x + 2);
                maxZ = Math.max(maxZ, z + 1);
                for (int cx = (x >> 4); cx <= ((x + 1) >> 4); cx++) {
                    w.theChunkProviderServer.loadChunk(cx, z >> 4);
                    clearChunk(w, cx, z >> 4);
                }
                try {
                    if (e.fluid != null) {
                        for (int dx = 0; dx < 2; dx++) {
                            w.setBlock(x + dx, G - 1, z, Blocks.glass, 0, 2);
                            w.setBlock(x + dx, G, z, e.fluid, 0, 2);
                        }
                    } else {
                        ItemBlock ib = (ItemBlock) e.stack.getItem();
                        int meta = ib.getMetadata(e.stack.getItemDamage());
                        for (int dx = 0; dx < 2; dx++) {
                            ItemStack copy = e.stack.copy();
                            fake.setCurrentItemOrArmor(0, copy);
                            ib.placeBlockAt(copy, fake, w, x + dx, G + 1, z, 1, 0.5F, 1F, 0.5F, meta);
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
            if (placed >= entries.size()) {
                buildLighting(w);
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

    /**
     * The lighting scene around {@link #LX}, {@link #LZ}: walls of many materials with a torch before each, diagonal
     * walls (45 degrees and 2 to 1), a roof on pillars with lights under it, a closed room lit by one torch through a
     * window, a long dark corridor lit at one end, lava by a wall, a round wall round a light, stairs, slabs, snow and
     * carpets between torches.
     */
    private void buildLighting(WorldServer w) {
        for (int cx = (LX - 60) >> 4; cx <= (LX + 70) >> 4; cx++) {
            for (int cz = (LZ - 40) >> 4; cz <= (LZ + 40) >> 4; cz++) {
                w.theChunkProviderServer.loadChunk(cx, cz);
                clearChunk(w, cx, cz);
            }
        }
        int top = G + 1;
        Block torch = Blocks.torch;
        // Walls of materials, each 5 long and 4 high, a torch on the ground before it.
        Object[][] mats = { { Blocks.stone, 0 }, { Blocks.cobblestone, 0 }, { Blocks.planks, 0 }, { Blocks.wool, 0 },
            { Blocks.glass, 0 }, { Blocks.leaves, 4 }, { Blocks.ice, 0 }, { Blocks.glowstone, 0 },
            { Blocks.brick_block, 0 }, { Blocks.sandstone, 0 }, { Blocks.quartz_block, 0 }, { Blocks.obsidian, 0 },
            { Blocks.double_stone_slab, 0 }, { Blocks.stained_hardened_clay, 14 }, { Blocks.stained_glass, 11 } };
        int wz = LZ - 24;
        for (int i = 0; i < mats.length; i++) {
            int x0 = LX - 44 + i * 6;
            for (int dx = 0; dx < 5; dx++) {
                column(w, x0 + dx, wz, top, top + 3, (Block) mats[i][0], (Integer) mats[i][1]);
            }
            set(w, x0 + 2, top, wz + 2, torch, 5);
        }
        // Diagonal walls: stone, glass and wool at 45 degrees, stone bricks at 2 to 1; torches along the stone one.
        int bx = LX - 36, bz = LZ - 8;
        for (int i = 0; i < 16; i++) {
            column(w, bx + i, bz + i, top, top + 3, Blocks.stone, 0);
            column(w, bx + 6 + i, bz + i, top, top + 3, Blocks.glass, 0);
            column(w, bx + 12 + i, bz + i, top, top + 3, Blocks.wool, 0);
            if (i % 4 == 1) {
                set(w, bx + i - 1, top, bz + i + 1, torch, 5);
            }
        }
        for (int i = 0; i < 10; i++) {
            column(w, bx + 20 + 2 * i, bz + i, top, top + 3, Blocks.stonebrick, 0);
            column(w, bx + 21 + 2 * i, bz + i, top, top + 3, Blocks.stonebrick, 0);
        }
        // A roof on four pillars, a torch and glowstone under it.
        for (int x = LX + 4; x <= LX + 13; x++) {
            for (int z = LZ - 8; z <= LZ + 1; z++) {
                set(w, x, top + 4, z, Blocks.stone, 0);
            }
        }
        for (int[] c : new int[][] { { LX + 4, LZ - 8 }, { LX + 13, LZ - 8 }, { LX + 4, LZ + 1 },
            { LX + 13, LZ + 1 } }) {
            column(w, c[0], c[1], top, top + 3, Blocks.planks, 0);
        }
        set(w, LX + 6, top, LZ - 6, torch, 5);
        set(w, LX + 11, top, LZ - 1, Blocks.glowstone, 0);
        // A closed room, one window to the south, one torch inside.
        for (int x = LX + 20; x <= LX + 28; x++) {
            for (int z = LZ - 8; z <= LZ; z++) {
                boolean wall = x == LX + 20 || x == LX + 28 || z == LZ - 8 || z == LZ;
                for (int y = top; y <= top + 4; y++) {
                    set(w, x, y, z, wall ? Blocks.cobblestone : Blocks.air, 0);
                }
                set(w, x, top + 5, z, Blocks.cobblestone, 0);
            }
        }
        set(w, LX + 24, top + 1, LZ, Blocks.glass, 0);
        set(w, LX + 24, top + 2, LZ, Blocks.glass, 0);
        set(w, LX + 21, top, LZ - 7, torch, 5);
        // A long corridor, closed at the west end where its torch is, open at the east end.
        for (int x = LX + 34; x <= LX + 57; x++) {
            for (int z = LZ - 6; z <= LZ - 3; z++) {
                boolean wall = z == LZ - 6 || z == LZ - 3 || x == LX + 34;
                for (int y = top; y <= top + 2; y++) {
                    set(w, x, y, z, wall ? Blocks.stone : Blocks.air, 0);
                }
                set(w, x, top + 3, z, Blocks.stone, 0);
            }
        }
        set(w, LX + 35, top, LZ - 5, torch, 5);
        // Lava before a quartz wall.
        for (int x = LX - 8; x <= LX - 2; x++) {
            column(w, x, LZ + 12, top, top + 3, Blocks.quartz_block, 0);
        }
        for (int x = LX - 6; x <= LX - 4; x++) {
            for (int z = LZ + 14; z <= LZ + 16; z++) {
                set(w, x, G, z, Blocks.lava, 0);
            }
        }
        // A round wall of radius 6 round a glowstone.
        int rx = LX + 12, rz = LZ + 16;
        for (int dx = -7; dx <= 7; dx++) {
            for (int dz = -7; dz <= 7; dz++) {
                if (Math.abs(Math.sqrt(dx * dx + dz * dz) - 6) < 0.5) {
                    column(w, rx + dx, rz + dz, top, top + 2, Blocks.stonebrick, 0);
                }
            }
        }
        set(w, rx, top, rz, Blocks.glowstone, 0);
        // Stairs of every facing, bottom and top slabs, snow layers and carpets, torches between.
        int sz = LZ + 28;
        for (int i = 0; i < 8; i++) {
            set(w, LX - 24 + i, top, sz, Blocks.stone_stairs, i);
            set(w, LX - 24 + i, top, sz + 2, Blocks.oak_stairs, i);
            set(w, LX - 14 + i, top, sz, Blocks.stone_slab, i % 2 == 0 ? 0 : 8);
            set(w, LX - 14 + i, top, sz + 2, Blocks.wooden_slab, i % 2 == 0 ? 0 : 8);
            set(w, LX - 4 + i, top, sz, Blocks.snow_layer, i);
            set(w, LX - 4 + i, top, sz + 2, Blocks.carpet, i);
        }
        for (int x = LX - 24; x <= LX + 4; x += 5) {
            set(w, x, top, sz + 1, torch, 5);
        }
        System.out.println("[wayfarmap allblocks] lighting scene built at " + LX + " " + LZ);
    }

    /** Blocks that act on the world by themselves: blow up, spread, eat blocks, open portals, spawn mobs. */
    private static final java.util.regex.Pattern UNSAFE = java.util.regex.Pattern.compile(
        "(?i)hole|tnt|nuke|nuclear_bomb|explos|bomb|charge|fire|portal|taint|flux|spawner|rift|eldritch|void_?gate|"
            + "teleport|anchor|meteor|blackhole|singularity_?bomb|mine$|landmine|hungry|creative_?dimension");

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
