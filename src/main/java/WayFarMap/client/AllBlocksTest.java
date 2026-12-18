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
 * {@code allblocks-layout.tsv} (what stands where) and quits. Far from the grid stands a scene of mods' blocks (walls of
 * every kind of see-through block with mods' lights, diagonal walls, houses of ArchitectureCraft, Chisel, MalisisDoors
 * and Carpenter's Blocks, a corridor, every ArchitectureCraft shape and door), photographed on its own by day, by night
 * and cut open; {@code -Dwayfarmap.allBlocksTest.lightOnly=true} builds and photographs only that. The ground round both
 * is cleared of what the world's generation put there. Nothing grows: random block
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

    /** The scene's shots: the whole of it from four sides, above and by night, then each part close. */
    private void planLight() {
        double ox = LX, oz = LZ - 14;
        for (int yaw : new int[] { 45, 135, 225, 315 }) {
            shots.add(new Shot("light-overview-yaw" + yaw, ox, oz, yaw, 5));
        }
        shots.add(new Shot("light-overview-pitch60", ox, oz, 45, 5).pitch(60));
        shots.add(new Shot("light-overview-night", ox, oz, 45, 5).night());
        Object[][] spots = { { "glass-rows12", LX, LZ - 45.5 }, { "glass-rows34", LX, LZ - 35.5 },
            { "glass-rows56", LX, LZ - 25.5 }, { "diagonals", LX - 30, LZ - 6 }, { "house-ac", LX + 4, LZ - 5 },
            { "house-carpenters", LX + 17, LZ - 5 }, { "corridor", LX + 40, LZ - 5.5 },
            { "shapes-west", LX - 20, LZ + 10 }, { "shapes-east", LX + 20, LZ + 10 },
            { "shapes-planks", LX - 20, LZ + 14 }, { "doors", LX - 18, LZ + 20 } };
        for (Object[] sp : spots) {
            String n = (String) sp[0];
            double x = ((Number) sp[1]).doubleValue(), z = ((Number) sp[2]).doubleValue();
            shots.add(new Shot("light-" + n + "-yaw45", x, z, 45, 16));
            shots.add(new Shot("light-" + n + "-yaw225", x, z, 225, 16));
        }
        shots.add(new Shot("light-diagonals-yaw0", LX - 30, LZ - 6, 0, 16));
        shots.add(new Shot("light-diagonals-yaw90", LX - 30, LZ - 6, 90, 16));
        shots.add(new Shot("light-houses-cut67-yaw45", LX + 10, LZ - 5, 45, 16).cut(67));
        shots.add(new Shot("light-houses-cut67-yaw225", LX + 10, LZ - 5, 225, 16).cut(67));
        shots.add(new Shot("light-corridor-cut66-yaw45", LX + 40, LZ - 5.5, 45, 16).cut(66));
        shots.add(new Shot("light-corridor-cut66-yaw225", LX + 40, LZ - 5.5, 225, 16).cut(66));
        shots.add(new Shot("light-glass-rows12-night", LX, LZ - 45.5, 45, 16).night());
        shots.add(new Shot("light-glass-rows56-night", LX, LZ - 25.5, 45, 16).night());
        shots.add(new Shot("light-diagonals-night", LX - 30, LZ - 6, 45, 16).night());
        shots.add(new Shot("light-house-ac-night", LX + 4, LZ - 5, 45, 16).night());
        shots.add(new Shot("light-houses-cut67-night", LX + 10, LZ - 5, 45, 16).cut(67)
            .night());
        shots.add(new Shot("light-corridor-cut66-night", LX + 40, LZ - 5.5, 45, 16).cut(66)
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
            if (placed >= entries.size() && clearClean(w, fake)) {
                buildScene(w, fake);
                removeMobs(w);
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
    private List<int[]> toClear;

    /**
     * Clears the ground round the grid and the scenes far out (what the cameras see up to the fog), a share each tick.
     * True once done.
     */
    private boolean clearClean(WorldServer w, FakePlayer fake) {
        if (toClear == null) {
            toClear = new ArrayList<>();
            int pad = 8;
            if (!LIGHT_ONLY) {
                for (int cx = (OX >> 4) - pad; cx <= (maxX >> 4) + pad; cx++) {
                    for (int cz = (OZ >> 4) - pad; cz <= (maxZ >> 4) + pad; cz++) {
                        toClear.add(new int[] { cx, cz });
                    }
                }
            }
            pad = 10;
            for (int cx = ((LX - 60) >> 4) - pad; cx <= ((LX + 70) >> 4) + pad; cx++) {
                for (int cz = ((LZ - 60) >> 4) - pad; cz <= ((LZ + 40) >> 4) + pad; cz++) {
                    toClear.add(new int[] { cx, cz });
                }
            }
            System.out.println("[wayfarmap allblocks] clearing " + toClear.size() + " chunks");
        }
        long end = System.nanoTime() + 40_000_000L;
        while (!toClear.isEmpty() && System.nanoTime() < end) {
            int[] c = toClear.remove(toClear.size() - 1);
            w.theChunkProviderServer.loadChunk(c[0], c[1]);
            clearChunk(w, c[0], c[1]);
        }
        return toClear.isEmpty();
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

    /** Up to {@code max} block item stacks of mods (not Minecraft's) that pass {@code test}, taken in turn from each mod. */
    private static List<ItemStack> modStacks(java.util.function.Predicate<Block> test, int perItem, int perMod, int max) {
        Map<String, List<ItemStack>> byMod = new TreeMap<>();
        for (Object o : Item.itemRegistry) {
            if (!(o instanceof ItemBlock)) {
                continue;
            }
            Item item = (Item) o;
            String id = Item.itemRegistry.getNameForObject(item);
            Block b = Block.getBlockFromItem(item);
            if (id == null || id.startsWith("minecraft:") || b == null || b == Blocks.air
                || UNSAFE.matcher(id + " " + b.getUnlocalizedName())
                    .find()) {
                continue;
            }
            boolean ok;
            try {
                ok = test.test(b);
            } catch (Throwable t) {
                ok = false;
            }
            if (!ok) {
                continue;
            }
            String mod = id.substring(0, id.indexOf(':'));
            List<ItemStack> list = byMod.computeIfAbsent(mod, k -> new ArrayList<>());
            if (list.size() >= perMod) {
                continue;
            }
            List<ItemStack> subs = new ArrayList<>();
            try {
                item.getSubItems(item, item.getCreativeTab(), subs);
            } catch (Throwable t) {
                subs.clear();
            }
            if (subs.isEmpty()) {
                subs.add(new ItemStack(item));
            }
            int step = Math.max(1, subs.size() / perItem);
            for (int i = 0; i < subs.size() && list.size() < perMod; i += step) {
                if (subs.get(i) != null && subs.get(i)
                    .getItem() == item) {
                    list.add(subs.get(i));
                }
                if (i / step + 1 >= perItem) {
                    break;
                }
            }
        }
        List<ItemStack> out = new ArrayList<>();
        for (int round = 0; out.size() < max; round++) {
            boolean any = false;
            for (List<ItemStack> l : byMod.values()) {
                if (round < l.size() && out.size() < max) {
                    out.add(l.get(round));
                    any = true;
                }
            }
            if (!any) {
                break;
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern SEE_THROUGH = java.util.regex.Pattern
        .compile("(?i)glass|ice|crystal|window|clear|pane|jelly|slime|lens");

    /** See-through or half see-through blocks: drawn in the second pass, or glass-like and not opaque, no machines. */
    private static boolean seeThrough(Block b) {
        if (b.isOpaqueCube() || b.hasTileEntity(0)) {
            return false;
        }
        int type = b.getRenderType();
        return b.getRenderBlockPass() == 1 || (SEE_THROUGH.matcher(b.getUnlocalizedName())
            .find() && (type == 0 || type > 41));
    }

    /** Lights that stand on their own: full blocks of mods giving light. */
    private static boolean light(Block b) {
        return b.getLightValue() >= 12 && b.isOpaqueCube() && !b.hasTileEntity(0);
    }

    private void wall(WorldServer w, FakePlayer fake, ItemStack st, int x0, int z0, int dx, int dz, int len, int high) {
        for (int i = 0; i < len; i++) {
            for (int y = G + 1; y <= G + high; y++) {
                use(w, fake, st, x0 + dx * i, y, z0 + dz * i, 0);
            }
        }
    }

    /**
     * The one test scene round {@link #LX}, {@link #LZ}, almost all of mods' blocks: walls of every kind of see-through
     * block of every mod with a mod's light before each; diagonal walls of them (45 degrees, and 2 to 1 of Chisel
     * marble); a house of ArchitectureCraft roofs, Chisel walls, a MalisisDoors door, curtains and BiblioCraft inside; a
     * house of Carpenter's Blocks with a garage door; a corridor half roofed with glass, lit at its closed end; every
     * ArchitectureCraft shape and every door of MalisisDoors and Carpenter's Blocks.
     */
    private void buildScene(WorldServer w, FakePlayer fake) {
        for (int cx = (LX - 60) >> 4; cx <= (LX + 70) >> 4; cx++) {
            for (int cz = (LZ - 60) >> 4; cz <= (LZ + 40) >> 4; cz++) {
                w.theChunkProviderServer.loadChunk(cx, cz);
            }
        }
        int top = G + 1;
        List<ItemStack> glass = modStacks(AllBlocksTest::seeThrough, 3, 8, 72);
        List<ItemStack> lights = modStacks(AllBlocksTest::light, 1, 2, 24);
        System.out.println("[wayfarmap allblocks] scene: " + glass.size() + " see-through blocks, " + lights.size()
            + " lights");
        ItemStack lamp = lights.isEmpty() ? new ItemStack(Blocks.glowstone) : null;
        // See-through walls: six rows of twelve, each 3 wide and 3 high, a light two blocks before it.
        for (int i = 0; i < glass.size(); i++) {
            int x0 = LX - 24 + (i % 12) * 4, z0 = LZ - 48 + (i / 12) * 5;
            wall(w, fake, glass.get(i), x0, z0, 1, 0, 3, 3);
            use(w, fake, lamp != null ? lamp : lights.get(i % lights.size()), x0 + 1, top, z0 + 2, 0);
            System.out.println("[wayfarmap allblocks] glass " + glass.get(i)
                .getDisplayName() + " (" + Item.itemRegistry.getNameForObject(glass.get(i).getItem()) + "@"
                + glass.get(i)
                    .getItemDamage()
                + ") at " + x0 + " " + z0);
        }
        // Diagonal walls of three see-through blocks at 45 degrees, Chisel marble at 2 to 1, lights along the first.
        Block marble = block("chisel:marble", Blocks.quartz_block);
        int bx = LX - 44, bz = LZ - 12;
        for (int k = 0; k < 3 && k * 7 < glass.size(); k++) {
            for (int i = 0; i < 12; i++) {
                for (int y = top; y <= top + 3; y++) {
                    use(w, fake, glass.get(k * 7), bx + 5 * k + i, y, bz + i, 0);
                }
            }
        }
        for (int i = 0; i < 12; i += 4) {
            use(w, fake, lamp != null ? lamp : lights.get(i / 4 % lights.size()), bx + i - 1, top, bz + i + 1, 0);
        }
        for (int i = 0; i < 8; i++) {
            column(w, bx + 18 + 2 * i, bz + i, top, top + 3, marble, 0);
            column(w, bx + 19 + 2 * i, bz + i, top, top + 3, marble, 0);
        }
        // House A: Chisel marble walls, glass windows to the north, curtains to the south, a MalisisDoors door, an
        // ArchitectureCraft gabled roof of spruce planks, BiblioCraft inside.
        int ax = LX, az = LZ - 8;
        for (int x = ax; x <= ax + 8; x++) {
            for (int z = az; z <= az + 6; z++) {
                boolean wall = x == ax || x == ax + 8 || z == az || z == az + 6;
                for (int y = top; y <= top + 3; y++) {
                    set(w, x, y, z, wall ? marble : Blocks.air, 0);
                }
            }
        }
        for (int k = 0; k < 3; k++) {
            for (int z = az + k + 1; z <= az + 5 - k; z++) {
                set(w, ax, top + 4 + k, z, Blocks.planks, 1);
                set(w, ax + 8, top + 4 + k, z, Blocks.planks, 1);
            }
        }
        Item curtain = item(null, "malisisdoors", "curtain_red");
        for (int wx : new int[] { ax + 2, ax + 6 }) {
            for (int y = top + 1; y <= top + 2; y++) {
                set(w, wx, y, az, Blocks.air, 0);
                if (!glass.isEmpty()) {
                    use(w, fake, glass.get(1 % glass.size()), wx, y, az, 0);
                }
                set(w, wx, y, az + 6, Blocks.air, 0);
            }
            if (curtain != null) {
                use(w, fake, new ItemStack(curtain), wx, top + 1, az + 6, 180);
            }
        }
        set(w, ax + 4, top, az + 6, Blocks.air, 0);
        set(w, ax + 4, top + 1, az + 6, Blocks.air, 0);
        use(w, fake, new ItemStack(item(null, "malisisdoors", "door_acacia")), ax + 4, top, az + 6, 180);
        for (int k = 0; k <= 3; k++) {
            for (int x = ax - 1; x <= ax + 9; x++) {
                if (k < 3) {
                    use(w, fake, shape("RoofTile", "minecraft:planks", 1), x, top + 3 + k, az - 1 + k, 0);
                    use(w, fake, shape("RoofTile", "minecraft:planks", 1), x, top + 3 + k, az + 7 - k, 180);
                } else {
                    use(w, fake, shape("RoofRidge", "minecraft:planks", 1), x, top + 3 + k, az + 3, 0);
                }
            }
        }
        use(w, fake, new ItemStack(item(null, "BiblioCraft", "BiblioLamp")), ax + 1, top, az + 1, 0);
        use(w, fake, new ItemStack(item(null, "BiblioCraft", "BiblioDesk")), ax + 3, top, az + 1, 180);
        use(w, fake, new ItemStack(item(null, "BiblioCraft", "Bibliotheca")), ax + 7, top, az + 1, 180);
        use(w, fake, new ItemStack(item(null, "BiblioCraft", "BiblioTable")), ax + 6, top, az + 4, 0);
        // House B: Carpenter's Blocks walls and sloped roof, a Carpenter's door, a MalisisDoors garage door.
        Block carp = block("CarpentersBlocks:blockCarpentersBlock", Blocks.planks);
        Item slope = item("CarpentersBlocks:blockCarpentersSlope", "CarpentersBlocks", "Slope");
        int hx = LX + 14, hz = LZ - 8;
        for (int x = hx; x <= hx + 6; x++) {
            for (int z = hz; z <= hz + 6; z++) {
                boolean wall = x == hx || x == hx + 6 || z == hz || z == hz + 6;
                for (int y = top; y <= top + 3; y++) {
                    set(w, x, y, z, wall ? carp : Blocks.air, 0);
                }
            }
        }
        for (int k = 0; k <= 3; k++) {
            for (int x = hx - 1; x <= hx + 7; x++) {
                if (k == 3) {
                    set(w, x, top + 4 + k - 1, hz + 3, carp, 0);
                } else if (slope != null) {
                    use(w, fake, new ItemStack(slope, 1, 0), x, top + 3 + k, hz - 1 + k, 0);
                    use(w, fake, new ItemStack(slope, 1, 0), x, top + 3 + k, hz + 7 - k, 180);
                }
            }
            for (int z = hz + k + 1; z <= hz + 5 - k && k < 3; z++) {
                set(w, hx, top + 4 + k, z, carp, 0);
                set(w, hx + 6, top + 4 + k, z, carp, 0);
            }
        }
        set(w, hx + 3, top, hz + 6, Blocks.air, 0);
        set(w, hx + 3, top + 1, hz + 6, Blocks.air, 0);
        use(w, fake, new ItemStack(item("CarpentersBlocks:itemCarpentersDoor", "CarpentersBlocks", "Door")), hx + 3,
            top, hz + 6, 180);
        for (int z = hz + 2; z <= hz + 4; z++) {
            for (int y = top; y <= top + 2; y++) {
                set(w, hx + 6, y, z, Blocks.air, 0);
            }
        }
        use(w, fake, new ItemStack(item(null, "malisisdoors", "garage_door")), hx + 6, top, hz + 3, 270);
        use(w, fake, new ItemStack(item("CarpentersBlocks:blockCarpentersTorch", "CarpentersBlocks", "Torch")),
            hx + 1, top, hz + 1, 0);
        // A corridor of Chisel marble, closed and lit at its west end, the east half roofed with glass.
        int cx0 = LX + 28, cz0 = LZ - 7;
        for (int x = cx0; x <= cx0 + 23; x++) {
            for (int z = cz0; z <= cz0 + 3; z++) {
                boolean wall = z == cz0 || z == cz0 + 3 || x == cx0;
                for (int y = top; y <= top + 2; y++) {
                    set(w, x, y, z, wall ? marble : Blocks.air, 0);
                }
                if (x < cx0 + 12 || glass.isEmpty()) {
                    set(w, x, top + 3, z, marble, 0);
                } else {
                    use(w, fake, glass.get(2 % glass.size()), x, top + 3, z, 0);
                }
            }
        }
        use(w, fake, lamp != null ? lamp : lights.get(0), cx0 + 1, top, cz0 + 1, 0);
        // Every ArchitectureCraft shape, of stone (three rows) and of oak planks (one row).
        try {
            Class<?> c = Class.forName("gcewing.architecture.common.shape.Shape");
            Object[] all = c.getEnumConstants();
            for (int i = 0; i < all.length; i++) {
                String n = ((Enum<?>) all[i]).name();
                int x = LX - 40 + (i % 40) * 2, z = LZ + 8 + (i / 40) * 2;
                use(w, fake, shape(n, "minecraft:stone", 0), x, top, z, 0);
                if (i < 40) {
                    use(w, fake, shape(n, "minecraft:planks", 0), x, top, LZ + 14, 0);
                }
            }
            System.out.println("[wayfarmap allblocks] " + all.length + " ArchitectureCraft shapes placed");
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] no ArchitectureCraft: " + t);
        }
        // Every door item (not the block items, which place half a door) of MalisisDoors and Carpenter's Blocks.
        int i = 0;
        for (Object k : Item.itemRegistry.getKeys()) {
            String name = String.valueOf(k);
            Item it = (Item) Item.itemRegistry.getObject(name);
            boolean doorMod = name.startsWith("malisisdoors:") || name.startsWith("CarpentersBlocks:");
            if (!doorMod || it instanceof ItemBlock || !name.toLowerCase()
                .contains("door")) {
                continue;
            }
            int x = LX - 40 + (i++) * 3, z = LZ + 20;
            use(w, fake, new ItemStack(it), x, top, z, 180);
            System.out.println("[wayfarmap allblocks] door " + name + " at " + x + " " + z);
        }
        System.out.println("[wayfarmap allblocks] scene built at " + LX + " " + LZ);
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
