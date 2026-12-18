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
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import WayFarMap.Config;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.map.iso.FreeView;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameRegistry;

/**
 * Dev-only test for a full modpack ({@code -Dwayfarmap.allBlocksTest=true}): makes a flat creative world, places every
 * block item of every mod (each sub-type as a pair, so connected textures, pipes and fences join), a pool of every fluid,
 * then photographs the same regions in game and on the 3D map ({@code screenshots/ab-*.png}), writes
 * {@code allblocks-layout.tsv} (what stands where) and quits.
 */
public final class AllBlocksTest {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.allBlocksTest");

    static final int OX = 2000, OZ = 2000, G = 63, ROW = 120, PER_ITEM = 400;

    private static final AllBlocksTest INSTANCE = new AllBlocksTest();

    public static void register() {
        if (ENABLED) {
            FMLCommonHandler.instance()
                .bus()
                .register(INSTANCE);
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

    /** A region photographed: its middle on the ground and the view's azimuth. */
    private static final class Shot {

        final String name;
        final double x, z, yaw, scale;

        Shot(String name, double x, double z, double yaw, double scale) {
            this.name = name;
            this.x = x;
            this.z = z;
            this.yaw = yaw;
            this.scale = scale;
        }
    }

    private final List<Shot> shots = new ArrayList<>();
    private int shotIndex = -1, shotFrames, settledFrames, ingameWait;
    private boolean snapPending;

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
        log("planned " + shots.size() + " shots over " + OX + ".." + maxX + " x " + OZ + ".." + maxZ);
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
                        teleport((OX + maxX) / 2.0, G + 40, (OZ + maxZ) / 2.0, 0, 90);
                        state = State.SETTLE;
                        ticks = 0;
                    }
                    break;
                case SETTLE:
                    if (mc.currentScreen != null) {
                        mc.displayGuiScreen(null);
                    }
                    // Long enough for the client to get and record every chunk around.
                    if (ticks > 1200) {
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
                    if (++ingameWait > 100) {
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

    /** The in-game camera that sees a shot's region about as the map does: same heading, 30 degrees down, narrow. */
    private void nextIngame(Minecraft mc) {
        shotIndex++;
        ingameWait = 0;
        if (shotIndex >= shots.size()) {
            mc.gameSettings.hideGUI = false;
            mc.gameSettings.fovSetting = 70;
            mc.displayGuiScreen(new GuiWorldMap());
            state = State.OPEN_MAP;
            ticks = 0;
            return;
        }
        Shot s = shots.get(shotIndex);
        if (s.scale < 4) { // far views: no in-game picture
            nextIngame(mc);
            return;
        }
        mc.gameSettings.fovSetting = 70;
        double a = Math.toRadians(s.yaw), elev = Math.toRadians(30);
        double width = 800 / s.scale; // blocks across the map's screen
        double d = Math.max(6, width / 2.4);
        double px = s.x + Math.sin(a) * Math.cos(elev) * d, pz = s.z + Math.cos(a) * Math.cos(elev) * d;
        double py = G + 1 + Math.sin(elev) * d;
        teleport(px, py, pz, (float) (180 - s.yaw), 30);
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
            startBench(map);
            return;
        }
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
        field("isoPitch").setDouble(null, 30);
        field("isoCut").setInt(null, FreeView.NO_CUT);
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
                entries = collect();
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
