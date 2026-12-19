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
import net.minecraft.client.resources.I18n;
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
import net.minecraftforge.event.terraingen.SaplingGrowTreeEvent;
import net.minecraftforge.fluids.Fluid;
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
 * Dev test for a full modpack ({@code test=true} in {@value #SETTINGS}, or {@code -Dwayfarmap.3dMapTest=true}): makes a
 * void creative world with a floor of
 * grass only under what it builds, places every block item of every mod, each tried first every way a player could
 * place it: a row of each way that gives a different block if it turns, a 3 x 3 patch if its look depends on its
 * neighbours (pipes, fences, panes, connected textures: corners, T joins, a crossing), else a pair; a block of every
 * fluid (shut in by barriers, so gases don't spread nor liquids flow), the blocks whose tile entity draws far past them
 * apart south of the grid; a natural patch of terrain ({@link #buildNature}). It photographs the same regions in game
 * and on the 3D map, checks each map picture against the blocks recorded (phantoms and holes, in {@code checks.tsv},
 * the worst in its log), and quits. Everything it makes goes into one folder, {@code wayfarmap/Test} in the game
 * directory (pictures in {@code screenshots}, {@code allblocks-layout.tsv} for what stands where, its log, the camera
 * bench, the 3D map's logs), which is also packed into {@code wayfarmap-test.zip} there, with the settings
 * ({@value #SETTINGS}). Far from the grid stands a lighting
 * scene of one light material: a few plain forms and buildings of ArchitectureCraft's shapes ({@link #buildScene}),
 * photographed on its own by day, by night and cut open; {@code lightOnly=true} in the custom run ({@link #CUSTOM})
 * builds and photographs only that and the natural patch, no grid. What mods' generation put there is cleared. Nothing
 * grows: random block
 * ticks are off and trees may not grow, so saplings stay saplings. The in-game camera looks along the map's own view
 * (heading, tilt, the same middle and about the same width of world), narrow, so both pictures line up.
 */
public final class AllBlocksTest {

    /**
     * The settings file in the results folder, wayfarmap/Test: made with the test off and every setting shown, if it
     * isn't there.
     */
    static final String SETTINGS = "wayfarmap-test.properties";

    /** The one folder that holds every result of a run. */
    static File out() {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "wayfarmap/Test");
        dir.mkdirs();
        return dir;
    }

    /** The results packed in one file, in the results folder. */
    static final String ZIP = "wayfarmap-test.zip";

    private long startedAt;

    /**
     * The run's settings, in {@value #SETTINGS} in the results folder ({@link #out()}), read as the game starts (so no
     * launcher setting
     * changes; the launcher keeps those while it is open). Made, if it isn't there, with {@code test=false} and every
     * setting below written out as a comment, to copy under them:
     * <ul>
     * <li>{@code test}: true runs the test as the game starts (as {@code -Dwayfarmap.3dMapTest=true} does);</li>
     * <li>{@code only}: a regular expression; only the blocks whose name ({@code mod:name@meta}, {@code fluid:name}) or
     * shown name it finds go in the grid, and the grid is photographed close all over (case is ignored);</li>
     * <li>{@code scene}, {@code nature}: true or false, whether the lighting scene and the natural patch are built and
     * photographed (on in a full run, off with {@code only}).</li>
     * <li>{@code lightOnly}: true leaves out the grid of blocks: only the lighting scene and the natural patch.</li>
     * </ul>
     * Example: {@code only=minecraft:stained_glass|chisel:.*glass} and {@code scene=true}.
     */
    static java.util.Properties CUSTOM;
    public static final boolean ENABLED;
    public static boolean LIGHT_ONLY;
    static java.util.regex.Pattern ONLY;
    static boolean SCENE, NATURE_ON;
    /** Whether the game closes when the test is done; else it shows the result ({@link Screen}). */
    static boolean QUIT;

    static {
        readSettings();
        ENABLED = Boolean.getBoolean("wayfarmap.3dMapTest") || Boolean.parseBoolean(
            CUSTOM.getProperty("test", "false")
                .trim());
    }

    /** Reads the settings file: as the game starts, and again for each new run. */
    static void readSettings() {
        CUSTOM = loadCustom();
        LIGHT_ONLY = Boolean.parseBoolean(
            CUSTOM.getProperty("lightOnly", "false")
                .trim());
        String only = CUSTOM.getProperty("only", "")
            .trim();
        ONLY = only.isEmpty() ? null : java.util.regex.Pattern.compile(only, java.util.regex.Pattern.CASE_INSENSITIVE);
        SCENE = LIGHT_ONLY || Boolean.parseBoolean(CUSTOM.getProperty("scene", String.valueOf(ONLY == null)));
        NATURE_ON = LIGHT_ONLY || Boolean.parseBoolean(CUSTOM.getProperty("nature", String.valueOf(ONLY == null)));
        QUIT = Boolean.parseBoolean(
            CUSTOM.getProperty("quit", "false")
                .trim());
    }

    private static java.util.Properties loadCustom() {
        java.util.Properties p = new java.util.Properties();
        File f = new File(out(), SETTINGS);
        // Where it was before: moved into the folder.
        File old = new File(Minecraft.getMinecraft().mcDataDir, SETTINGS);
        if (!f.isFile() && old.isFile() && !old.renameTo(f)) {
            System.out.println("[wayfarmap allblocks] could not move " + old + " to " + f);
        }
        if (f.isFile() && untouched(f)) {
            // Only the settings it was made with: made again, as this version writes it.
            f.delete();
        }
        if (!f.isFile()) {
            try (PrintWriter w = new PrintWriter(
                new java.io.OutputStreamWriter(new java.io.FileOutputStream(f), "UTF-8"))) {
                w.print(settingsTemplate());
            } catch (java.io.IOException e) {
                System.out.println("[wayfarmap allblocks] could not write " + f + ": " + e);
            }
        }
        if (f.isFile()) {
            try (java.io.Reader r = new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8")) {
                p.load(r);
                if (Boolean.parseBoolean(
                    p.getProperty("test", "false")
                        .trim())
                    || Boolean.getBoolean("wayfarmap.3dMapTest")) {
                    System.out.println("[wayfarmap allblocks] test run from " + f + ": " + p);
                }
            } catch (java.io.IOException e) {
                System.out.println("[wayfarmap allblocks] could not read " + f + ": " + e);
            }
        }
        return p;
    }

    /** What a new settings file holds: the test off, and every setting as an example to copy under the comments. */
    /** Whether the settings file holds nothing but comments and test=false: nobody has written in it. */
    private static boolean untouched(File f) {
        try {
            for (String line : org.apache.commons.io.FileUtils.readLines(f, "UTF-8")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")
                    && !t.replace(" ", "")
                        .equals("test=false")) {
                    return false;
                }
            }
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static String settingsTemplate() {
        return String.join(
            "\n",
            "test=false",
            "#",
            "# =====================================================================================================",
            "#  Wayfarer's Map - test of every block on the 3D map",
            "# =====================================================================================================",
            "#",
            "#  WHAT IT DOES",
            "#    When the game starts with test=true, the test runs by itself:",
            "#      1. makes a creative void world \"wfall\" (deleted and made again every run);",
            "#      2. builds a grid of blocks, each placed every way a player could place it (turned, joined to",
            "#         its neighbours), a block of every fluid, a natural patch and a lighting scene;",
            "#      3. photographs the same places in game and on the 3D map;",
            "#      4. checks every map picture against the blocks (phantoms: drawn but not there; holes: there",
            "#         but not drawn), runs the camera bench;",
            "#      5. shows the result on its screen (or closes the game with quit=true).",
            "#",
            "#  TEST MODE",
            "#    - In test mode there is no main menu: the test's own screen is shown instead, with nothing else on it.",
            "#      It starts the test 5 s after the game has loaded; its button \"Don't run\" turns test mode off.",
            "#    - In the test world the pause menu, chat and inventory don't open, so nothing gets in the way.",
            "#    - While it runs, the window's title shows what it does, how much is done and about how long is left.",
            "#      While it builds, the same line is at the top left of the screen (it is in no picture).",
            "#    - When it is done, the screen shows when it finished, how long it took, the phantoms and holes found,",
            "#      and four buttons: run the test again (this file is read again), open the results folder,",
            "#      turn test mode off (writes test=false here and shows the usual main menu), close the game.",
            "#",
            "#  QUICK START",
            "#    1. Below \"YOUR SETTINGS\" at the end of this file write:   test=true",
            "#    2. Start the game and touch nothing. When the test is done, its screen shows the result.",
            "#    3. Look at the results (see RESULTS). To play as usual again, remove the line or write test=false.",
            "#",
            "#  RULES OF THIS FILE",
            "#    - Lines starting with # are comments: they do nothing.",
            "#    - One setting per line: key=value. If a key is written twice, the LAST one counts,",
            "#      so test=true at the end wins over test=false at the top.",
            "#    - Read when the game starts and by \"Run the test again\": no need to restart the game after a change.",
            "#    - In a regular expression write a backslash twice: \\\\. means a dot (this file reads \\\\ as \\).",
            "#",
            "#  RESULTS (all in this folder, next to this file)",
            "#    allblocks.log          what the test did; at the end \"CHECK ...\" with the worst pictures",
            "#    checks.tsv             every map picture: points, phantoms, holes, bad per 1000",
            "#    allblocks-layout.tsv   which block stands where (x, z) - to find a block seen on a picture",
            "#    screenshots/           ab-NNN-ingame-*.png and ab-NNN-map-*.png: the same place, in game and on the map",
            "#    wayfarmap-bench/       camera bench timings",
            "#    logs/                  the 3D map's logs and the game's log of the run",
            "#    DONE                   written when the run finished",
            "#    wayfarmap-test.zip     all of the above in one file, to send",
            "#    A run that stopped (crash, closed game) goes on from where it stopped the next time.",
            "#    A new run after a finished one clears this folder (this file stays).",
            "#",
            "# -----------------------------------------------------------------------------------------------------",
            "#  SETTINGS",
            "# -----------------------------------------------------------------------------------------------------",
            "#    test=true|false     run the test when the game starts (default false)",
            "#",
            "#    only=<regex>        test only these blocks: a regular expression, case ignored, searched in",
            "#                          - the block's id with its kind:   mod:name@meta   e.g. minecraft:wool@14",
            "#                          - a fluid:                        fluid:name      e.g. fluid:water",
            "#                          - the name shown in game:         e.g. Red Wool",
            "#                        The grid is then photographed close all over.",
            "#                        Without only: every block of every mod.",
            "#",
            "#    scene=true|false    the lighting scene (default: on in a full run, off with only)",
            "#    nature=true|false   the natural patch: hill, cave, waterfall, lake (default: as scene)",
            "#    lightOnly=true      no grid of blocks at all: only the lighting scene and the natural patch",
            "#    quit=true           close the game when the test is done (default false: the result is shown)",
            "#",
            "#  Regular expression in short:",
            "#    a|b   a or b          ^   start of the name     $   end of the name     .*   anything",
            "#    @0$   kind 0 only     @(1|2|3)$   kinds 1, 2, 3   [0-9]+   any number   \\\\.   a dot",
            "#",
            "# -----------------------------------------------------------------------------------------------------",
            "#  EXAMPLES - copy one line (or a few) below YOUR SETTINGS and remove its #",
            "# -----------------------------------------------------------------------------------------------------",
            "#",
            "#  ---- Whole runs",
            "# test=true                                         every block, the lighting scene and the natural patch",
            "# scene=false                                       ...without the lighting scene",
            "# nature=false                                      ...without the natural patch",
            "# lightOnly=true                                    only the lighting scene and the natural patch",
            "# quit=true                                         close the game at the end (for a run nobody watches)",
            "#",
            "#  ---- Minecraft",
            "# only=^minecraft:                                  every vanilla block",
            "# only=^minecraft:(chest|trapped_chest|ender_chest|furnace|hopper|dispenser|dropper)@   containers",
            "# only=^minecraft:(stained_glass|stained_glass_pane|glass|glass_pane)@                  glass",
            "# only=^minecraft:(wool|carpet|stained_hardened_clay)@                                  colours",
            "# only=^minecraft:.*_stairs@|^minecraft:(stone_slab|wooden_slab)@                       stairs and slabs",
            "# only=^minecraft:(fence|fence_gate|nether_brick_fence|cobblestone_wall|iron_bars)@     fences and walls",
            "# only=^minecraft:(rail|golden_rail|detector_rail|activator_rail)@                      rails",
            "# only=^minecraft:(redstone_wire|unpowered_repeater|unpowered_comparator|lever|.*_button)@   redstone",
            "# only=^minecraft:(sapling|tallgrass|red_flower|yellow_flower|double_plant|reeds)@      plants",
            "# only=^minecraft:(beacon|enchanting_table|brewing_stand|anvil|cauldron|flower_pot|skull)@   special shapes",
            "# only=^minecraft:(bed|wooden_door|iron_door)@                                          two-block blocks",
            "# only=^minecraft:wool@14$                                                              one kind: red wool",
            "#",
            "#  ---- Fluids",
            "# only=^fluid:                                      every fluid",
            "# only=^fluid:(water|lava)$                         water and lava",
            "# only=^fluid:.*steam                               every kind of steam",
            "#",
            "#  ---- GregTech and its addons",
            "# only=^gregtech:gt\\\\.blockmachines@                 machines, cables, pipes, hatches (very many)",
            "# only=^gregtech:gt\\\\.blockmachines@(1|2|3|4|5)$     a few of them",
            "# only=^gregtech:gt\\\\.blockcasings                   every kind of casing",
            "# only=^gregtech:gt\\\\.blockores@                     ores",
            "# only=^gregtech:.*frames@                          frames",
            "# only=^(bartworks:BW_GlasBlocks|bartworks:BW_TieredGlass|tectech:tile\\\\.quantumGlass)   GT glass",
            "# only=^(bartworks|tectech|kekztech|kubatech|gtnhlanth|GoodGenerator|gtnhintergalactic):   addons",
            "# only=^miscutils:                                  GT++ (very many)",
            "#",
            "#  ---- Other mods",
            "# only=^IC2:                                        IndustrialCraft 2",
            "# only=^IC2:(blockMachine|blockMachine2|blockMachine3|blockGenerator|blockElectric)@     IC2 machines",
            "# only=^appliedenergistics2:                        Applied Energistics 2",
            "# only=^appliedenergistics2:tile\\\\.(BlockController|BlockDrive|BlockChest|BlockInterface)@   AE2 machines",
            "# only=^appliedenergistics2:tile\\\\.BlockCableBus@   AE2 cables",
            "# only=^TConstruct:                                 Tinkers' Construct",
            "# only=^TConstruct:(Smeltery|SearedBlock|LavaTank|CastingChannel)@                      the smeltery",
            "# only=^TConstruct:(GlassBlock|GlassPane)           Tinkers' clear glass",
            "# only=^chisel:                                     Chisel (connected textures)",
            "# only=^Ztones:                                     Ztones",
            "# only=^ArchitectureCraft:                          ArchitectureCraft shapes",
            "# only=^CarpentersBlocks:                           Carpenter's Blocks",
            "# only=^Thaumcraft:                                 Thaumcraft",
            "# only=^(EnderIO|Railcraft|Forestry|BiomesOPlenty|Natura|Botania|ExtraUtilities):      more mods",
            "# only=^DraconicEvolution:                          Draconic Evolution",
            "# only=^ForgeMultipart:|^ForgeMicroblock:           microblocks",
            "#",
            "#  ---- By the name shown in game (any mod)",
            "# only=glass                                        everything named \"... Glass ...\"",
            "# only=(pipe|cable|wire|conduit)                    pipes and cables of every mod",
            "# only=(chest|crate|barrel|tank)                    containers of every mod",
            "# only=(stairs|slab)                                stairs and slabs of every mod",
            "# only=^(Oak|Birch|Spruce|Jungle|Acacia|Dark Oak) Wood   logs by name",
            "#",
            "#  ---- Several groups at once: join them with |",
            "# only=^minecraft:stained_glass@|^chisel:.*glass|^fluid:water$",
            "#",
            "#  ---- A few blocks, together with the lighting scene and the natural patch",
            "# only=^minecraft:(chest|furnace)@",
            "# scene=true",
            "# nature=true",
            "#",
            "# =====================================================================================================",
            "#  YOUR SETTINGS - write below this line",
            "# =====================================================================================================",
            "");
    }

    static final int OX = 2000, OZ = 2000, G = 63, ROW = 120, PER_ITEM = 400;
    /** The lighting scene: far enough east that it is in no picture of the grid. */
    static final int LX = 2900, LZ = 2130;

    /** The run going on, or the last one; a new one for each run. */
    private static AllBlocksTest current;
    /** Set once test mode is turned off from its screen: the game is as usual from then on. */
    private static boolean off;

    public static void register() {
        if (ENABLED) {
            start(new AllBlocksTest());
        }
    }

    private static void start(AllBlocksTest run) {
        if (current != null) {
            FMLCommonHandler.instance()
                .bus()
                .unregister(current);
            MinecraftForge.TERRAIN_GEN_BUS.unregister(current);
            MinecraftForge.EVENT_BUS.unregister(current);
        }
        current = run;
        FMLCommonHandler.instance()
            .bus()
            .register(run);
        MinecraftForge.TERRAIN_GEN_BUS.register(run);
        MinecraftForge.EVENT_BUS.register(run);
    }

    /** A new run from the start, the settings file read again. */
    static void runAgain() {
        readSettings();
        start(new AllBlocksTest());
        Minecraft.getMinecraft()
            .displayGuiScreen(new Screen());
    }

    /**
     * Test mode off: test=false written in the settings file, this run's handlers gone, the usual main menu. False if
     * it is on from the launcher ({@code -Dwayfarmap.3dMapTest=true}), which this can't change.
     */
    static boolean turnOff() {
        File f = new File(out(), SETTINGS);
        boolean written = false;
        try {
            List<String> lines = org.apache.commons.io.FileUtils.readLines(f, "UTF-8");
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i)
                    .trim();
                if (!t.startsWith("#") && t.replace(" ", "")
                    .startsWith("test=")) {
                    lines.set(i, "test=false");
                    written = true;
                }
            }
            if (written) {
                org.apache.commons.io.FileUtils.writeLines(f, "UTF-8", lines, "\n");
            }
        } catch (java.io.IOException e) {
            System.out.println("[wayfarmap allblocks] could not write " + f + ": " + e);
        }
        off = true;
        if (current != null) {
            FMLCommonHandler.instance()
                .bus()
                .unregister(current);
            MinecraftForge.TERRAIN_GEN_BUS.unregister(current);
            MinecraftForge.EVENT_BUS.unregister(current);
        }
        Minecraft.getMinecraft()
            .displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
        return written || !Boolean.getBoolean("wayfarmap.3dMapTest");
    }

    private enum State {
        MENU,
        WAIT_WORLD,
        WAIT_BUILT,
        SETTLE,
        INGAME,
        OPEN_MAP,
        SHOTS,
        BENCH,
        MOTION,
        DONE,
        /** Back in the main menu, which shows the result; nothing more until the game starts again. */
        FINISHED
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

        /**
         * The lighting scene's and the natural patch's shots are of other places: the client needs a while there to
         * get its chunks.
         */
        String area() {
            return name.startsWith("light-") ? "light" : name.startsWith("nature-") ? "nature" : "grid";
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

    // ---------------------------------------------------------------- how far it has got

    /** When the run ended, and its check in all: pictures checked, phantoms, holes. */
    private long finishedAt;
    private int checkedShots, phantomsAll, holesAll;
    /** The window's title before the run, given back after it. */
    private String title;
    /** The settings the run changes, given back after it. */
    private boolean wasRecord3d, wasWholeChunks, wasLogView3d, wasIsometric, wasPause, wasClouds, wasBobbing;
    private int wasDisplayMode, wasRenderDistance;
    private float wasFov;

    /** Ticks the main menu waits before the run starts. */
    private static final int MENU_WAIT = 100;
    /** Frames of the camera moves ({@link #motion}). */
    private static final int MOTION_FRAMES = 4 * 240 + 400;

    /** What the run is doing now, with how far into it, e.g. "placing blocks 1200/10600". */
    private String stage() {
        int n = shots.size();
        switch (state) {
            case MENU:
                return I18n.format("wayfarmap.test.stage.menu");
            case WAIT_WORLD:
                return I18n.format("wayfarmap.test.stage.world");
            case WAIT_BUILT: {
                List<Entry> e = entries;
                int all = e == null ? 0 : e.size();
                if (e == null) {
                    return I18n.format("wayfarmap.test.stage.world");
                }
                if (probed < all) {
                    return I18n.format("wayfarmap.test.stage.trying", probed, all);
                }
                if (placed < all) {
                    return I18n.format("wayfarmap.test.stage.placing", placed, all);
                }
                return I18n.format("wayfarmap.test.stage.rest");
            }
            case SETTLE:
                return I18n.format("wayfarmap.test.stage.settle");
            case INGAME:
                return I18n.format("wayfarmap.test.stage.ingame", Math.max(0, shotIndex) + 1, n);
            case OPEN_MAP:
                return I18n.format("wayfarmap.test.stage.openmap");
            case SHOTS:
                return I18n.format("wayfarmap.test.stage.map", Math.max(0, shotIndex) + 1, n);
            case BENCH:
                return I18n.format("wayfarmap.test.stage.bench");
            case MOTION:
                return I18n.format("wayfarmap.test.stage.motion", motionFrame, MOTION_FRAMES);
            default:
                return I18n.format("wayfarmap.test.stage.done");
        }
    }

    /** How much of the run is done, 0 to 1: each part weighed by about how long it takes. */
    private double done() {
        double n = Math.max(1, shots.size());
        int i = Math.max(0, shotIndex);
        switch (state) {
            case MENU:
            case WAIT_WORLD:
                return 0;
            case WAIT_BUILT: {
                List<Entry> e = entries;
                double all = e == null ? 0 : Math.max(1, e.size());
                return e == null ? 0 : 0.10 * Math.min(1, probed / all) + 0.15 * Math.min(1, placed / all);
            }
            case SETTLE:
                return 0.25 + 0.05 * Math.min(1, ticks / 600.0);
            case INGAME:
                return 0.30 + 0.25 * i / n;
            case OPEN_MAP:
                return 0.55;
            case SHOTS:
                return 0.55 + 0.30 * i / n;
            case BENCH:
                return 0.85;
            case MOTION:
                return 0.90 + 0.10 * motionFrame / MOTION_FRAMES;
            default:
                return 1;
        }
    }

    private static String duration(long ms) {
        long m = ms / 60000;
        return m >= 60 ? String.format("%d h %02d min", m / 60, m % 60)
            : m > 0 ? String.format("%d min", m) : String.format("%d s", ms / 1000);
    }

    /** One line: what it does, the share done, the time it has taken and about how long is left. */
    private String progress() {
        double d = done();
        long took = System.currentTimeMillis() - startedAt;
        String line = I18n.format("wayfarmap.test.progress", stage(), (int) (100 * d), duration(took));
        if (d > 0.05 && d < 1) {
            line += " - " + I18n.format("wayfarmap.test.left", duration((long) (took / d * (1 - d))));
        }
        return line;
    }

    /** The window's title follows the run: it is in no picture the test takes. */
    private void showInTitle() {
        if (ticks % 20 != 0 || state == State.MENU || state == State.FINISHED) {
            return;
        }
        try {
            if (title == null) {
                title = org.lwjgl.opengl.Display.getTitle();
            }
            org.lwjgl.opengl.Display.setTitle("Wayfarer's Map test: " + progress());
        } catch (Throwable ignored) {}
    }

    /** Whether the run is in the test world now (made, built, photographed), where nothing may get in its way. */
    private boolean inWorld(Minecraft mc) {
        return mc.theWorld != null && state != State.MENU && state != State.FINISHED;
    }

    /** The game's own mouse handling while the run goes: the mouse turns nothing. */
    private net.minecraft.util.MouseHelper wasMouse;

    /**
     * Nothing a player does gets in the run's way in the test world: the interface stays hidden (as F1 does: it is
     * in no picture), the view stays first person, the mouse neither turns the view nor clicks, the keys don't move
     * the player.
     */
    private void lockPlayer(Minecraft mc) {
        if (!inWorld(mc)) {
            return;
        }
        mc.gameSettings.hideGUI = true;
        mc.gameSettings.thirdPersonView = 0;
        if (wasMouse == null) {
            wasMouse = mc.mouseHelper;
            mc.mouseHelper = new net.minecraft.util.MouseHelper() {

                @Override
                public void mouseXYChange() {
                    // Read and dropped: the view doesn't turn.
                    org.lwjgl.input.Mouse.getDX();
                    org.lwjgl.input.Mouse.getDY();
                    deltaX = 0;
                    deltaY = 0;
                }
            };
        }
        if (mc.thePlayer != null && mc.thePlayer.movementInput.getClass() != net.minecraft.util.MovementInput.class) {
            mc.thePlayer.movementInput = new net.minecraft.util.MovementInput();
        }
    }

    private void unlockPlayer(Minecraft mc) {
        if (wasMouse != null) {
            mc.mouseHelper = wasMouse;
            wasMouse = null;
        }
        mc.gameSettings.hideGUI = false;
    }

    /** Clicks in the test world do nothing (no block broken or placed, nothing used). */
    @SubscribeEvent
    public void mouse(net.minecraftforge.client.event.MouseEvent event) {
        if (inWorld(Minecraft.getMinecraft())) {
            event.setCanceled(true);
        }
    }

    /**
     * The progress bar over everything, drawn after the frame's picture is taken: each frame is drawn anew, so it is
     * on the screen and in no picture.
     */
    private void drawProgress(Minecraft mc) {
        if (!inWorld(mc)) {
            return;
        }
        try {
            net.minecraft.client.gui.ScaledResolution sr = new net.minecraft.client.gui.ScaledResolution(
                mc,
                mc.displayWidth,
                mc.displayHeight);
            mc.entityRenderer.setupOverlayRendering();
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_LIGHTING);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            String line = progress();
            int w = Math.max(220, mc.fontRenderer.getStringWidth(line) + 12);
            int x = (sr.getScaledWidth() - w) / 2, y = 4;
            net.minecraft.client.gui.Gui.drawRect(x - 1, y - 1, x + w + 1, y + 24, 0xC0000000);
            net.minecraft.client.gui.Gui.drawRect(x + 4, y + 14, x + w - 4, y + 20, 0xFF303030);
            net.minecraft.client.gui.Gui.drawRect(x + 4, y + 14, x + 4 + (int) ((w - 8) * done()), y + 20, 0xFFC0A030);
            org.lwjgl.opengl.GL11.glColor4f(1, 1, 1, 1);
            mc.fontRenderer
                .drawStringWithShadow(line, x + (w - mc.fontRenderer.getStringWidth(line)) / 2, y + 3, 0xFFFFAA);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
        } catch (Throwable ignored) {}
    }

    /**
     * In test mode the main menu is not shown: the test's own screen is, with nothing else on it, so nothing gets in
     * the run's way. In the test world the game's own menus (pause, chat, inventory) don't open while it runs.
     */
    @SubscribeEvent
    public void openScreen(net.minecraftforge.client.event.GuiOpenEvent event) {
        if (off) {
            return;
        }
        if (event.gui instanceof net.minecraft.client.gui.GuiMainMenu) {
            event.gui = new Screen();
        } else if (state != State.MENU && state != State.FINISHED
            && (event.gui instanceof net.minecraft.client.gui.GuiIngameMenu
                || event.gui instanceof net.minecraft.client.gui.GuiChat
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiInventory
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiContainerCreative)) {
                    event.setCanceled(true);
                }
    }

    /**
     * The test's screen in place of the main menu: before the run, when it starts (and a button to turn test mode
     * off); after it, how it went, with buttons to run it again, turn test mode off or close the game.
     */
    static final class Screen extends net.minecraft.client.gui.GuiScreen {

        private static final int AGAIN = 0, OFF = 1, QUIT_GAME = 2, FOLDER = 3;
        private String notice;
        /** Whether the buttons are the finished run's. */
        private boolean finishedButtons;

        @Override
        public void updateScreen() {
            if ((current != null && current.state == State.FINISHED) != finishedButtons) {
                initGui();
            }
        }

        @Override
        public void initGui() {
            finishedButtons = current != null && current.state == State.FINISHED;
            buttonList.clear();
            int x = width / 2 - 100, y = height / 2 + 40;
            if (current != null && current.state == State.FINISHED) {
                buttonList.add(
                    new net.minecraft.client.gui.GuiButton(AGAIN, x, y, I18n.format("wayfarmap.test.again.button")));
                buttonList.add(
                    new net.minecraft.client.gui.GuiButton(FOLDER, x, y + 24, I18n.format("wayfarmap.test.folder")));
                buttonList.add(
                    new net.minecraft.client.gui.GuiButton(OFF, x, y + 48, I18n.format("wayfarmap.test.off.button")));
                buttonList.add(
                    new net.minecraft.client.gui.GuiButton(QUIT_GAME, x, y + 72, I18n.format("wayfarmap.test.quit")));
            } else {
                buttonList
                    .add(new net.minecraft.client.gui.GuiButton(OFF, x, y + 48, I18n.format("wayfarmap.test.cancel")));
            }
        }

        @Override
        protected void actionPerformed(net.minecraft.client.gui.GuiButton b) {
            switch (b.id) {
                case AGAIN:
                    runAgain();
                    break;
                case OFF:
                    if (!turnOff()) {
                        WayFarMap.WayFarMap.LOG
                            .warn("Test mode is on from the launcher: remove -Dwayfarmap.3dMapTest=true there");
                    }
                    break;
                case QUIT_GAME:
                    mc.shutdown();
                    break;
                case FOLDER:
                    try {
                        org.lwjgl.Sys.openURL(
                            "file://" + out().getAbsolutePath()
                                .replace('\\', '/'));
                    } catch (Throwable t) {
                        notice = out().getAbsolutePath();
                    }
                    break;
                default:
                    break;
            }
        }

        @Override
        protected void keyTyped(char c, int key) {
            // Esc does nothing here: there is no menu behind.
        }

        @Override
        public void drawScreen(int mouseX, int mouseY, float partial) {
            drawDefaultBackground();
            AllBlocksTest run = current;
            boolean finished = run != null && run.state == State.FINISHED;
            int cx = width / 2, y = height / 2 - 70;
            drawCenteredString(fontRendererObj, I18n.format("wayfarmap.test.title"), cx, y, 0xFFFFFF);
            List<String> lines = new ArrayList<>();
            double share;
            int color;
            if (finished) {
                share = 1;
                color = 0x80FF80;
                lines.add(
                    I18n.format(
                        "wayfarmap.test.finished",
                        new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date(run.finishedAt)),
                        duration(run.finishedAt - run.startedAt)));
                if (run.checkedShots > 0) {
                    lines.add(I18n.format("wayfarmap.test.checked", run.checkedShots, run.phantomsAll, run.holesAll));
                }
                lines.add(I18n.format("wayfarmap.test.results", "wayfarmap/Test"));
            } else {
                int left = run == null ? 0 : Math.max(0, (MENU_WAIT - run.menuTicks + 19) / 20);
                share = run == null ? 0 : Math.min(1, run.menuTicks / (double) MENU_WAIT);
                color = 0xFFFFAA;
                lines.add(I18n.format("wayfarmap.test.starts", left));
                if (new File(out(), "allblocks.log").isFile() && !new File(out(), "DONE").isFile()) {
                    lines.add(I18n.format("wayfarmap.test.resume"));
                }
                lines.add(I18n.format("wayfarmap.test.settings", "wayfarmap/Test/" + SETTINGS));
            }
            // The bar.
            int bw = 240, bx = cx - bw / 2, by = y + 16;
            drawRect(bx - 1, by - 1, bx + bw + 1, by + 9, 0xFF000000);
            drawRect(bx, by, bx + bw, by + 8, 0xFF303030);
            drawRect(bx, by, bx + (int) (bw * share), by + 8, 0xFF000000 | (finished ? 0x40C040 : 0xC0A030));
            for (int i = 0; i < lines.size(); i++) {
                drawCenteredString(fontRendererObj, lines.get(i), cx, by + 16 + i * 11, i == 0 ? color : 0xCCCCCC);
            }
            if (notice != null) {
                drawCenteredString(fontRendererObj, notice, cx, by + 16 + lines.size() * 11, 0xFFFFFF);
            }
            super.drawScreen(mouseX, mouseY, partial);
        }
    }

    private void keepSettings(Minecraft mc) {
        wasRecord3d = Config.record3d;
        wasWholeChunks = Config.isoWholeChunks;
        wasLogView3d = Config.logView3d;
        wasIsometric = Config.isometric;
        wasDisplayMode = Config.mapDisplayMode;
        wasPause = mc.gameSettings.pauseOnLostFocus;
        wasRenderDistance = mc.gameSettings.renderDistanceChunks;
        wasClouds = mc.gameSettings.clouds;
        wasBobbing = mc.gameSettings.viewBobbing;
        wasFov = mc.gameSettings.fovSetting;
    }

    /** Random ticks as they were before the run. */
    private static void restoreRandomTicks() {
        try {
            Field f = ReflectionHelper.findField(Block.class, "needsRandomTick", "field_149789_z");
            for (Block b : STOPPED) {
                f.setBoolean(b, true);
            }
        } catch (Throwable ignored) {}
        STOPPED.clear();
    }

    /** Back to the test's screen, the settings the run changed as they were, the window's title too. */
    private void finish(Minecraft mc) {
        finishedAt = System.currentTimeMillis();
        restoreRandomTicks();
        Config.record3d = wasRecord3d;
        Config.isoWholeChunks = wasWholeChunks;
        Config.logView3d = wasLogView3d;
        Config.setMapMode(wasIsometric, wasDisplayMode);
        mc.gameSettings.pauseOnLostFocus = wasPause;
        mc.gameSettings.renderDistanceChunks = wasRenderDistance;
        mc.gameSettings.clouds = wasClouds;
        mc.gameSettings.viewBobbing = wasBobbing;
        mc.gameSettings.fovSetting = wasFov;
        unlockPlayer(mc);
        try {
            if (title != null) {
                org.lwjgl.opengl.Display.setTitle(title);
            }
        } catch (Throwable ignored) {}
        if (mc.theWorld != null) {
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld((net.minecraft.client.multiplayer.WorldClient) null);
        }
        state = State.FINISHED;
        mc.displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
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
        if (SCENE) {
            planLight();
        }
        if (NATURE_ON) {
            planNature();
        }
        log("planned " + shots.size() + " shots" + (ONLY != null ? " (only " + ONLY.pattern() + ")" : ""));
    }

    /**
     * The natural patch's shots: the whole island, then the cave, the ledge, the waterfall, the lake, the snowy top.
     */
    private void planNature() {
        double cx = NX + NATURE / 2.0, cz = NZ + NATURE / 2.0;
        shots.add(new Shot("nature-overview-yaw45", cx, cz, 45, 5));
        shots.add(new Shot("nature-overview-yaw225", cx, cz, 225, 5));
        shots.add(new Shot("nature-overview-pitch60", cx, cz, 45, 5).pitch(60));
        shots.add(new Shot("nature-cave-mouth-yaw45", NX + 46, NZ + 46, 45, 14));
        shots.add(new Shot("nature-ledge-yaw270", NX + 14, NZ + 30, 270, 14));
        shots.add(new Shot("nature-ledge-pitch15", NX + 14, NZ + 30, 270, 14).pitch(15));
        shots.add(new Shot("nature-waterfall-yaw45", NX + 61, NZ + 52, 45, 14));
        shots.add(new Shot("nature-waterfall-yaw0", NX + 61, NZ + 52, 0, 14));
        shots.add(new Shot("nature-lake-yaw135", NX + 68, NZ + 64, 135, 10));
        shots.add(new Shot("nature-hill-yaw225", NX + 30, NZ + 30, 225, 10));
        shots.add(new Shot("nature-cave-cut69-yaw45", NX + 38, NZ + 38, 45, 12).cut(G + 6));
        shots.add(new Shot("nature-overview-night", cx, cz, 45, 5).night());
        shots.add(
            new Shot("nature-cave-cut69-night", NX + 38, NZ + 38, 45, 12).cut(G + 6)
                .night());
    }

    /**
     * The scene's shots, a few: the whole of it, two buildings close, the shade under the overhang from low down, the
     * glass roof, the lit room cut open, and by night the whole and the room.
     */
    private void planLight() {
        double ox = LX + 16, oz = LZ - 10;
        shots.add(new Shot("light-overview-yaw45", ox, oz, 45, 4));
        shots.add(new Shot("light-temple-yaw45", LX - 35, LZ - 40, 45, 12));
        shots.add(new Shot("light-hall-yaw45", LX + 70, LZ - 23, 45, 12));
        shots.add(new Shot("light-tower-overhang-pitch15", LX - 12, LZ - 40, 45, 12).pitch(15));
        shots.add(new Shot("light-corridor-glass-yaw45", LX + 46, LZ + 16, 45, 12));
        shots.add(new Shot("light-room-cut70-yaw45", LX + 53, LZ - 38, 45, 12).cut(70));
        // By night, together, so the time of day changes once.
        shots.add(new Shot("light-overview-night", ox, oz, 45, 4).night());
        shots.add(
            new Shot("light-room-cut70-night", LX + 53, LZ - 38, 45, 12).cut(70)
                .night());
    }

    private void planGrid() {
        double step = 120;
        for (double z = OZ + step / 2; z < maxZ + step / 2; z += step) {
            for (double x = OX + step / 2; x < maxX + step / 2; x += step) {
                shots.add(new Shot(String.format("overview-x%d-z%d", (int) x, (int) z), x, z, 45, 8));
            }
        }
        if (ONLY != null) {
            // A custom run's few blocks: the whole grid close, from two sides.
            for (int z = OZ + 8; z < maxZ + 8; z += 18) {
                for (int x = OX + 15; x < maxX + 15; x += 30) {
                    shots.add(new Shot("close-x" + x + "-z" + z + "-yaw45", x, z, 45, 24));
                    shots.add(new Shot("close-x" + x + "-z" + z + "-yaw225", x, z, 225, 24));
                }
            }
        }
        for (String mod : ONLY != null ? new String[0] : CLOSE_MODS) {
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
            int z0 = farZ0();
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
        serverTasks.add(
            () -> MinecraftServer.getServer()
                .worldServerForDimension(0)
                .setWorldTime(night ? 18000 : 6000));
    }

    /** Whether the client's world has heard it is night (the time {@link #setNight} sets: 18000, or 6000 by day). */
    private static boolean clientIsNight(Minecraft mc) {
        long time = mc.theWorld == null ? 6000 : mc.theWorld.getWorldTime() % 24000;
        return time >= 13000 && time < 23000;
    }

    /**
     * No entity but players in the grid's part of the server world, spawned or loaded with a chunk: placed blocks made
     * some (seats, holograms, items), and one, added while the server was telling the player of a chunk's entities,
     * crashed it (a ConcurrentModificationException in EntityTracker). Nor are they wanted in the pictures.
     */
    @SubscribeEvent
    public void entityJoin(net.minecraftforge.event.entity.EntityJoinWorldEvent event) {
        if (buildRequested && !event.world.isRemote
            && event.world.provider.dimensionId == 0
            && !(event.entity instanceof net.minecraft.entity.player.EntityPlayer)
            && event.entity.posX < FROZEN_X) {
            event.setCanceled(true);
        }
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
        showInTitle();
        lockPlayer(mc);
        try {
            switch (state) {
                case MENU:
                    if (mc.theWorld == null && mc.currentScreen != null) {
                        menuTicks++;
                    }
                    if (menuTicks > MENU_WAIT) {
                        // A finished run's results make way for a new run; a stopped one's stay, to go on from.
                        File outDir = out();
                        if (new File(outDir, "DONE").isFile()) {
                            // All but the settings.
                            File[] old = outDir.listFiles();
                            for (File f : old == null ? new File[0] : old) {
                                if (!f.getName()
                                    .equals(SETTINGS)) {
                                    org.apache.commons.io.FileUtils.deleteQuietly(f);
                                }
                            }
                        }
                        startedAt = System.currentTimeMillis();
                        log = new PrintWriter(new FileWriter(new File(out(), "allblocks.log"), true));
                        keepSettings(mc);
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
                        // JourneyMap's map of an earlier run's world: else it is copied into this one (its pictures,
                        // and the notice of it over every picture of the map).
                        org.apache.commons.io.FileUtils
                            .deleteQuietly(new File(mc.mcDataDir, "journeymap/data/sp/wfall"));
                        WorldSettings ws = new WorldSettings(
                            1234L,
                            WorldSettings.GameType.CREATIVE,
                            false,
                            false,
                            WorldType.FLAT);
                        ws.enableCommands();
                        // A void world: no terrain, trees, ores or mobs to make or clear; the server lays a floor of
                        // grass only under what it builds (clearChunk).
                        ws.func_82750_a("2;0;1;");
                        log(
                            "launching world from " + mc.currentScreen.getClass()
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
                    if (ticks > (LIGHT_ONLY ? 300 : 600)) {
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
                    // Counted from when the client is where the shot is taken from (the server moves it a tick or
                    // more later); never more than 45 s all told.
                    if (mc.thePlayer == null) {
                        break;
                    }
                    if (mc.thePlayer.getDistanceSq(eye[0], eye[1], eye[2]) < 4) {
                        ingameWait++;
                    } else {
                        ingameStuck++;
                    }
                    if (ingameWait > ingameNeed || ingameStuck > 900) {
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
                        if (QUIT) {
                            mc.shutdown();
                        } else {
                            finish(mc);
                        }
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

    private int ingameNeed = 20, ingameStuck;
    /** Where the in-game camera of the shot stands (the player's feet). */
    private final double[] eye = new double[3];

    /** Whether a picture was taken by an earlier run that stopped: the next run goes on from where it stopped. */
    private boolean done(String kind, Shot s) {
        File f = new File(
            new File(out(), "screenshots"),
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
        boolean timeChanges = s.night != nightNow;
        setNight(s.night);
        // Three waits: going to another place (the grid, the scene, the natural patch), the client has to get and draw
        // all its chunks, 15 s; in the same place but farther than FAR_MOVE (along the grid, say), some chunks come
        // into
        // view to be drawn, 8 s; close by every chunk is drawn already, 2 s for the move and the new view. A new time
        // of day reaches the client within a second: 2 s more.
        boolean newArea = !s.area()
            .equals(lastArea);
        boolean farMove = !newArea && Math.hypot(s.x - lastShotX, s.z - lastShotZ) > FAR_MOVE;
        ingameNeed = (newArea ? 300 : farMove ? 160 : 40) + (timeChanges && !newArea ? 40 : 0);
        ingameStuck = 0;
        lastArea = s.area();
        lastShotX = s.x;
        lastShotZ = s.z;
        mc.gameSettings.viewBobbing = false;
        // World blocks the map's screen holds from top to bottom, across the view (the map is a true orthographic
        // view).
        double high = mc.displayHeight / (double) ScaledScreen.factor(mc) / s.scale;
        double fov = Math.max(12, Math.toDegrees(2 * Math.atan(high / 2 / 110)));
        double d = high / 2 / Math.tan(Math.toRadians(fov / 2));
        // Flying widens the view by a tenth.
        mc.gameSettings.fovSetting = (float) (fov / 1.1);
        double a = Math.toRadians(s.yaw), e = Math.toRadians(s.pitch);
        double eyeX = s.x + Math.sin(a) * Math.cos(e) * d, eyeZ = s.z + Math.cos(a) * Math.cos(e) * d;
        double eyeY = IsoProjection.REFERENCE_Y + Math.sin(e) * d;
        log(String.format("ingame %s: fov %.1f, %.1f blocks away", s.name, fov, d));
        eye[0] = eyeX;
        eye[1] = eyeY - 1.62;
        eye[2] = eyeZ;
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
        // After the frame's picture, if one is taken.
        frameEnd(mc);
        drawProgress(mc);
    }

    private void frameEnd(Minecraft mc) {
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
            // The server's new time of day reaches the client up to a second later: until then the map is lit wrong.
            boolean timeRight = clientIsNight(mc) == shots.get(shotIndex).night;
            boolean idle = FreeView.INSTANCE.backlog() == 0 && !FreeView.INSTANCE.stats.pending && timeRight;
            settledFrames = idle ? settledFrames + 1 : 0;
            if (checkStage == 0) {
                if ((shotFrames > (mapNewArea ? 180 : mapFarMove ? 120 : 60)
                    && settledFrames >= (mapNewArea ? 60 : mapFarMove ? 40 : 20))
                    || shotFrames > (timeRight ? 600 : 1200)) {
                    // Settled: the drawing checked against the blocks recorded first (phantoms and holes).
                    FreeView.INSTANCE.lastCheck = null;
                    FreeView.INSTANCE.askCheck();
                    checkStage = 1;
                    checkWait = 0;
                }
            } else if (checkStage == 1) {
                int[] c = FreeView.INSTANCE.lastCheck;
                if (c != null || ++checkWait > 30) {
                    recordCheck(shots.get(shotIndex), c);
                    checkStage = 2;
                    checkWait = 0;
                }
            } else if (++checkWait >= 2) {
                // The checked frame wrote see-through things to the depth: the picture is of a later one.
                snapPending = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            log("error: " + t);
            snapPending = false;
        }
    }

    /** Whether the map shot is the first of its place (the lighting scene, the natural patch, the grid). */
    private boolean mapNewArea = true;
    private String mapLastArea;
    /** Whether the map shot is in the same place as the one before but farther than {@link #FAR_MOVE}. */
    private boolean mapFarMove;
    private double mapLastX, mapLastZ, lastShotX, lastShotZ;
    /** A move between two shots of a place farther than this (blocks) brings chunks into view to be drawn. */
    static final double FAR_MOVE = 40;

    /** 0 settling, 1 the check asked, 2 checked: the picture next. */
    private int checkStage, checkWait;
    /** Each map shot's check: name, points, phantoms, holes. */
    private final List<Object[]> checks = new ArrayList<>();

    /** Writes a shot's check to {@code checks.tsv} and the log. */
    private void recordCheck(Shot s, int[] c) {
        if (c == null) {
            log("check " + s.name + ": none (the 3D view did not draw it)");
            return;
        }
        checks.add(new Object[] { s.name, c[0], c[1], c[2] });
        log(String.format("check %s: %d points, %d phantoms, %d holes", s.name, c[0], c[1], c[2]));
        File f = new File(out(), "checks.tsv");
        boolean fresh = !f.isFile();
        try (PrintWriter p = new PrintWriter(new FileWriter(f, true))) {
            if (fresh) {
                p.println("shot\tpoints\tphantoms\tholes\tbad per 1000");
            }
            p.println(s.name + "\t" + c[0] + "\t" + c[1] + "\t" + c[2] + "\t" + badPerMille(c[0], c[1], c[2]));
        } catch (java.io.IOException e) {
            log("could not write " + f + ": " + e);
        }
    }

    private static long badPerMille(int points, int phantoms, int holes) {
        return points == 0 ? 0 : Math.round(1000.0 * (phantoms + holes) / points);
    }

    /** The shots the check liked least, worst first, to the log. */
    private void logWorstChecks() {
        checks.sort(
            (a, b) -> Long.compare(
                badPerMille((Integer) b[1], (Integer) b[2], (Integer) b[3]),
                badPerMille((Integer) a[1], (Integer) a[2], (Integer) a[3])));
        int phantoms = 0, holes = 0;
        for (Object[] c : checks) {
            phantoms += (Integer) c[2];
            holes += (Integer) c[3];
        }
        checkedShots = checks.size();
        phantomsAll = phantoms;
        holesAll = holes;
        log("CHECK " + checks.size() + " shots: " + phantoms + " phantoms, " + holes + " holes in all; worst:");
        for (int i = 0; i < Math.min(10, checks.size()); i++) {
            Object[] c = checks.get(i);
            log(
                String.format(
                    "  %s: %d phantoms, %d holes of %d points (%d per 1000)",
                    c[0],
                    c[2],
                    c[3],
                    c[1],
                    badPerMille((Integer) c[1], (Integer) c[2], (Integer) c[3])));
        }
    }

    private void nextMapShot(GuiWorldMap map) {
        shotIndex++;
        shotFrames = 0;
        settledFrames = 0;
        checkStage = 0;
        if (shotIndex >= shots.size()) {
            logWorstChecks();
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
        // The first shot of a place waits for its chunks to be built; the next ones there only for the move.
        Shot next = shots.get(shotIndex);
        mapNewArea = !next.area()
            .equals(mapLastArea);
        mapFarMove = !mapNewArea && Math.hypot(next.x - mapLastX, next.z - mapLastZ) > FAR_MOVE;
        mapLastArea = next.area();
        mapLastX = next.x;
        mapLastZ = next.z;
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
            zip(dir, new File(dir, ZIP));
            System.out.println("[wayfarmap allblocks] results in " + dir);
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] collecting results failed: " + t);
        }
    }

    private static void zip(File dir, File to) throws java.io.IOException {
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(to))) {
            for (File f : org.apache.commons.io.FileUtils.listFiles(dir, null, true)) {
                if (f.equals(to)) {
                    continue;
                }
                String name = dir.getName() + "/"
                    + dir.toURI()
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
        /** How it stands in the grid ({@link #PAIR} ...), found by trying it ({@link #probe}). */
        int kind = PAIR;
        /** For {@link #TURNS}: the ways of placing it ({@link #VARIANTS}) that each give a different block. */
        int[] variants = { 0 };
        /** Its place in the grid: north-west corner, width along x, depth along z. */
        int x, z, w = 2, d = 1;

        Entry(String mod, String label, ItemStack stack, Block fluid) {
            this.mod = mod;
            this.label = label;
            this.stack = stack;
            this.fluid = fluid;
        }

        String kindName() {
            return kind == FLUID ? "fluid"
                : kind == PATCH ? "patch" : kind == TURNS ? "turns " + variants.length : "pair";
        }
    }

    /**
     * Kinds of grid spot: a pair of a plain cube; a 3 x 3 patch of a block whose look depends on its neighbours (pipes,
     * fences, panes, connected textures, tile entities: corners, T joins and a crossing); a row of a block that can be
     * turned, once each way it can be placed that gives a different block; a fluid shut in by barriers.
     */
    static final int PAIR = 0, PATCH = 1, TURNS = 2, FLUID = 3;

    /**
     * The ways of placing a block, as a player would: {yaw, pitch, face clicked, where the player stands (0 two blocks
     * back along the look, 1 above, 2 below)}. Looking south, west, north and east onto the top; from above; from
     * below onto the bottom of the block over it; onto the south face of a block to the north; onto the east face of
     * a block to the west. The first is how every other block of the grid is placed.
     */
    static final int[][] VARIANTS = { { 0, 0, 1, 0 }, { 90, 0, 1, 0 }, { 180, 0, 1, 0 }, { 270, 0, 1, 0 },
        { 0, 90, 1, 1 }, { 0, -90, 0, 2 }, { 0, 0, 3, 0 }, { 270, 0, 5, 0 } };

    private List<Entry> entries;
    private int placed;
    private PrintWriter layout;

    @SubscribeEvent
    public void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            if (buildRequested) {
                freezeGrid();
            }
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
        if (!built) {
            keepPlayersUp();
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
                w.loadedTileEntityList = new TickedTiles(w.loadedTileEntityList);
                entries = LIGHT_ONLY ? new ArrayList<>() : collect();
                layout = new PrintWriter(new FileWriter(new File(out(), "allblocks-layout.tsv")));
                layout.println("x\tz\tmod\tname\tnote");
                System.out.println("[wayfarmap allblocks] entries: " + entries.size());
            }
            FakePlayer fake = FakePlayerFactory.getMinecraft(w);
            // Each block tried first, apart, to know how it stands in the grid; then the grid laid out, the ground
            // cleared and floored round it, the grid placed.
            if (!probeAll(w, fake)) {
                return;
            }
            if (!laidOut) {
                layOut();
                laidOut = true;
            }
            if (!clearClean(w, fake)) {
                return;
            }
            long end = System.nanoTime() + 40_000_000L;
            while (placed < entries.size() && System.nanoTime() < end) {
                Entry e = entries.get(placed);
                int x = e.x, z = e.z;
                maxX = Math.max(maxX, x + e.w);
                maxZ = Math.max(maxZ, z + e.d);
                for (int cx = (x - 1) >> 4; cx <= (x + e.w) >> 4; cx++) {
                    for (int cz = (z - 1) >> 4; cz <= (z + e.d) >> 4; cz++) {
                        w.theChunkProviderServer.loadChunk(cx, cz);
                    }
                }
                try {
                    if (e.fluid != null) {
                        // A block of it standing in the grid as the blocks round it do, on glass, shut in by barriers
                        // on every side and over it: gases rise and spread (steam's cloud covered the blocks round
                        // it), liquids flow. Barriers are drawn neither in game nor on the map, so its sides show.
                        Block wall = block("etfuturum:barrier", Blocks.glass);
                        for (int dx = -1; dx <= 2; dx++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                if (dz != 0 || dx < 0 || dx > 1) {
                                    w.setBlock(x + dx, G + 1, z + dz, wall, 0, 2);
                                }
                            }
                        }
                        for (int dx = 0; dx < 2; dx++) {
                            w.setBlock(x + dx, G, z, Blocks.glass, 0, 2);
                            w.setBlock(x + dx, G + 2, z, wall, 0, 2);
                            w.setBlock(x + dx, G + 1, z, e.fluid, 0, 2);
                        }
                    } else {
                        if (e.kind == TURNS) {
                            for (int i = 0; i < e.variants.length; i++) {
                                place(w, fake, e.stack, x + 2 * i, G + 1, z, e.variants[i]);
                            }
                        } else {
                            for (int dz = 0; dz < e.d; dz++) {
                                for (int dx = 0; dx < e.w; dx++) {
                                    place(w, fake, e.stack, x + dx, G + 1, z + dz, 0);
                                }
                            }
                        }
                        if (drawsFar(w, x, z, e.w, e.d)) {
                            // Its picture would cover its neighbours': taken away, placed apart after the grid.
                            clearSpot(w, x, z, e.w, e.d);
                            far.add(e);
                            layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tMOVED (draws far)");
                            placed++;
                            continue;
                        }
                    }
                    layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\t" + e.kindName());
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
                if (SCENE) {
                    buildScene(w, fake);
                }
                if (NATURE_ON) {
                    buildNature(w, fake);
                }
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

    /** Everything west of this x (the grid, the blocks that draw far, the trying pad) gets no scheduled ticks. */
    static final int FROZEN_X = LX - 300;
    private Field pendingSet, pendingTree;

    /**
     * Drops the scheduled block ticks of the grid before the world runs them: what is photographed stays as placed
     * (no fluid flows, nothing falls, no redstone changes), and no block's tick crashes the server. A fluid shut in on
     * every side did (Hard Ender Expansion's ender goo picks a random side to flow to, and had none). The scene and the
     * natural patch keep theirs: the waterfall flows.
     */
    @SuppressWarnings("rawtypes")
    private void freezeGrid() {
        try {
            WorldServer w = MinecraftServer.getServer()
                .worldServerForDimension(0);
            if (pendingSet == null) {
                pendingSet = ReflectionHelper
                    .findField(WorldServer.class, "pendingTickListEntriesHashSet", "field_73064_N");
                pendingTree = ReflectionHelper
                    .findField(WorldServer.class, "pendingTickListEntriesTreeSet", "field_73065_O");
            }
            java.util.Set set = (java.util.Set) pendingSet.get(w);
            java.util.Set tree = (java.util.Set) pendingTree.get(w);
            for (java.util.Iterator it = tree.iterator(); it.hasNext();) {
                net.minecraft.world.NextTickListEntry e = (net.minecraft.world.NextTickListEntry) it.next();
                if (e.xCoord < FROZEN_X) {
                    it.remove();
                    set.remove(e);
                }
            }
        } catch (Throwable t) {
            if (!freezeFailed) {
                freezeFailed = true;
                System.out.println("[wayfarmap allblocks] could not drop the grid's scheduled ticks: " + t);
            }
        }
    }

    private boolean freezeFailed;

    /**
     * The server's list of ticking tile entities, safe against a tile entity that adds to it or takes from it while
     * ticking (not through the world's queue for that): with every block of a modpack placed, one did, and the server
     * crashed (a ConcurrentModificationException in World.updateEntities). The world goes through it with an iterator
     * over a copy, its removals made on the list; the first tile entity of each class seen changing it is logged.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    static final class TickedTiles extends ArrayList {

        private final java.util.Set<String> told = new java.util.HashSet<>();

        TickedTiles(java.util.Collection from) {
            super(from);
        }

        @Override
        public java.util.Iterator iterator() {
            final Object[] copy = toArray();
            return new java.util.Iterator() {

                int i, size = size();
                Object last;

                @Override
                public boolean hasNext() {
                    check();
                    return i < copy.length;
                }

                @Override
                public Object next() {
                    check();
                    return last = copy[i++];
                }

                @Override
                public void remove() {
                    TickedTiles.this.remove(last);
                    size = size();
                }

                /** The list changed since the last one ticked: that one changed it. */
                private void check() {
                    if (size != size() && last != null
                        && told.add(
                            last.getClass()
                                .getName())) {
                        System.out.println(
                            "[wayfarmap allblocks] " + last.getClass()
                                .getName()
                                + " at "
                                + ((net.minecraft.tileentity.TileEntity) last).xCoord
                                + " "
                                + ((net.minecraft.tileentity.TileEntity) last).yCoord
                                + " "
                                + ((net.minecraft.tileentity.TileEntity) last).zCoord
                                + " changed the ticking tile entities while ticking ("
                                + size
                                + " -> "
                                + size()
                                + ")");
                    }
                    size = size();
                }
            };
        }
    }

    /**
     * The void world has no ground at its spawn: until the floor is built the player flies, and is lifted back if it
     * fell (the void kills even in creative).
     */
    private static void keepPlayersUp() {
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            if (!p.capabilities.isFlying) {
                p.capabilities.allowFlying = true;
                p.capabilities.isFlying = true;
                p.capabilities.disableDamage = true;
                p.sendPlayerAbilities();
            }
            if (p.posY < G) {
                p.playerNetServerHandler.setPlayerLocation(p.posX, G + 40, p.posZ, p.rotationYaw, p.rotationPitch);
            }
        }
    }

    private int probed;
    private boolean laidOut, probeReady;
    /** The grid's far corner once laid out ({@link #layOut}). */
    private int gridMaxX = OX, gridMaxZ = OZ;
    /**
     * Where each block is tried before the grid is laid out: on a pad of its own, beyond what the game draws from the
     * grid (16 chunks), never in a picture.
     */
    static final int PX = OX - 320, PZ = OZ - 320;
    /** The spot blocks are tried on now: moves on along x when one could not be taken away. */
    private int px = PX, pz = PZ;

    /**
     * Tries each block at {@link #PX}, {@link #PZ}, every way of placing it, a share each tick, and sets how it stands
     * in the grid ({@link Entry#kind}). True once done.
     */
    private boolean probeAll(WorldServer w, FakePlayer fake) {
        if (probed >= entries.size()) {
            return true;
        }
        if (!probeReady) {
            probePad(w);
            probeReady = true;
        }
        long end = System.nanoTime() + 40_000_000L;
        while (probed < entries.size() && System.nanoTime() < end) {
            Entry e = entries.get(probed++);
            if (!probeSpotClear(w)) {
                // The last block would not go: tried on from a new pad, beside the old.
                System.out.println("[wayfarmap allblocks] the trying spot is taken, moved on from " + px);
                px += 6;
                probePad(w);
            }
            try {
                probe(w, fake, e);
            } catch (Throwable t) {
                // A block that throws when placed or taken away again: a pair, its failure logged in the grid.
                System.out.println("[wayfarmap allblocks] trying " + e.label + " failed: " + t);
                e.kind = PAIR;
                e.variants = new int[] { 0 };
                e.w = 2;
                e.d = 1;
                try {
                    clearSpot(w, px - 1, pz - 1, 3, 3);
                } catch (Throwable ignored) {
                    // Left there: far from every picture.
                }
            }
        }
        if (probed < entries.size()) {
            return false;
        }
        // The pad and whatever placing dropped or let loose there go.
        fill(w, px - 2, G - 1, pz - 2, px + 2, G + 4, pz + 2, Blocks.air, 0);
        for (Object o : new ArrayList<Object>(w.loadedEntityList)) {
            net.minecraft.entity.Entity en = (net.minecraft.entity.Entity) o;
            if (!(en instanceof EntityPlayerMP) && en.posX > PX - 16
                && en.posX < px + 16
                && Math.abs(en.posZ - pz) < 16) {
                en.setDead();
            }
        }
        int[] kinds = new int[4];
        for (Entry e : entries) {
            kinds[e.kind]++;
        }
        System.out.println(
            "[wayfarmap allblocks] tried " + entries.size()
                + ": "
                + kinds[PAIR]
                + " pairs, "
                + kinds[PATCH]
                + " patches, "
                + kinds[TURNS]
                + " turned rows, "
                + kinds[FLUID]
                + " fluids");
        return true;
    }

    /** A pad of grass on dirt round the trying spot. */
    private void probePad(WorldServer w) {
        w.theChunkProviderServer.loadChunk(px >> 4, pz >> 4);
        fill(w, px - 2, G - 1, pz - 2, px + 2, G - 1, pz + 2, Blocks.dirt, 0);
        fill(w, px - 2, G, pz - 2, px + 2, G, pz + 2, Blocks.grass, 0);
    }

    /** Whether nothing stands on the trying spot and round it. */
    private boolean probeSpotClear(WorldServer w) {
        for (int i = 0; i < 9; i++) {
            for (int y = G + 1; y <= G + 4; y++) {
                if (!w.isAirBlock(px - 1 + i % 3, y, pz - 1 + i / 3)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * How a block stands in the grid: placed every way ({@link #VARIANTS}), a row of the ways that give different
     * blocks (block, metadata, and its tile entity's facing); else a patch if its look may depend on its neighbours
     * (not a plain opaque cube, or a tile entity); else a pair.
     */
    private void probe(WorldServer w, FakePlayer fake, Entry e) {
        if (e.fluid != null) {
            e.kind = FLUID;
            e.w = 2;
            e.d = 1;
            return;
        }
        List<String> seen = new ArrayList<>();
        List<Integer> ways = new ArrayList<>();
        for (int v = 0; v < VARIANTS.length; v++) {
            String sig = null;
            try {
                place(w, fake, e.stack, px, G + 1, pz, v);
                sig = signature(w, px, G + 1, pz);
            } catch (Throwable ignored) {
                // Fails in the grid too, where it is logged.
            }
            try {
                clearSpot(w, px - 1, pz - 1, 3, 3);
            } catch (Throwable t) {
                // Its taking away threw (a tile entity with no state yet): what is left is set to air without it.
                for (int i = 0; i < 9; i++) {
                    for (int y = G + 1; y <= G + 4; y++) {
                        w.removeTileEntity(px - 1 + i % 3, y, pz - 1 + i / 3);
                        w.setBlockToAir(px - 1 + i % 3, y, pz - 1 + i / 3);
                    }
                }
            }
            if (sig != null && !seen.contains(sig)) {
                seen.add(sig);
                ways.add(v);
            }
        }
        if (ways.size() > 1) {
            e.kind = TURNS;
            e.variants = new int[ways.size()];
            for (int i = 0; i < ways.size(); i++) {
                e.variants[i] = ways.get(i);
            }
            e.w = 2 * ways.size() - 1;
            e.d = 1;
            return;
        }
        Block b = Block.getBlockFromItem(e.stack.getItem());
        int meta = ((ItemBlock) e.stack.getItem()).getMetadata(e.stack.getItemDamage());
        boolean plain;
        try {
            plain = b.getRenderType() == 0 && b.isOpaqueCube() && !b.hasTileEntity(meta);
        } catch (Throwable t) {
            plain = false;
        }
        e.kind = plain ? PAIR : PATCH;
        e.w = plain ? 2 : 3;
        e.d = plain ? 1 : 3;
    }

    /** Lays the grid out in rows {@link #ROW} * 3 wide, each spot a block from the next, each row from the next. */
    private void layOut() {
        int x = OX, z = OZ, depth = 1, right = OX + ROW * 3;
        for (Entry e : entries) {
            if (x + e.w > right && x > OX) {
                z += depth + 1;
                x = OX;
                depth = 1;
            }
            e.x = x;
            e.z = z;
            x += e.w + 1;
            depth = Math.max(depth, e.d);
            gridMaxX = Math.max(gridMaxX, e.x + e.w - 1);
            gridMaxZ = Math.max(gridMaxZ, e.z + e.d - 1);
        }
        System.out
            .println("[wayfarmap allblocks] grid laid out over " + OX + ".." + gridMaxX + " x " + OZ + ".." + gridMaxZ);
    }

    /** Where the blocks that draw far start, south of the grid. */
    private int farZ0() {
        return gridMaxZ + 1 + FAR_GAP;
    }

    /**
     * Places a block as a player would, one of the ways of {@link #VARIANTS}: the fake player stands and looks so,
     * the block chooses its metadata from the face clicked and where on it ({@code onBlockPlaced}), then from the
     * player ({@code placeBlockAt}). True if placed.
     */
    private static boolean place(WorldServer w, FakePlayer fake, ItemStack stack, int x, int y, int z, int variant) {
        int[] p = VARIANTS[variant];
        double r = Math.toRadians(p[0]);
        if (p[3] == 1) {
            fake.setLocationAndAngles(x + 0.5, y + 3, z + 0.5, p[0], p[1]);
        } else if (p[3] == 2) {
            fake.setLocationAndAngles(x + 0.5, y - 3, z + 0.5, p[0], p[1]);
        } else {
            fake.setLocationAndAngles(x + 0.5 + Math.sin(r) * 2, y, z + 0.5 - Math.cos(r) * 2, p[0], p[1]);
        }
        fake.rotationYawHead = p[0];
        int side = p[2];
        float hx = side == 5 ? 1F : side == 4 ? 0F : 0.5F, hy = side == 1 ? 1F : side == 0 ? 0F : 0.5F,
            hz = side == 3 ? 1F : side == 2 ? 0F : 0.5F;
        ItemStack copy = stack.copy();
        fake.setCurrentItemOrArmor(0, copy);
        ItemBlock ib = (ItemBlock) copy.getItem();
        Block b = Block.getBlockFromItem(ib);
        int meta = b.onBlockPlaced(w, x, y, z, side, hx, hy, hz, ib.getMetadata(copy.getItemDamage()));
        return ib.placeBlockAt(copy, fake, w, x, y, z, side, hx, hy, hz, meta);
    }

    /** Tile entity tags that say which way a block faces, in any mod's naming. */
    private static final java.util.regex.Pattern FACING_TAG = java.util.regex.Pattern
        .compile("(?i)fac|orient|rot|dir|side|front|forward|heading|^up$");

    /** What tells one way of a placed block from another: block, metadata, its tile entity's facing tags. */
    private static String signature(WorldServer w, int x, int y, int z) {
        Block b = w.getBlock(x, y, z);
        if (b == Blocks.air) {
            return null;
        }
        StringBuilder s = new StringBuilder(String.valueOf(Block.blockRegistry.getNameForObject(b))).append(':')
            .append(w.getBlockMetadata(x, y, z));
        net.minecraft.tileentity.TileEntity te = w.getTileEntity(x, y, z);
        if (te != null) {
            net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
            try {
                te.writeToNBT(tag);
            } catch (Throwable ignored) {
                // Its facing unknown: told apart by metadata alone.
            }
            facingTags(tag, "", s);
        }
        return s.toString();
    }

    private static void facingTags(net.minecraft.nbt.NBTTagCompound tag, String prefix, StringBuilder s) {
        @SuppressWarnings("unchecked")
        java.util.Set<String> keys = new java.util.TreeSet<>(tag.func_150296_c());
        for (String key : keys) {
            net.minecraft.nbt.NBTBase v = tag.getTag(key);
            if (v instanceof net.minecraft.nbt.NBTTagCompound) {
                if (prefix.length() < 40) {
                    facingTags((net.minecraft.nbt.NBTTagCompound) v, prefix + key + ".", s);
                }
            } else
                if ((v instanceof net.minecraft.nbt.NBTBase.NBTPrimitive || v instanceof net.minecraft.nbt.NBTTagString)
                    && FACING_TAG.matcher(key)
                        .find()) {
                            s.append('|')
                                .append(prefix)
                                .append(key)
                                .append('=')
                                .append(v);
                        }
        }
    }

    /** Blocks whose tile entity draws well past its own block, taken out of the grid. */
    private final List<Entry> far = new ArrayList<>();
    private int farPlaced;
    /** Apart from each other and from the grid: room for what they draw round them. */
    static final int FAR_STEP = 16, FAR_GAP = 24;

    /**
     * Whether a tile entity at the grid spot (w x d blocks, and what they put above) draws more than two blocks past
     * its
     * own block, or everywhere: a sphere, a beam, a hologram that would cover the blocks round it.
     */
    private static boolean drawsFar(WorldServer w, int x, int z, int wide, int deep) {
        for (int i = 0; i < wide * deep; i++) {
            for (int y = G + 1; y <= G + 4; y++) {
                net.minecraft.tileentity.TileEntity te = w.getTileEntity(x + i % wide, y, z + i / wide);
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

    /** Empties a grid spot of w x d blocks and what they stand up into. */
    private static void clearSpot(WorldServer w, int x, int z, int wide, int deep) {
        for (int i = 0; i < wide * deep; i++) {
            for (int y = G + 4; y >= G + 1; y--) {
                w.removeTileEntity(x + i % wide, y, z + i / wide);
                w.setBlock(x + i % wide, y, z + i / wide, Blocks.air, 0, 2);
            }
        }
    }

    /**
     * Places the blocks that draw far south of the grid, each pair {@link #FAR_STEP} from the next, a share each tick.
     * True once done.
     */
    private boolean placeFar(WorldServer w, FakePlayer fake) {
        int perRow = ROW * 3 / FAR_STEP, z0 = farZ0();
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
                for (int dx = 0; dx < 2; dx++) {
                    place(w, fake, e.stack, x + dx, G + 1, z, 0);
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
     * are, ice doesn't melt. A chunk section counts its blocks that want them as they are placed, so this is done
     * before
     * anything is placed.
     */
    /** The blocks whose random ticks the run stopped, to give them back after it. */
    private static final List<Block> STOPPED = new ArrayList<>();

    private static void stopRandomTicks() {
        Field f = ReflectionHelper.findField(Block.class, "needsRandomTick", "field_149789_z");
        int n = 0;
        for (Object o : Block.blockRegistry) {
            try {
                if (f.getBoolean(o)) {
                    f.setBoolean(o, false);
                    STOPPED.add((Block) o);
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
     * Clears the ground round the grid and the scene and lays the floor there (three chunks past them: void beyond), a
     * share each tick.
     * True once done.
     */
    private boolean clearClean(WorldServer w, FakePlayer fake) {
        if (toClear == null) {
            toClear = new ArrayList<>();
            toLoad = new ArrayList<>();
            int pad = 3;
            if (!LIGHT_ONLY) {
                int gridX = gridMaxX, gridZ = gridMaxZ;
                for (int cx = (OX >> 4) - pad; cx <= (gridX >> 4) + pad; cx++) {
                    for (int cz = (OZ >> 4) - pad; cz <= (gridZ >> 4) + pad; cz++) {
                        toClear.add(new int[] { cx, cz });
                    }
                }
            }
            pad = 3;
            for (int cx = ((LX - 60) >> 4) - pad; SCENE && cx <= ((LX + 90) >> 4) + pad; cx++) {
                for (int cz = ((LZ - 60) >> 4) - pad; cz <= ((LZ + 40) >> 4) + pad; cz++) {
                    toClear.add(new int[] { cx, cz });
                }
            }
            // The natural patch: its chunks only (it is an island; its floor is built over by buildNature).
            for (int cx = NX >> 4; NATURE_ON && cx < (NX + NATURE) >> 4; cx++) {
                for (int cz = NZ >> 4; cz < (NZ + NATURE) >> 4; cz++) {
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
            System.out
                .println("[wayfarmap allblocks] loading " + toLoad.size() + ", clearing " + toClear.size() + " chunks");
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
            System.out
                .println("[wayfarmap allblocks] using " + stack + " at " + x + " " + y + " " + z + " failed: " + t);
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
                    tag.setInteger(
                        "Shape",
                        c.getField("id")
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

    /**
     * Takes away what mods' generation put there (even a void world gets some), then lays the floor: grass at
     * {@link #G} over dirt, written straight into the chunk (no one sees it yet), once a chunk.
     */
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
        net.minecraft.world.chunk.Chunk chunk = w.getChunkFromChunkCoords(cx, cz);
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                chunk.func_150807_a(lx, G, lz, Blocks.grass, 0);
                chunk.func_150807_a(lx, G - 1, lz, Blocks.dirt, 0);
            }
        }
        chunk.generateSkylightMap();
        chunk.isModified = true;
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
     * The lighting scene round {@link #LX}, {@link #LZ}, all of one light material (white concrete, and
     * ArchitectureCraft shapes of it), so that light and shade alone show. Three plain forms stay: a tower under a wide
     * overhang, a closed room lit inside, a corridor half roofed with glass. The rest is built of ArchitectureCraft's
     * shapes: a Doric temple (stepped base, columns, architrave, a frieze of triglyphs, a tiled gable roof), a keep
     * with
     * domed round towers, an arched gate and arched windows, a two-tiered arcaded aqueduct with a balustrade, a hall
     * with rounded corners, window frames and a hipped roof, a spiral stair round a column, a domed pavilion on
     * columns, and every shape the mod has, in rows.
     */
    private void buildScene(WorldServer w, FakePlayer fake) {
        for (int cx = (LX - 60) >> 4; cx <= (LX + 90) >> 4; cx++) {
            for (int cz = (LZ - 60) >> 4; cz <= (LZ + 40) >> 4; cz++) {
                w.theChunkProviderServer.loadChunk(cx, cz);
            }
        }
        Block m = block("etfuturum:concrete", Blocks.quartz_block);
        int mm = 0;
        sceneBlock = m;
        Block glass = Blocks.stained_glass, light = Blocks.glowstone;
        int y0 = G + 1, x = LX, z = LZ;
        // Tower 8 x 8 x 24 under an overhang 20 x 20, 4 thick, a light under it.
        fill(w, x - 16, y0, z - 44, x - 9, y0 + 23, z - 37, m, mm);
        fill(w, x - 22, y0 + 20, z - 50, x - 3, y0 + 23, z - 31, m, mm);
        set(w, x - 5, y0, z - 33, light, 0);
        // Closed room 12 x 12, a door to the south, a slit window to the east, a light inside.
        fill(w, x + 48, y0, z - 44, x + 59, y0 + 8, z - 33, m, mm);
        fill(w, x + 49, y0, z - 43, x + 58, y0 + 7, z - 34, Blocks.air, 0);
        fill(w, x + 53, y0, z - 33, x + 54, y0 + 2, z - 33, Blocks.air, 0);
        fill(w, x + 59, y0 + 2, z - 40, x + 59, y0 + 5, z - 40, Blocks.air, 0);
        set(w, x + 50, y0, z - 42, light, 0);
        // Corridor 24 long, closed and lit at its west end, roofed with concrete then glass.
        fill(w, x + 35, y0, z + 18, x + 58, y0 + 3, z + 21, m, mm);
        fill(w, x + 36, y0, z + 19, x + 58, y0 + 2, z + 20, Blocks.air, 0);
        fill(w, x + 47, y0 + 3, z + 19, x + 58, y0 + 3, z + 20, glass, 0);
        set(w, x + 36, y0, z + 19, light, 0);
        String base = String.valueOf(Block.blockRegistry.getNameForObject(m));
        // ArchitectureCraft takes only some blocks as a shape's material: the first of these it takes.
        acMaterials = new String[][] { { base, "0" }, { "minecraft:quartz_block", "0" }, { "minecraft:wool", "0" },
            { "minecraft:stone", "0" } };
        acMaterial = null;
        if (shape("Pillar", base, 0) == null) {
            System.out.println("[wayfarmap allblocks] no ArchitectureCraft: the scene has only its plain forms");
            return;
        }
        temple(w, fake, x - 44, y0, z - 46);
        keep(w, fake, x + 14, y0, z - 44);
        aqueduct(w, fake, x - 40, y0, z - 14);
        hall(w, fake, x + 64, y0, z - 28);
        spiral(w, fake, x - 30, y0, z + 20);
        pavilion(w, fake, x - 8, y0, z + 20);
        catalogue(w, fake, x + 6, y0, z + 10);
        System.out.println(
            "[wayfarmap allblocks] scene built at " + LX
                + " "
                + LZ
                + ": "
                + acPlaced
                + " shapes of "
                + (acMaterial == null ? "nothing" : acMaterial[0])
                + ", "
                + acFailed
                + " not placed");
    }

    private Block sceneBlock;
    private String[][] acMaterials;
    private String[] acMaterial;
    private int acPlaced, acFailed;

    /**
     * Corners of shapes at turn 0, {x, z} (-1 west or north, 1 east or south), read from the mod's models: the axis of
     * the large quarter cylinder (round_inner_corner's hollow is round the opposite one), the middle of the large
     * eighth sphere (at its bottom).
     */
    private static final int[] CYLINDER_AXIS = { -1, 1 }, SPHERE_MIDDLE = { -1, 1 }, HOLLOW_MIDDLE = { 1, -1 };

    /**
     * An ArchitectureCraft shape at x y z (what was there goes), lying on {@code side} (0 the ground, 2 against the
     * north: its own z then points down) and turned {@code turn} quarter turns. True if placed.
     */
    private boolean ac(WorldServer w, FakePlayer fake, String shape, int x, int y, int z, int side, int turn) {
        w.setBlock(x, y, z, Blocks.air, 0, 2);
        String[][] mats = acMaterial != null ? new String[][] { acMaterial } : acMaterials;
        for (String[] mat : mats) {
            if (use(w, fake, shape(shape, mat[0], Integer.parseInt(mat[1])), x, y, z, 180) && !w.isAirBlock(x, y, z)) {
                acMaterial = mat;
                orient(w, x, y, z, side, turn);
                acPlaced++;
                return true;
            }
        }
        acFailed++;
        return false;
    }

    /** Sets the side and turn of the shape at x y z, whichever way placing it chose. */
    private static void orient(WorldServer w, int x, int y, int z, int side, int turn) {
        net.minecraft.tileentity.TileEntity te = w.getTileEntity(x, y, z);
        if (te == null) {
            return;
        }
        try {
            te.getClass()
                .getMethod("setSide", int.class)
                .invoke(te, side);
            te.getClass()
                .getMethod("setTurn", int.class)
                .invoke(te, turn);
            te.markDirty();
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] could not turn the shape at " + x + " " + y + " " + z + ": " + t);
        }
    }

    /**
     * The turn that brings a shape's corner from where it is at turn 0 ({@code base}) to (cx, cz). A turn is 90
     * degrees about y the mod's way: x goes to -z, east to north.
     */
    private static int turnFor(int[] base, int cx, int cz) {
        int bx = base[0], bz = base[1];
        for (int t = 0; t < 4; t++) {
            if (bx == cx && bz == cz) {
                return t;
            }
            int nx = bz;
            bz = -bx;
            bx = nx;
        }
        return 0;
    }

    /**
     * The turn of a shape whose front faces (dx, dz): at turn 0 the mod's facing shapes (roof tiles, stairs,
     * architrave)
     * face north, and each turn brings them round clockwise seen from above: east, south, west. Seen in the test:
     * guessing south turned every roof tile outward (the temple's roof came out as a row of ridges), guessing west
     * after north turned the hall's east and west slopes inward.
     */
    private static int face(int dx, int dz) {
        return dz < 0 ? 0 : dx > 0 ? 1 : dz > 0 ? 2 : 3;
    }

    /** The turn of a corner shape on the corner (cx, cz) of what it goes round: north-west first, then clockwise. */
    private static int cornerTurn(int cx, int cz) {
        return cz < 0 ? (cx < 0 ? 0 : 1) : (cx > 0 ? 2 : 3);
    }

    /** A round arch over a 2 wide opening, x and x + 1 at y in a wall along x: hollow corners stood up, side 2. */
    private void arch(WorldServer w, FakePlayer fake, int x, int y, int z) {
        // Standing on side 2 a shape's z is the world's -y: the hollow's middle is between the two, at their bottom.
        ac(w, fake, "AnticylinderLargeQuarter", x, y, z, 2, turnFor(HOLLOW_MIDDLE, 1, 1));
        ac(w, fake, "AnticylinderLargeQuarter", x + 1, y, z, 2, turnFor(HOLLOW_MIDDLE, -1, 1));
    }

    /** A round tower of radius one on the 2 x 2 blocks from ax, az, h high, domed. */
    private void roundTower(WorldServer w, FakePlayer fake, int ax, int az, int y0, int h) {
        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 2; j++) {
                int cx = i == 0 ? 1 : -1, cz = j == 0 ? 1 : -1;
                for (int y = y0; y < y0 + h; y++) {
                    ac(w, fake, "CylinderLargeQuarter", ax + i, y, az + j, 0, turnFor(CYLINDER_AXIS, cx, cz));
                }
                ac(w, fake, "SphereEighthLarge", ax + i, y0 + h, az + j, 0, turnFor(SPHERE_MIDDLE, cx, cz));
            }
        }
    }

    /**
     * A ring of shapes round x0..x1, z0..z1 at y, facing out, {@code a} and {@code b} by turns along the sides,
     * {@code corner} on the corners; filled inside.
     */
    private void ring(WorldServer w, FakePlayer fake, int x0, int z0, int x1, int z1, int y, String a, String b,
        String corner) {
        fill(w, x0 + 1, y, z0 + 1, x1 - 1, y, z1 - 1, sceneBlock, 0);
        for (int px = x0 + 1; px < x1; px++) {
            String s = (px - x0) % 2 == 0 ? a : b;
            ac(w, fake, s, px, y, z0, 0, face(0, -1));
            ac(w, fake, s, px, y, z1, 0, face(0, 1));
        }
        for (int pz = z0 + 1; pz < z1; pz++) {
            String s = (pz - z0) % 2 == 0 ? a : b;
            ac(w, fake, s, x0, y, pz, 0, face(-1, 0));
            ac(w, fake, s, x1, y, pz, 0, face(1, 0));
        }
        ac(w, fake, corner, x0, y, z0, 0, cornerTurn(-1, -1));
        ac(w, fake, corner, x1, y, z0, 0, cornerTurn(1, -1));
        ac(w, fake, corner, x0, y, z1, 0, cornerTurn(-1, 1));
        ac(w, fake, corner, x1, y, z1, 0, cornerTurn(1, 1));
    }

    /** A column: base, shaft of five, capital. */
    private void column(WorldServer w, FakePlayer fake, int x, int y, int z, String capital, int turn) {
        ac(w, fake, "PillarBase", x, y, z, 0, 0);
        for (int k = 1; k <= 5; k++) {
            ac(w, fake, "Pillar", x, y + k, z, 0, 0);
        }
        ac(w, fake, capital, x, y + 6, z, 0, turn);
    }

    /**
     * A Doric temple 19 x 13: three steps, a lit cella with a door to the south, columns all round, architrave and
     * frieze, a tiled gable roof along x (pediments at its ends), 17 high.
     */
    private void temple(WorldServer w, FakePlayer fake, int bx, int y0, int bz) {
        Block m = sceneBlock;
        int wide = 19, deep = 13;
        for (int k = 0; k < 3; k++) {
            fill(w, bx + k, y0 + k, bz + k, bx + wide - 1 - k, y0 + k, bz + deep - 1 - k, m, 0);
        }
        int x0 = bx + 2, z0 = bz + 2, x1 = bx + wide - 3, z1 = bz + deep - 3, y = y0 + 3;
        fill(w, x0 + 2, y, z0 + 2, x1 - 2, y + 6, z1 - 2, m, 0);
        fill(w, x0 + 3, y, z0 + 3, x1 - 3, y + 5, z1 - 3, Blocks.air, 0);
        int mid = (x0 + x1) / 2;
        fill(w, mid, y, z1 - 2, mid, y + 2, z1 - 2, Blocks.air, 0);
        set(w, x0 + 3, y, z0 + 3, Blocks.glowstone, 0);
        for (int px = x0; px <= x1; px += 2) {
            column(w, fake, px, y, z0, "DoricCapital", 0);
            column(w, fake, px, y, z1, "DoricCapital", 0);
        }
        for (int pz = z0 + 2; pz < z1; pz += 2) {
            column(w, fake, x0, y, pz, "DoricCapital", 0);
            column(w, fake, x1, y, pz, "DoricCapital", 0);
        }
        ring(w, fake, x0, z0, x1, z1, y + 7, "Architrave", "Architrave", "ArchitraveCorner");
        ring(w, fake, x0, z0, x1, z1, y + 8, "DoricTriglyph", "DoricMetope", "DoricTriglyphCorner");
        int ry = y + 9, half = (z1 - z0) / 2;
        for (int k = 0; k < half; k++) {
            for (int px = x0; px <= x1; px++) {
                if (k > 0) {
                    fill(w, px, ry, z0 + k, px, ry + k - 1, z0 + k, m, 0);
                    fill(w, px, ry, z1 - k, px, ry + k - 1, z1 - k, m, 0);
                }
                ac(w, fake, "RoofTile", px, ry + k, z0 + k, 0, face(0, -1));
                ac(w, fake, "RoofTile", px, ry + k, z1 - k, 0, face(0, 1));
            }
        }
        for (int px = x0; px <= x1; px++) {
            fill(w, px, ry, z0 + half, px, ry + half - 1, z0 + half, m, 0);
            ac(w, fake, "RoofRidge", px, ry + half, z0 + half, 0, face(0, 1));
        }
    }

    /**
     * A keep 12 x 12, 10 high, hollow and lit, battlements, an arched gate to the south, arched windows to the north
     * and south, round domed towers 14 high on its corners.
     */
    private void keep(WorldServer w, FakePlayer fake, int x0, int y0, int z0) {
        Block m = sceneBlock;
        int x1 = x0 + 11, z1 = z0 + 11, h = 10;
        fill(w, x0, y0, z0, x1, y0 + h - 1, z1, m, 0);
        fill(w, x0 + 1, y0, z0 + 1, x1 - 1, y0 + h - 2, z1 - 1, Blocks.air, 0);
        set(w, x0 + 3, y0, z0 + 3, Blocks.glowstone, 0);
        for (int i = 0; i <= 11; i += 2) {
            set(w, x0 + i, y0 + h, z0, m, 0);
            set(w, x0 + i, y0 + h, z1, m, 0);
            set(w, x0, y0 + h, z0 + i, m, 0);
            set(w, x1, y0 + h, z0 + i, m, 0);
        }
        fill(w, x0 + 5, y0, z1, x0 + 6, y0 + 2, z1, Blocks.air, 0);
        arch(w, fake, x0 + 5, y0 + 3, z1);
        for (int wx : new int[] { x0 + 2, x0 + 8 }) {
            for (int wz : new int[] { z0, z1 }) {
                fill(w, wx, y0 + 4, wz, wx + 1, y0 + 5, wz, Blocks.air, 0);
                arch(w, fake, wx, y0 + 6, wz);
            }
        }
        for (int[] c : new int[][] { { x0 - 1, z0 - 1 }, { x1, z0 - 1 }, { x0 - 1, z1 }, { x1, z1 } }) {
            roundTower(w, fake, c[0], c[1], y0, h + 4);
        }
    }

    /**
     * An aqueduct along x, 82 long, 2 deep, 10 high: 27 arches 4 high under 27 more 2 high, a balustrade along both
     * edges of its top.
     */
    private void aqueduct(WorldServer w, FakePlayer fake, int x0, int y0, int z) {
        int n = 27, x1 = x0 + 3 * n;
        for (int zz = z; zz <= z + 1; zz++) {
            fill(w, x0, y0, zz, x1, y0 + 9, zz, sceneBlock, 0);
            for (int i = 0; i < n; i++) {
                int ox = x0 + 3 * i + 1;
                fill(w, ox, y0, zz, ox + 1, y0 + 3, zz, Blocks.air, 0);
                arch(w, fake, ox, y0 + 4, zz);
                fill(w, ox, y0 + 6, zz, ox + 1, y0 + 7, zz, Blocks.air, 0);
                arch(w, fake, ox, y0 + 8, zz);
            }
        }
        for (int px = x0; px <= x1; px++) {
            ac(w, fake, "BalustradePlain", px, y0 + 10, z, 0, face(0, -1));
            ac(w, fake, "BalustradePlain", px, y0 + 10, z + 1, 0, face(0, 1));
        }
    }

    /**
     * A hall 14 x 10, 8 high, hollow and lit: its upright edges rounded, window frames along its long walls, an arched
     * door to the south, a hipped roof of rings of tiles a block in and up each.
     */
    private void hall(WorldServer w, FakePlayer fake, int x0, int y0, int z0) {
        Block m = sceneBlock;
        int x1 = x0 + 13, z1 = z0 + 9, h = 8;
        fill(w, x0, y0, z0, x1, y0 + h - 1, z1, m, 0);
        fill(w, x0 + 1, y0, z0 + 1, x1 - 1, y0 + h - 2, z1 - 1, Blocks.air, 0);
        set(w, x0 + 2, y0, z0 + 2, Blocks.glowstone, 0);
        for (int y = y0; y < y0 + h; y++) {
            ac(w, fake, "CylinderLargeQuarter", x0, y, z0, 0, turnFor(CYLINDER_AXIS, 1, 1));
            ac(w, fake, "CylinderLargeQuarter", x1, y, z0, 0, turnFor(CYLINDER_AXIS, -1, 1));
            ac(w, fake, "CylinderLargeQuarter", x0, y, z1, 0, turnFor(CYLINDER_AXIS, 1, -1));
            ac(w, fake, "CylinderLargeQuarter", x1, y, z1, 0, turnFor(CYLINDER_AXIS, -1, -1));
        }
        for (int px = x0 + 2; px < x1 - 1; px += 3) {
            for (int y = y0 + 3; y <= y0 + 4; y++) {
                ac(w, fake, "WindowFrame", px, y, z0, 0, face(0, -1));
                ac(w, fake, "WindowFrame", px, y, z1, 0, face(0, 1));
            }
        }
        fill(w, x0 + 6, y0, z1, x0 + 7, y0 + 1, z1, Blocks.air, 0);
        arch(w, fake, x0 + 6, y0 + 2, z1);
        for (int k = 0;; k++) {
            int ax = x0 + k, bx = x1 - k, az = z0 + k, bz = z1 - k, y = y0 + h + k;
            if (ax >= bx || az >= bz) {
                break;
            }
            for (int px = ax + 1; px < bx; px++) {
                ac(w, fake, "RoofTile", px, y, az, 0, face(0, -1));
                ac(w, fake, "RoofTile", px, y, bz, 0, face(0, 1));
            }
            for (int pz = az + 1; pz < bz; pz++) {
                ac(w, fake, "RoofTile", ax, y, pz, 0, face(-1, 0));
                ac(w, fake, "RoofTile", bx, y, pz, 0, face(1, 0));
            }
            ac(w, fake, "RoofOuterCorner", ax, y, az, 0, cornerTurn(-1, -1));
            ac(w, fake, "RoofOuterCorner", bx, y, az, 0, cornerTurn(1, -1));
            ac(w, fake, "RoofOuterCorner", ax, y, bz, 0, cornerTurn(-1, 1));
            ac(w, fake, "RoofOuterCorner", bx, y, bz, 0, cornerTurn(1, 1));
            fill(w, ax + 1, y, az + 1, bx - 1, y, bz - 1, m, 0);
        }
    }

    /**
     * A spiral stair of 16 steps round a column 16 high with a ball on top: stairs along the sides, slabs at corners.
     */
    private void spiral(WorldServer w, FakePlayer fake, int cx, int y0, int cz) {
        int h = 16;
        for (int y = y0; y < y0 + h; y++) {
            ac(w, fake, "Pillar", cx, y, cz, 0, 0);
        }
        ac(w, fake, "SphereFull", cx, y0 + h, cz, 0, 0);
        int[][] around = { { 0, -1 }, { 1, -1 }, { 1, 0 }, { 1, 1 }, { 0, 1 }, { -1, 1 }, { -1, 0 }, { -1, -1 } };
        for (int i = 0; i < h; i++) {
            int[] c = around[i % 8], next = around[(i + 1) % 8];
            if (c[0] != 0 && c[1] != 0) {
                ac(w, fake, "Slab", cx + c[0], y0 + i, cz + c[1], 0, 0);
            } else {
                // Rising toward the next step: its low side faces back.
                int dx = Integer.signum(next[0] - c[0]), dz = Integer.signum(next[1] - c[1]);
                ac(w, fake, "Stairs", cx + c[0], y0 + i, cz + c[1], 0, face(-dx, -dz));
            }
        }
    }

    /**
     * A pavilion: a platform 9 x 9 lit in the middle, eight columns (Corinthian on the corners, Ionic between), an
     * entablature with rounded corners, a stepped roof of tiles with round caps on its corners, a ball on a pole.
     */
    private void pavilion(WorldServer w, FakePlayer fake, int cx, int y0, int cz) {
        Block m = sceneBlock;
        fill(w, cx - 4, y0, cz - 4, cx + 4, y0, cz + 4, m, 0);
        set(w, cx, y0 + 1, cz, Blocks.glowstone, 0);
        for (int sx = -1; sx <= 1; sx++) {
            for (int sz = -1; sz <= 1; sz++) {
                if (sx == 0 && sz == 0) {
                    continue;
                }
                boolean corner = sx != 0 && sz != 0;
                column(
                    w,
                    fake,
                    cx + 3 * sx,
                    y0 + 1,
                    cz + 3 * sz,
                    corner ? "CorinthianCapital" : "IonicCapital",
                    corner ? cornerTurn(sx, sz) : face(sx, sz));
            }
        }
        int ey = y0 + 8;
        fill(w, cx - 3, ey, cz - 3, cx + 3, ey, cz + 3, m, 0);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                ac(w, fake, "CylinderLargeQuarter", cx + 3 * sx, ey, cz + 3 * sz, 0, turnFor(CYLINDER_AXIS, -sx, -sz));
            }
        }
        int y = ey + 1;
        for (int s = 3; s >= 1; s--, y++) {
            for (int i = -s + 1; i < s; i++) {
                ac(w, fake, "RoofTile", cx + i, y, cz - s, 0, face(0, -1));
                ac(w, fake, "RoofTile", cx + i, y, cz + s, 0, face(0, 1));
                ac(w, fake, "RoofTile", cx - s, y, cz + i, 0, face(-1, 0));
                ac(w, fake, "RoofTile", cx + s, y, cz + i, 0, face(1, 0));
            }
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    ac(w, fake, "SphereEighthLarge", cx + s * sx, y, cz + s * sz, 0, turnFor(SPHERE_MIDDLE, -sx, -sz));
                }
            }
            fill(w, cx - s + 1, y, cz - s + 1, cx + s - 1, y, cz + s - 1, m, 0);
        }
        ac(w, fake, "Pole", cx, y, cz, 0, 0);
        ac(w, fake, "SphereFull", cx, y + 1, cz, 0, 0);
    }

    /** Every shape ArchitectureCraft has, in rows of 11, 2 apart, as placed (turn 0). */
    private void catalogue(WorldServer w, FakePlayer fake, int x0, int y0, int z0) {
        try {
            Object[] shapes = Class.forName("gcewing.architecture.common.shape.Shape")
                .getEnumConstants();
            for (int i = 0; i < shapes.length; i++) {
                ac(w, fake, ((Enum<?>) shapes[i]).name(), x0 + (i % 11) * 2, y0, z0 + (i / 11) * 2, 0, 0);
            }
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] no shape catalogue: " + t);
        }
    }

    /** The natural patch: an island {@link #NATURE} blocks square south of the scene, on chunk lines. */
    static final int NATURE = 96, NX = (LX - 32) & ~15, NZ = (LZ + 128) & ~15;
    /** The patch's lake level. */
    static final int WATER = G - 1;

    /** A number in [0, 1) fixed for x, z and salt. */
    private static double hash(int x, int z, int salt) {
        long h = x * 73856093L ^ z * 19349663L ^ salt * 83492791L;
        h ^= h >>> 13;
        h *= 0x5bd1e995L;
        h ^= h >>> 15;
        return (h & 0xffffff) / (double) 0x1000000;
    }

    /**
     * Ground height of the patch at u, v (0 to {@link #NATURE} - 1): gentle waves, a hill to the north-west, a lake.
     */
    private static int natureHeight(int u, int v) {
        double h = G + 2 + 2.5 * Math.sin(u * 0.13) * Math.cos(v * 0.11) + 1.5 * Math.sin((u + 2 * v) * 0.07);
        h += 24 * Math.exp(-((u - 30) * (u - 30) + (v - 30) * (v - 30)) / (2.0 * 11 * 11));
        h -= 9 * Math.exp(-((u - 68) * (u - 68) + (v - 64) * (v - 64)) / (2.0 * 9 * 9));
        return (int) Math.round(h);
    }

    /**
     * Terrain as the map mostly meets it, which the void world otherwise lacks: an island of stone under dirt and
     * grass, a hill with a snowy top, a ledge overhanging its west side and a cave into its south-east side (a mouth
     * under an overhang, ore in its walls, a lit chamber with lava), a lake with a sandy shore and a gravel and clay
     * bed, a waterfall off a cliff into it, trees, grass and flowers.
     */
    private void buildNature(WorldServer w, FakePlayer fake) {
        for (int cx = NX >> 4; cx < (NX + NATURE) >> 4; cx++) {
            for (int cz = NZ >> 4; cz < (NZ + NATURE) >> 4; cz++) {
                w.theChunkProviderServer.loadChunk(cx, cz);
            }
        }
        // The ground, column by column, straight into the chunks (no one sees them yet).
        for (int u = 0; u < NATURE; u++) {
            for (int v = 0; v < NATURE; v++) {
                int x = NX + u, z = NZ + v, h = natureHeight(u, v);
                net.minecraft.world.chunk.Chunk chunk = w.getChunkFromBlockCoords(x, z);
                boolean shore = h >= WATER - 1 && h <= WATER + 1, under = h < WATER - 1;
                Block top = h > G + 21 ? Blocks.stone
                    : shore ? Blocks.sand
                        : under
                            ? (hash(x, z, 1) < 0.5 ? Blocks.gravel : hash(x, z, 2) < 0.4 ? Blocks.clay : Blocks.sand)
                            : Blocks.grass;
                Block soil = shore || under ? Blocks.sand : h > G + 21 ? Blocks.stone : Blocks.dirt;
                for (int y = G - 16; y <= G + 40; y++) {
                    Block b = y > h ? (y <= WATER ? Blocks.water : Blocks.air)
                        : y == h ? top : y >= h - 3 ? soil : Blocks.stone;
                    chunk.func_150807_a(x & 15, y, z & 15, b, 0);
                }
                if (h > G + 17 && h + 1 > WATER) {
                    chunk.func_150807_a(x & 15, h + 1, z & 15, Blocks.snow_layer, h > G + 21 ? 2 : 0);
                }
            }
        }
        for (int cx = NX >> 4; cx < (NX + NATURE) >> 4; cx++) {
            for (int cz = NZ >> 4; cz < (NZ + NATURE) >> 4; cz++) {
                net.minecraft.world.chunk.Chunk chunk = w.getChunkFromChunkCoords(cx, cz);
                chunk.generateSkylightMap();
                chunk.isModified = true;
            }
        }
        // A ledge overhanging the hill's west side.
        for (int u = 8; u <= 20; u++) {
            for (int v = 26; v <= 34; v++) {
                for (int y = G + 13; y <= G + 15; y++) {
                    if (w.isAirBlock(NX + u, y, NZ + v)) {
                        set(w, NX + u, y, NZ + v, y == G + 15 ? Blocks.grass : Blocks.stone, 0);
                    }
                }
            }
        }
        // The cave: a tunnel from the hill's south-east foot to a chamber under the hill, ore in its walls.
        int ax = NX + 52, az = NZ + 52, bx = NX + 30, bz = NZ + 30, cy = G + 4;
        java.util.List<int[]> carved = new ArrayList<>();
        for (int i = 0; i <= 44; i++) {
            double t = i / 44.0, px = ax + (bx - ax) * t, pz = az + (bz - az) * t;
            carve(w, px, cy, pz, 3, carved);
        }
        carve(w, bx, cy + 1, bz, 5, carved);
        for (int[] c : carved) {
            for (int[] n : new int[][] { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 },
                { 0, 0, -1 } }) {
                int x = c[0] + n[0], y = c[1] + n[1], z = c[2] + n[2];
                if (w.getBlock(x, y, z) == Blocks.stone) {
                    double r = hash(x * 31 + y, z, 3);
                    set(
                        w,
                        x,
                        y,
                        z,
                        r < 0.06 ? Blocks.coal_ore
                            : r < 0.09 ? Blocks.iron_ore
                                : r < 0.1 ? Blocks.gold_ore : r < 0.105 ? Blocks.diamond_ore : Blocks.stone,
                        0);
                }
            }
        }
        fill(w, bx - 1, G + 1, bz - 1, bx, G + 1, bz, Blocks.lava, 0);
        set(w, bx + 4, cy + 3, bz, Blocks.glowstone, 0);
        set(w, (ax + bx) / 2 + 2, cy + 2, (az + bz) / 2, Blocks.glowstone, 0);
        // A cliff on the lake's north shore, a pool on it pouring off its south side through a gap in its rim.
        int fx0 = NX + 58, fz0 = NZ + 44, fx1 = NX + 64, fz1 = NZ + 50, top = G + 14;
        fill(w, fx0, G - 6, fz0, fx1, top, fz1, Blocks.stone, 0);
        for (int x = fx0; x <= fx1; x++) {
            for (int z = fz0; z <= fz1; z++) {
                boolean rim = x == fx0 || x == fx1 || z == fz0 || z == fz1;
                if (rim && !(z == fz1 && x == (fx0 + fx1) / 2)) {
                    set(w, x, top + 1, z, Blocks.stone, 0);
                }
            }
        }
        // Flowing: set as a player would, so it spreads and falls (fluids flow on scheduled ticks, not random ones).
        w.setBlock((fx0 + fx1) / 2, top + 1, (fz0 + fz1) / 2, Blocks.flowing_water, 0, 3);
        // Trees, grass and flowers on the grass above the shore.
        java.util.Random rand = new java.util.Random(1234);
        int[][] trees = { { 12, 60 }, { 20, 72 }, { 26, 84 }, { 80, 18 }, { 86, 30 }, { 50, 84 }, { 40, 66 },
            { 14, 12 }, { 84, 86 } };
        for (int i = 0; i < trees.length; i++) {
            int x = NX + trees[i][0], z = NZ + trees[i][1], y = natureHeight(trees[i][0], trees[i][1]) + 1;
            if (w.getBlock(x, y - 1, z) != Blocks.grass) {
                continue;
            }
            net.minecraft.world.gen.feature.WorldGenAbstractTree tree = i % 3 == 0
                ? new net.minecraft.world.gen.feature.WorldGenBigTree(false)
                : i % 3 == 1 ? new net.minecraft.world.gen.feature.WorldGenForest(false, false)
                    : new net.minecraft.world.gen.feature.WorldGenTrees(false);
            tree.generate(w, rand, x, y, z);
        }
        for (int u = 0; u < NATURE; u++) {
            for (int v = 0; v < NATURE; v++) {
                int x = NX + u, z = NZ + v, h = natureHeight(u, v);
                if (w.getBlock(x, h, z) != Blocks.grass || !w.isAirBlock(x, h + 1, z)) {
                    continue;
                }
                double r = hash(x, z, 4);
                if (r < 0.12) {
                    set(w, x, h + 1, z, Blocks.tallgrass, 1);
                } else if (r < 0.14) {
                    set(w, x, h + 1, z, Blocks.yellow_flower, 0);
                } else if (r < 0.16) {
                    set(w, x, h + 1, z, Blocks.red_flower, (int) (hash(x, z, 5) * 9));
                }
            }
        }
        System.out.println("[wayfarmap allblocks] natural patch built at " + NX + " " + NZ);
    }

    /** Air in a ball of radius r round x y z, down to a block over the floor of the patch; the blocks taken noted. */
    private static void carve(WorldServer w, double x, double y, double z, double r, java.util.List<int[]> carved) {
        int R = (int) Math.ceil(r);
        for (int dx = -R; dx <= R; dx++) {
            for (int dy = -R; dy <= R; dy++) {
                for (int dz = -R; dz <= R; dz++) {
                    int bx = (int) Math.floor(x) + dx, by = (int) Math.floor(y) + dy, bz = (int) Math.floor(z) + dz;
                    if (by < G + 2 || dx * dx + dy * dy + dz * dz > r * r || w.isAirBlock(bx, by, bz)) {
                        continue;
                    }
                    set(w, bx, by, bz, Blocks.air, 0);
                    carved.add(new int[] { bx, by, bz });
                }
            }
        }
    }

    /** Blocks that act on the world by themselves: blow up, spread, eat blocks, open portals, spawn mobs. */
    private static final java.util.regex.Pattern UNSAFE = java.util.regex.Pattern.compile(
        "(?i)hole|tnt|nuke|nuclear_bomb|explos|bomb|charge|fire|portal|taint|flux|spawner|rift|eldritch|void_?gate|"
            + "teleport|anchor|meteor|blackhole|singularity_?bomb|mine$|landmine|hungry|creative_?dimension|vortex|golden_?egg");

    /**
     * Debug tools, by their own name (one block item holds many machines): GregTech's structure writer draws over
     * the world from a map its tile entities change while it reads it, and crashed the game.
     */
    private static boolean isDebug(ItemStack s) {
        try {
            return s.getUnlocalizedName()
                .toLowerCase()
                .contains("debug");
        } catch (Throwable t) {
            return false;
        }
    }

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
            if (id != null && UNSAFE.matcher(id + " " + block.getUnlocalizedName())
                .find()) {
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
                if (isDebug(s)) {
                    System.out.println("[wayfarmap allblocks] skipped (a debug tool): " + id + "@" + s.getItemDamage());
                    continue;
                }
                if (++n > PER_ITEM) {
                    System.out
                        .println("[wayfarmap allblocks] " + id + ": only the first " + PER_ITEM + " of " + subs.size());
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
            for (Entry e : l) {
                if (ONLY == null || ONLY.matcher(e.label)
                    .find()
                    || ONLY.matcher(shownName(e))
                        .find()) {
                    all.add(e);
                }
            }
        }
        if (ONLY != null) {
            System.out.println("[wayfarmap allblocks] custom run: " + all.size() + " blocks match " + ONLY.pattern());
        }
        return all;
    }

    /** What the game shows as a block's name, for {@code only} in {@code wayfarmap-test.properties}. */
    private static String shownName(Entry e) {
        try {
            return e.stack == null ? e.label : e.stack.getDisplayName();
        } catch (Throwable t) {
            return "";
        }
    }
}
