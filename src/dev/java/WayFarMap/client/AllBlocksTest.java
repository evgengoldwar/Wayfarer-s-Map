package WayFarMap.client;

import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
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
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.terraingen.SaplingGrowTreeEvent;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import WayFarMap.Config;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.map.MapRegion;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.map.iso.IsoProjection;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameRegistry;
import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * Dev test for a full modpack ({@code -Dwayfarmap.3dMapTest=true}): the game
 * then opens the test's screen instead of the main menu ({@link Screen}), where it is set up ({@link GuiTestSettings})
 * and started. A run makes a
 * void creative world with a floor of
 * grass only under what it builds, places every block item of every mod, each tried first every way a player could
 * place it: a row of each way that gives a different block if it turns, a 3 x 3 patch if its look depends on its
 * neighbours (pipes, fences, panes, connected textures: corners, T joins, a crossing), else a pair; a block of every
 * fluid (shut in by barriers, so gases don't spread nor liquids flow), every one in the same grid, a block of air
 * between any two; a natural patch of terrain ({@link #buildNature}); multiblocks built whole, each on its own, in a
 * field north of the grid ({@link #tryMultis}). It photographs the same regions in game
 * and on the 3D map, checks each map picture against the blocks recorded (holes, in {@code checks.tsv},
 * the worst in its log), and quits. Everything it makes goes into one folder, {@code wayfarmap/Test} in the game
 * directory (pictures in {@code screenshots}, {@code allblocks-layout.tsv} for what stands where, its log, the camera
 * bench, the 3D map's logs), which is also packed into {@code wayfarmap-test.zip} there, with the settings
 * ({@link TestSettings}). The patch is built only if the settings turn it on, the grid only if they choose
 * blocks. What mods' generation put there is cleared. Nothing
 * grows: random block
 * ticks are off and trees may not grow, so saplings stay saplings. The in-game camera looks along the map's own view
 * (heading, tilt, the same middle and about the same width of world), narrow, so both pictures line up.
 */
public final class AllBlocksTest {

    /** The one folder that holds every result of a run. */
    static File out() {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "wayfarmap/Test");
        dir.mkdirs();
        return dir;
    }

    private volatile Throwable runFailure;
    private boolean settingsKept;
    private HudSweep hud;
    private static volatile File testSave;

    private long startedAt;

    public static boolean NO_GRID;
    static boolean NATURE_ON;
    /** Whether multiblocks are built and photographed ({@link TestSettings#multiOn}). */
    static boolean MULTI_ON;
    /** Whether the game closes when the test is done; else it shows the result ({@link Screen}). */
    static boolean QUIT;

    /** The run's settings as the settings screen saved them: as the game starts, and again for each run. */
    static void readSettings() {
        TestSettings.load(out());
        NO_GRID = !TestSettings.partial();
        NATURE_ON = TestSettings.natureOn();
        MULTI_ON = TestSettings.multiOn();
        QUIT = TestSettings.auto;
    }

    static final int OX = 2000, OZ = 2000, G = 63, ROW = 120;

    /** The run going on, or the last one; a new one for each run. */
    private static AllBlocksTest current;
    /** Set once test mode is turned off from its screen: the game is as usual from then on. */
    private static boolean off;

    public static void register() {
        readSettings();
        start(new AllBlocksTest());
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

    /** Starts a run with the settings as saved: a new one if the last has finished. */
    static void startRun() {
        readSettings();
        if (current == null || current.state != State.MENU) {
            start(new AllBlocksTest());
        }
        current.startRequested = true;
    }

    /** Whether the last run's world is there to go into. */
    static boolean testWorldThere() {
        return AllBlocksSave.canVisit(Minecraft.getMinecraft().mcDataDir);
    }

    /** Whether the player is in the test's world to look round it by hand, after a run. */
    private static boolean visiting;
    private boolean visitIn;

    /**
     * Into the last run's world as it was left, to walk and fly round it and look at the blocks and the map by hand.
     * The world stays as calm as in the run (no random ticks, no time of day, no mobs, nothing ticking on the grid,
     * no explosions) but nothing else is locked: the menus, the mouse and the keys are the game's own. Leaving it
     * comes back to the test's screen.
     */
    static void visit() {
        if (!testWorldThere()) {
            return;
        }
        if (current == null || current.state != State.MENU && current.state != State.FINISHED) {
            start(new AllBlocksTest());
        }
        // The world's handlers as after a build: the grid's ticks and new entities dropped, the weather cleared.
        current.visitDifficulty = Minecraft.getMinecraft().gameSettings.difficulty;
        current.wasVisitBuild = current.buildRequested;
        current.wasVisitBuilt = current.built;
        current.buildRequested = true;
        current.built = true;
        current.visitIn = false;
        visiting = true;
        testSave = new File(Minecraft.getMinecraft().mcDataDir, "saves/" + AllBlocksSave.NAME);
        quietGenerators();
        System.out.println("[wayfarmap allblocks] into the test world to look round it");
        Minecraft.getMinecraft()
            .launchIntegratedServer(AllBlocksSave.NAME, AllBlocksSave.NAME, null);
    }

    private net.minecraft.world.EnumDifficulty visitDifficulty;
    private boolean wasVisitBuild, wasVisitBuilt;

    /** Back from looking round the test world: the blocks tick again, a new run starts as from the menu. */
    private void endVisit() {
        visiting = false;
        testSave = null;
        Minecraft.getMinecraft().gameSettings.difficulty = visitDifficulty;
        restoreRandomTicks();
        buildRequested = wasVisitBuild;
        built = wasVisitBuilt;
        System.out.println("[wayfarmap allblocks] out of the test world");
    }

    /** Return to the usual main menu for this session without changing the launcher or toggle file. */
    static void turnOff() {
        off = true;
        testSave = null;
        if (current != null) {
            FMLCommonHandler.instance()
                .bus()
                .unregister(current);
            MinecraftForge.TERRAIN_GEN_BUS.unregister(current);
            MinecraftForge.EVENT_BUS.unregister(current);
        }
        Minecraft.getMinecraft()
            .displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
    }

    enum State {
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
    private int ticks;
    private int unavailableTicks;
    private Closeable activeBench;

    /** Only continuous absence counts. Building a large grid or moving the camera may take arbitrarily long. */
    boolean waitingForClient(State stage, boolean worldReady, boolean mapReady) throws IOException {
        boolean needsMap = stage == State.OPEN_MAP || stage == State.BENCH || stage == State.MOTION;
        boolean needsWorld = needsMap || stage == State.WAIT_WORLD || stage == State.WAIT_BUILT;
        if ((!needsWorld || worldReady) && (!needsMap || mapReady)) {
            unavailableTicks = 0;
            return false;
        }
        // Allow five minutes to join a modded world. Once joined, use the in-game camera's 45 s allowance.
        int limit = stage == State.WAIT_WORLD ? 6000 : 900;
        if (++unavailableTicks > limit) {
            throw new IOException("Timed out in " + stage + " waiting for " + (worldReady ? "map" : "world or player"));
        }
        return true;
    }

    /** Set by the screen's Start button. */
    private volatile boolean startRequested;
    private volatile boolean buildRequested, built;
    private volatile int maxX = OX, maxZ = OZ;
    private PrintWriter log;
    private final ConcurrentLinkedQueue<Runnable> serverTasks = new ConcurrentLinkedQueue<>();

    /** A region photographed: its middle on the ground, the view's azimuth, tilt, zoom, cut and time of day. */
    static final class Shot {

        final String name;
        final double x, z, yaw, scale;
        double pitch = 30;
        int cut = FreeView.NO_CUT;
        boolean night, diagnostic;

        String gameFile(int number) {
            return String.format("ab-%03d-%s-%s.png", number, diagnostic ? "diagnostic" : "game", name);
        }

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
         * The natural patch's shots and the multiblocks' are of other places: the client needs a while there to
         * get its chunks.
         */
        String area() {
            return name.startsWith("nature-") ? "nature" : name.startsWith("multi-") ? "multi" : "grid";
        }
    }

    private final List<Shot> shots = new ArrayList<>();
    private final List<String> motionShots = new ArrayList<>();
    private int shotIndex = -1, shotFrames, settledFrames, ingameWait;
    private boolean snapPending, nightNow;
    private String lastArea;

    private void log(String s) {
        // Time since the run started, to see where it goes.
        long t = startedAt == 0 ? 0 : (System.currentTimeMillis() - startedAt) / 1000;
        String line = String.format("[%d:%02d] %s", t / 60, t % 60, s);
        System.out.println("[wayfarmap allblocks] " + line);
        if (log != null) {
            log.println(line);
            log.flush();
        }
    }

    // ---------------------------------------------------------------- how far it has got

    /** When the run ended, and its check in all: pictures checked, holes. */
    private long finishedAt;
    private int checkedShots, holesAll;
    /** The window's title before the run, given back after it. */
    private String title;
    /** The settings the run changes, given back after it. */
    /** The map's copying time a tick during a run (ms), and the player's own as it was before. */
    static final int TEST_CAPTURE_MS = 40;
    private int wasCaptureMs = Config.isoCaptureMs;
    private boolean wasRecord3d, wasPlayerModel, wasWholeChunks, wasLogView3d, wasIsometric, wasPause, wasClouds,
        wasBobbing;
    private int wasDisplayMode, wasRenderDistance, wasThirdPerson;
    private boolean wasHidden;
    private float wasFov;
    private net.minecraft.world.EnumDifficulty wasDifficulty;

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
                List<Entry> mc = multiCandidates;
                if (mc != null && multiTried < mc.size()) {
                    return I18n.format("wayfarmap.test.stage.multi.trying", multiTried, mc.size());
                }
                if (placed < all) {
                    return I18n.format("wayfarmap.test.stage.placing", placed, all);
                }
                if (multiBuilt < multis.size()) {
                    return I18n.format("wayfarmap.test.stage.multi.building", multiBuilt, multis.size());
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
            case DONE:
                return hud == null ? I18n.format("wayfarmap.test.stage.done")
                    : I18n.format("wayfarmap.test.stage.map", hud.cycle(), HudSweep.CYCLES);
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
                if (e == null) {
                    return 0;
                }
                // The multiblocks weighed as much as the grid when both are there, all of it when alone.
                double all = Math.max(1, e.size()), grid = !MULTI_ON ? 1 : e.isEmpty() ? 0 : 0.5;
                List<Entry> mc = multiCandidates;
                double tried = mc == null || mc.isEmpty() ? 1 : multiTried / (double) mc.size(),
                    builtM = multis.isEmpty() ? multiTried > 0 && tried >= 1 ? 1 : 0
                        : multiBuilt / (double) multis.size();
                return grid * (0.10 * Math.min(1, probed / all) + 0.15 * Math.min(1, placed / all))
                    + (1 - grid) * (0.10 * tried + 0.15 * builtM);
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
        mc.gameSettings.hideGUI = hud == null;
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
        keepAlive(mc);
    }

    /** Where the player was last sent (feet), to be sent back there after a fall or a death. */
    private double toX = OX, toY = G + 40, toZ = OZ;
    private float toYaw, toPitch = 90;
    private int lastRescue = -100;
    private boolean sentUp;

    /**
     * The player kept in the air over the test: the world's spawn may be in the void (y -1 in some packs), and the
     * player fell while the world was made and built, died in the void (it kills in creative too), and the server sent
     * no chunks to the dead player: every picture was empty. Sent back up when below the floor; brought back to life
     * if dead.
     */
    private void keepAlive(Minecraft mc) {
        if (mc.thePlayer == null || ticks - lastRescue < 20) {
            return;
        }
        if (mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0) {
            lastRescue = ticks;
            log(
                String.format(
                    "player died at %.1f %.1f %.1f: brought back",
                    mc.thePlayer.posX,
                    mc.thePlayer.posY,
                    mc.thePlayer.posZ));
            mc.thePlayer.respawnPlayer();
            mc.displayGuiScreen(null);
            return;
        }
        if (mc.thePlayer.posY < G - 4) {
            lastRescue = ticks;
            log(
                String.format(
                    "player at %.1f %.1f %.1f, below the floor: sent back up",
                    mc.thePlayer.posX,
                    mc.thePlayer.posY,
                    mc.thePlayer.posZ));
            teleport(toX, toY, toZ, toYaw, toPitch);
        }
    }

    private void unlockPlayer(Minecraft mc) {
        if (wasMouse != null) {
            mc.mouseHelper = wasMouse;
            wasMouse = null;
        }
        mc.gameSettings.hideGUI = wasHidden;
        mc.gameSettings.thirdPersonView = wasThirdPerson;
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
        if (isMainMenu(event.gui)) {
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
     * The game's main menu, or a mod's in its place out of a world (Custom Main Menu's: it swaps the game's for its
     * own, before or after this sees it).
     */
    private static boolean isMainMenu(net.minecraft.client.gui.GuiScreen gui) {
        if (gui instanceof net.minecraft.client.gui.GuiMainMenu) {
            return true;
        }
        return gui != null && Minecraft.getMinecraft().theWorld == null
            && gui.getClass()
                .getName()
                .equals("lumien.custommainmenu.gui.GuiCustom");
    }

    /**
     * The test's screen in place of the main menu: what the next run will test, and buttons to start it, set it up
     * ({@link GuiTestSettings}), open the results folder, turn test mode off or close the game; after a run, how it
     * went.
     */
    static final class Screen extends net.minecraft.client.gui.GuiScreen {

        private static final int START = 0, SETUP = 1, FOLDER = 2, OFF = 3, QUIT_GAME = 4, VISIT = 5;
        private String notice, error;

        @Override
        public void initGui() {
            buttonList.clear();
            error = null; // back from the settings, or the run's state changed
            // Rows 22 apart from just above the middle: six buttons fit a 240 high screen (1280x720 at scale 3).
            int x = width / 2 - 100, y = height / 2 - 10, row = 22;
            boolean stopped = new File(out(), "allblocks.log").isFile() && !new File(out(), "DONE").isFile();
            boolean finished = current != null && current.state == State.FINISHED;
            String start = I18n.format(
                finished ? "wayfarmap.test.start.again"
                    : stopped ? "wayfarmap.test.start.go_on" : "wayfarmap.test.start");
            buttonList.add(new net.minecraft.client.gui.GuiButton(START, x, y, start));
            net.minecraft.client.gui.GuiButton visit = new net.minecraft.client.gui.GuiButton(
                VISIT,
                x,
                y + row,
                I18n.format("wayfarmap.test.visit"));
            visit.enabled = canVisit();
            buttonList.add(visit);
            buttonList.add(
                new net.minecraft.client.gui.GuiButton(SETUP, x, y + 2 * row, I18n.format("wayfarmap.test.setup")));
            net.minecraft.client.gui.GuiButton folder = new net.minecraft.client.gui.GuiButton(
                FOLDER,
                x,
                y + 3 * row,
                I18n.format("wayfarmap.test.folder"));
            folder.enabled = new File(out(), "allblocks.log").isFile();
            buttonList.add(folder);
            buttonList.add(
                new net.minecraft.client.gui.GuiButton(OFF, x, y + 4 * row, I18n.format("wayfarmap.test.off.button")));
            buttonList.add(
                new net.minecraft.client.gui.GuiButton(QUIT_GAME, x, y + 5 * row, I18n.format("wayfarmap.test.quit")));
        }

        @Override
        public void updateScreen() {
            // Auto: once a game, as soon as the menu is up (the run then closes the game at the end).
            if (TestSettings.auto && !autoStarted && !TestSettings.nothing()) {
                autoStarted = true;
                startRun();
                for (Object o : buttonList) {
                    if (((net.minecraft.client.gui.GuiButton) o).id == START) {
                        ((net.minecraft.client.gui.GuiButton) o).enabled = false;
                    }
                }
            }
            for (Object o : buttonList) {
                net.minecraft.client.gui.GuiButton b = (net.minecraft.client.gui.GuiButton) o;
                if (b.id == VISIT && !visitClicked) {
                    b.enabled = canVisit();
                }
            }
            // The run's state changes the Start button's name.
            boolean finished = current != null && current.state == State.FINISHED;
            if (finished != wasFinished) {
                wasFinished = finished;
                initGui();
            }
        }

        private boolean wasFinished;

        /**
         * Whether the last run's world can be gone into: none running, its server stopped, and its world there. Asked
         * again every tick: the server writes the world's level.dat as it stops, after this screen is up (a short run
         * is never saved before), and the button stayed off.
         */
        private static boolean canVisit() {
            net.minecraft.server.integrated.IntegratedServer server = Minecraft.getMinecraft()
                .getIntegratedServer();
            return (current == null || current.state == State.MENU || current.state == State.FINISHED)
                && (server == null || !server.isServerRunning())
                && testWorldThere();
        }

        private static boolean autoStarted;
        private boolean visitClicked;

        @Override
        protected void actionPerformed(net.minecraft.client.gui.GuiButton b) {
            switch (b.id) {
                case START:
                    if (TestSettings.nothing()) {
                        error = I18n.format("wayfarmap.test.nothing");
                        return;
                    }
                    startRun();
                    b.enabled = false;
                    break;
                case SETUP:
                    mc.displayGuiScreen(new GuiTestSettings(this));
                    break;
                case VISIT:
                    b.enabled = false;
                    visitClicked = true;
                    visit();
                    break;
                case OFF:
                    turnOff();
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
            int cx = width / 2, y = height / 2 - 90;
            drawCenteredString(fontRendererObj, I18n.format("wayfarmap.test.title"), cx, y, 0xFFFFFF);
            List<String> lines = new ArrayList<>();
            int color;
            if (run != null && run.runFailure != null) {
                color = 0xFF6060;
                lines.add("Test failed: " + run.runFailure.getMessage());
            } else if (finished) {
                color = 0x80FF80;
                lines.add(
                    I18n.format(
                        "wayfarmap.test.finished",
                        new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date(run.finishedAt)),
                        duration(run.finishedAt - run.startedAt)));
                if (run.checkedShots > 0) {
                    lines.add(I18n.format("wayfarmap.test.checked", run.checkedShots, run.holesAll));
                }
                lines.add(I18n.format("wayfarmap.test.results", "wayfarmap/Test"));
                int bw = 240, bx = cx - bw / 2, by = y + 14;
                drawRect(bx - 1, by - 1, bx + bw + 1, by + 7, 0xFF000000);
                drawRect(bx, by, bx + bw, by + 6, 0xFF40C040);
            } else {
                color = 0xFFFFAA;
                if (new File(out(), "allblocks.log").isFile() && !new File(out(), "DONE").isFile()) {
                    lines.add(I18n.format("wayfarmap.test.resume"));
                }
            }
            lines.add("");
            lines.add(I18n.format("wayfarmap.test.will", GuiTestSettings.summary()));
            for (int i = 0; i < lines.size(); i++) {
                drawCenteredString(fontRendererObj, lines.get(i), cx, y + 26 + i * 11, i == 0 ? color : 0xCCCCCC);
            }
            if (error != null) {
                drawCenteredString(fontRendererObj, error, cx, y + 26 + lines.size() * 11 + 4, 0xFF6060);
            }
            if (notice != null) {
                drawCenteredString(fontRendererObj, notice, cx, height - 14, 0xFFFFFF);
            }
            super.drawScreen(mouseX, mouseY, partial);
        }
    }

    private void keepSettings(Minecraft mc) {
        wasRecord3d = Config.record3d;
        wasCaptureMs = Config.isoCaptureMs;
        wasWholeChunks = Config.isoWholeChunks;
        wasLogView3d = Config.logView3d;
        wasPlayerModel = Config.isoPlayerModel;
        wasIsometric = Config.isometric;
        wasDisplayMode = Config.mapDisplayMode;
        wasPause = mc.gameSettings.pauseOnLostFocus;
        wasRenderDistance = mc.gameSettings.renderDistanceChunks;
        wasClouds = mc.gameSettings.clouds;
        wasBobbing = mc.gameSettings.viewBobbing;
        wasFov = mc.gameSettings.fovSetting;
        wasDifficulty = mc.gameSettings.difficulty;
        wasThirdPerson = mc.gameSettings.thirdPersonView;
        wasHidden = mc.gameSettings.hideGUI;
        settingsKept = true;
        // Saved as the player has them, not as the run sets them.
        Config.savingAs = write -> {
            boolean record3d = Config.record3d, whole = Config.isoWholeChunks, model = Config.isoPlayerModel,
                log = Config.logView3d, iso = Config.isometric;
            int captureMs = Config.isoCaptureMs, mode = Config.mapDisplayMode;
            Config.record3d = wasRecord3d;
            Config.isoWholeChunks = wasWholeChunks;
            Config.isoPlayerModel = wasPlayerModel;
            Config.logView3d = wasLogView3d;
            Config.isometric = wasIsometric;
            Config.isoCaptureMs = wasCaptureMs;
            Config.mapDisplayMode = wasDisplayMode;
            try {
                write.run();
            } finally {
                Config.record3d = record3d;
                Config.isoWholeChunks = whole;
                Config.isoPlayerModel = model;
                Config.logView3d = log;
                Config.isometric = iso;
                Config.isoCaptureMs = captureMs;
                Config.mapDisplayMode = mode;
            }
        };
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
    private void restoreSettings(Minecraft mc) {
        testSave = null;
        if (!settingsKept) return;
        settingsKept = false;
        if (hud != null) hud.restore(mc);
        restoreRandomTicks();
        Config.record3d = wasRecord3d;
        Config.isoWholeChunks = wasWholeChunks;
        Config.isoPlayerModel = wasPlayerModel;
        Config.isoCaptureMs = wasCaptureMs;
        TilesEverywhere.off();
        Config.logView3d = wasLogView3d;
        Config.setMapMode(wasIsometric, wasDisplayMode);
        Config.savingAs = null;
        Config.save();
        mc.gameSettings.pauseOnLostFocus = wasPause;
        mc.gameSettings.renderDistanceChunks = wasRenderDistance;
        mc.gameSettings.clouds = wasClouds;
        mc.gameSettings.viewBobbing = wasBobbing;
        mc.gameSettings.fovSetting = wasFov;
        if (wasDifficulty != null) {
            mc.gameSettings.difficulty = wasDifficulty;
        }
        unlockPlayer(mc);
    }

    private void finish(Minecraft mc) {
        finishedAt = System.currentTimeMillis();
        restoreSettings(mc);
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

    void plan() throws IOException {
        if (!NO_GRID) {
            planGrid();
        }
        if (NATURE_ON) {
            shots.addAll(natureShots());
        }
        if (MULTI_ON) {
            planMultis();
        }
        applyTime();
        if (shots.isEmpty()) throw new IOException("No shots planned. Check the multiblock selection and build log.");
        log(
            "planned " + shots.size()
                + " shots ("
                + TestSettings.describe()
                + ", time "
                + TestSettings.time
                + (TestSettings.game ? "" : ", no game shots")
                + ")");
    }

    /**
     * The natural patch's shots: the whole island, then the cave, the ledge, the waterfall, the lake, the snowy top.
     */
    static List<Shot> natureShots() {
        List<Shot> shots = new ArrayList<>();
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
        shots.add(new Shot("nature-region-biomes-yaw225", cx, cz, 225, 12).pitch(65));
        shots.add(
            new Shot("nature-rooms-cut57", cx - 3, ROOM_Z, 45, 16).pitch(65)
                .cut(ROOM_TOP));
        shots.add(
            new Shot("nature-rooms-cut57-night", cx - 3, ROOM_Z, 45, 16).pitch(65)
                .cut(ROOM_TOP)
                .night());
        shots.add(new Shot("nature-overview-night", cx, cz, 45, 5).night());
        shots.add(
            new Shot("nature-cave-cut69-night", NX + 38, NZ + 38, 45, 12).cut(G + 6)
                .night());
        return shots;
    }

    private void planGrid() {
        // Over the grid, spread evenly so that no shot hangs over its edge.
        double ex = gridMaxX + 1, ez = gridMaxZ + 1;
        for (double z : spread(OZ, ez, 120)) {
            for (double x : spread(OX, ex, 120)) {
                shots.add(new Shot(String.format("overview-x%d-z%d", (int) x, (int) z), x, z, 45, 8));
            }
        }
        double close = groupScale();
        if (TestSettings.partial()) {
            // A custom run's few blocks: the whole grid close, 3 x 3 platforms a shot, from two sides.
            for (int g = 0; g * ROWS * ROWS < slot; g++) {
                groupShots("close-g" + (g + 1), g, close);
            }
        }
        for (String mod : TestSettings.partial() ? new String[0] : CLOSE_MODS) {
            List<int[]> spots = modSpots.get(mod);
            if (spots == null || spots.isEmpty()) {
                log("no blocks of " + mod);
                continue;
            }
            int n = mod.equals("gregtech") || mod.equals("chisel") ? Math.min(3, (spots.size() + 299) / 300) : 1;
            for (int i = 0; i < n; i++) {
                int[] p = spots.get(Math.min(spots.size() - 1, i * 300 + 5));
                String name = mod.replaceAll("[^A-Za-z0-9~]", "_") + "-" + (i + 1);
                groupShots("close-" + name, (p[0] - OX) / (PITCH * ROWS), close);
            }
        }
        double cx = (OX + maxX) / 2.0, cz = (OZ + maxZ) / 2.0;
        shots.add(new Shot("far-scale2", cx, cz, 45, 2));
        shots.add(new Shot("far-scale1", cx, cz, 45, 1));
        shots.add(new Shot("far-scale0.5", cx, cz, 45, 0.5));
        shots.add(new Shot("far-scale0.25", cx, cz, 45, 0.25));
        log("planned grid shots over " + OX + ".." + gridMaxX + " x " + OZ + ".." + gridMaxZ);
    }

    /**
     * Shots of 3 x 3 platforms (three columns of the grid from the g-th on), from two sides, centred on those of
     * them that were placed.
     */
    private void groupShots(String name, int g, double scale) {
        int first = g * ROWS * ROWS, count = Math.min(ROWS * ROWS, slot - first);
        if (count <= 0) {
            return;
        }
        int columns = (count + ROWS - 1) / ROWS, rows = Math.min(ROWS, count);
        double x = slotX(first) + (PITCH * columns - 1) / 2.0, z = OZ + (PITCH * rows - 1) / 2.0;
        shots.add(new Shot(name + "-yaw45", x, z, 45, scale));
        shots.add(new Shot(name + "-yaw225", x, z, 225, scale));
    }

    /**
     * The scale at which 3 x 3 platforms (11 x 11 blocks, blocks up to two high on bedrock) fill the screen, a little
     * room round them: looking down at 30 degrees from a corner, 15.6 blocks across and 10.5 from top to bottom.
     */
    private static double groupScale() {
        Minecraft mc = Minecraft.getMinecraft();
        int factor = ScaledScreen.factor(mc);
        double w = mc.displayWidth / (double) factor, h = mc.displayHeight / (double) factor;
        return Math.min(w / 18.5, h / 12.5);
    }

    /** The middles of the fewest equal parts of a to b, none longer than step. */
    private static double[] spread(double a, double b, double step) {
        int n = Math.max(1, (int) Math.ceil((b - a) / step));
        double[] m = new double[n];
        for (int i = 0; i < n; i++) {
            m[i] = a + (i + 0.5) * (b - a) / n;
        }
        return m;
    }

    /**
     * The time of day the settings ask for: by day only, the shots by night left out; by night only, every shot taken
     * by night (named so) in place of the day's, those that were by night anyway left out; or both, as planned.
     */
    private void applyTime() {
        if (TestSettings.time == TestSettings.Time.BOTH) {
            return;
        }
        List<Shot> planned = new ArrayList<>(shots);
        shots.clear();
        for (Shot s : planned) {
            if (s.night) {
                continue;
            }
            if (TestSettings.time == TestSettings.Time.NIGHT) {
                shots.add(
                    new Shot(s.name + "-night", s.x, s.z, s.yaw, s.scale).pitch(s.pitch)
                        .cut(s.cut)
                        .night());
            } else {
                shots.add(s);
            }
        }
    }

    /** The time the test world is left at between shots: night if the settings ask for night only. */
    private static boolean baseNight() {
        return TestSettings.time == TestSettings.Time.NIGHT;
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

    /** Null when the intended camera, time, chunks and renderer are all ready, or what is still missing. */
    private String waitingForGame(Minecraft mc) {
        if (mc.theWorld == null || mc.thePlayer == null) return "world or player";
        if (mc.thePlayer.getDistanceSq(eye[0], eye[1], eye[2]) >= 4) return "camera";
        Shot s = shots.get(shotIndex);
        if (clientIsNight(mc) != s.night) return "time of day";
        if (!chunksThere(mc, (int) Math.floor(s.x) >> 4, (int) Math.floor(s.z) >> 4)) return "target chunks";
        if (!chunksThere(mc, (int) Math.floor(eye[0]) >> 4, (int) Math.floor(eye[2]) >> 4)) return "camera chunks";
        if (drawnCheckFailed) return "renderer probe unavailable";
        try {
            if (drawnCheck == null) drawnCheck = drawnCheck();
            return drawnCheck.getAsBoolean() ? null : "renderer busy";
        } catch (Throwable t) {
            drawnCheckFailed = true;
            log("can't tell when the world is drawn: " + t);
            return "renderer probe unavailable";
        }
    }

    private static boolean chunksThere(Minecraft mc, int cx, int cz) {
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                if (mc.theWorld.getChunkProvider()
                    .provideChunk(cx + dx, cz + dz) instanceof net.minecraft.world.chunk.EmptyChunk) {
                    return false;
                }
            }
        }
        return true;
    }

    private java.util.function.BooleanSupplier drawnCheck;
    private boolean drawnCheckFailed;

    /** How to tell the game has no chunk left to build: Angelica's way if it is there, else the game's own. */
    private static java.util.function.BooleanSupplier drawnCheck() throws Exception {
        Class<?> celeritas;
        try {
            celeritas = Class.forName("com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer");
        } catch (ClassNotFoundException e) {
            celeritas = null;
        }
        if (celeritas != null) {
            Method instance = celeritas.getMethod("getInstanceOrNull");
            Class<?> managerClass = Class.forName("org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager");
            Method manager = celeritas.getMethod("getRenderSectionManager");
            Method needsUpdate = managerClass.getMethod("needsUpdate");
            Method builder = managerClass.getMethod("getBuilder");
            Field requesting = managerClass.getDeclaredField("sectionsRequestingUpdate");
            requesting.setAccessible(true);
            Class<?> builderClass = Class
                .forName("org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkBuilder");
            Method scheduled = builderClass.getMethod("getScheduledJobCount");
            Method busy = builderClass.getMethod("getBusyThreadCount");
            return () -> {
                try {
                    Object r = instance.invoke(null);
                    if (r == null) {
                        return false;
                    }
                    Object m = manager.invoke(r);
                    Object b = builder.invoke(m);
                    return !(Boolean) needsUpdate.invoke(m) && ((java.util.Collection<?>) requesting.get(m)).isEmpty()
                        && (Integer) scheduled.invoke(b) == 0
                        && (Integer) busy.invoke(b) == 0;
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e);
                }
            };
        }
        Field toUpdate = ReflectionHelper
            .findField(net.minecraft.client.renderer.RenderGlobal.class, "worldRenderersToUpdate", "field_72767_j");
        return () -> {
            try {
                return ((java.util.List<?>) toUpdate.get(Minecraft.getMinecraft().renderGlobal)).isEmpty();
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        };
    }

    /**
     * No entity but players in the grid's part of the server world, spawned or loaded with a chunk: placed blocks made
     * some (seats, holograms, items), and one, added while the server was telling the player of a chunk's entities,
     * crashed it (a ConcurrentModificationException in EntityTracker). Nor are they wanted in the pictures.
     */
    @SubscribeEvent
    public void entityJoin(net.minecraftforge.event.entity.EntityJoinWorldEvent event) {
        if (buildRequested && isTestWorld(event.world)
            && event.world.provider.dimensionId == 0
            && !(event.entity instanceof net.minecraft.entity.player.EntityPlayer)
            && frozen(event.entity.posX, event.entity.posZ)) {
            event.setCanceled(true);
        }
    }

    // ---------------------------------------------------------------- the test world: nothing changes by itself

    /**
     * Mods' world generation, made to skip the test world: Natura's clouds (white blocks high over the grid, on the
     * map), and whatever else mods put in a void world. Every other world is generated as before. FML's sorted list of
     * generators is swapped for one of wrappers; FML makes it again from its registry when a generator is registered.
     */
    @SuppressWarnings("unchecked")
    static void quietGenerators() {
        try {
            Class<?> reg = cpw.mods.fml.common.registry.GameRegistry.class;
            Field list = reg.getDeclaredField("sortedGeneratorList");
            list.setAccessible(true);
            if (list.get(null) == null) {
                java.lang.reflect.Method compute = reg.getDeclaredMethod("computeSortedGeneratorList");
                compute.setAccessible(true);
                compute.invoke(null);
            }
            List<cpw.mods.fml.common.IWorldGenerator> was = (List<cpw.mods.fml.common.IWorldGenerator>) list.get(null);
            List<cpw.mods.fml.common.IWorldGenerator> quiet = new ArrayList<>();
            for (cpw.mods.fml.common.IWorldGenerator g : was) {
                quiet.add(g instanceof Quiet ? g : new Quiet(g));
            }
            list.set(null, quiet);
            System.out.println(
                "[wayfarmap allblocks] mods' world generation off in the test world: " + quiet.size() + " generators");
        } catch (Throwable t) {
            System.out.println("[wayfarmap allblocks] mods' world generation could not be turned off: " + t);
        }
    }

    private static final class Quiet implements cpw.mods.fml.common.IWorldGenerator {

        private final cpw.mods.fml.common.IWorldGenerator g;

        Quiet(cpw.mods.fml.common.IWorldGenerator g) {
            this.g = g;
        }

        @Override
        public void generate(java.util.Random random, int cx, int cz, net.minecraft.world.World world,
            net.minecraft.world.chunk.IChunkProvider generator, net.minecraft.world.chunk.IChunkProvider provider) {
            if (!isTestWorld(world)) {
                g.generate(random, cx, cz, world, generator, provider);
            }
        }
    }

    /** The test's world, on the server. */
    private static boolean isTestWorld(net.minecraft.world.World w) {
        File expected = testSave;
        return expected != null && w != null
            && !w.isRemote
            && w.getSaveHandler() != null
            && AllBlocksSave.sameSave(
                expected,
                w.getSaveHandler()
                    .getWorldDirectory());
    }

    /**
     * Nothing in the test world changes by itself, from when it loads: no day and night (always noon, but for the
     * shots by night the test sets), no random block ticks (nothing grows, spreads, melts or decays), no fire
     * spreading, no mobs (peaceful, none spawned) and none that change blocks, no weather. It is made with no
     * structures (no villages, dungeons and the like), and explosions break nothing ({@link #explosion}).
     */
    private static void calm(net.minecraft.world.World w) {
        net.minecraft.world.GameRules rules = w.getGameRules();
        rules.setOrCreateGameRule("doDaylightCycle", "false");
        rules.setOrCreateGameRule("doMobSpawning", "false");
        rules.setOrCreateGameRule("mobGriefing", "false");
        rules.setOrCreateGameRule("doFireTick", "false");
        if (w.provider.dimensionId == 0) {
            w.setWorldTime(baseNight() ? 18000 : 6000);
        }
        clearWeather(w);
        MinecraftServer server = MinecraftServer.getServer();
        if (server != null && server.func_147135_j() != net.minecraft.world.EnumDifficulty.PEACEFUL) {
            server.func_147139_a(net.minecraft.world.EnumDifficulty.PEACEFUL);
        }
        // The single player game sets the server's difficulty from the game's own.
        Minecraft.getMinecraft().gameSettings.difficulty = net.minecraft.world.EnumDifficulty.PEACEFUL;
        if (STOPPED.isEmpty()) {
            stopRandomTicks();
        }
        System.out.println(
            "[wayfarmap allblocks] test world " + w.provider.dimensionId
                + " calmed: difficulty "
                + (server == null ? "?" : server.func_147135_j())
                + ", rules "
                + rules.writeGameRulesToNBT());
    }

    private static void clearWeather(net.minecraft.world.World w) {
        net.minecraft.world.storage.WorldInfo info = w.getWorldInfo();
        if (info.isRaining() || info.isThundering() || info.getRainTime() < 1000) {
            info.setRaining(false);
            info.setThundering(false);
            info.setRainTime(Integer.MAX_VALUE / 2);
            info.setThunderTime(Integer.MAX_VALUE / 2);
        }
    }

    @SubscribeEvent
    public void worldLoad(net.minecraftforge.event.world.WorldEvent.Load event) {
        if (isTestWorld(event.world)) {
            calm(event.world);
        }
    }

    /** No explosion in the test world: TNT, creepers, machines that blow up break nothing. */
    @SubscribeEvent
    public void explosion(net.minecraftforge.event.world.ExplosionEvent.Start event) {
        if (isTestWorld(event.world)) {
            event.setCanceled(true);
        }
    }

    /** Should one go off all the same (a mod's own explosion): it takes no block and hurts nobody. */
    @SubscribeEvent
    public void detonate(net.minecraftforge.event.world.ExplosionEvent.Detonate event) {
        if (isTestWorld(event.world)) {
            event.getAffectedBlocks()
                .clear();
            event.getAffectedEntities()
                .clear();
        }
    }

    /** Saplings stay saplings (those of mods that ask Forge first too). */
    @SubscribeEvent
    public void saplingGrow(SaplingGrowTreeEvent event) {
        if (isTestWorld(event.world)) event.setResult(Event.Result.DENY);
    }

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        ticks++;
        if (visiting) {
            if (mc.theWorld != null) {
                visitIn = true;
            } else if (visitIn) {
                endVisit();
            }
            return;
        }
        showInTitle();
        lockPlayer(mc);
        if (inWorld(mc) && mc.gameSettings.renderDistanceChunks != 16) {
            // Something reads the options file again once the world is in: the server would send chunks only that
            // far round the camera, about 100 blocks from what it photographs, and the pictures hold nothing.
            log("render distance " + mc.gameSettings.renderDistanceChunks + " set back to 16");
            mc.gameSettings.renderDistanceChunks = 16;
        }
        try {
            if (runFailure != null && state != State.MENU && state != State.FINISHED) {
                endRun(mc);
                return;
            }
            boolean worldReady = mc.theWorld != null && mc.thePlayer != null;
            if (waitingForClient(state, worldReady, mc.currentScreen instanceof GuiWorldMap)) {
                return;
            }
            switch (state) {
                case MENU:
                    if (startRequested && mc.theWorld == null) {
                        // Reserve the test save before changing settings or removing the previous results.
                        startRequested = false;
                        AllBlocksSave.prepare(mc.mcDataDir);
                        TestReport.prepare(out());
                        testSave = new File(mc.mcDataDir, "saves/" + AllBlocksSave.NAME);
                        startedAt = System.currentTimeMillis();
                        log = new PrintWriter(new FileWriter(new File(out(), "allblocks.log"), true));
                        keepSettings(mc);
                        Config.record3d = true;
                        Config.isoWholeChunks = true;
                        // The player stands where the last shot in game was taken from: in the map's shots, over
                        // the blocks.
                        Config.isoPlayerModel = false;
                        TilesEverywhere.on();
                        // The map's copying of chunks gets more of each tick: nothing else to keep smooth meanwhile.
                        Config.isoCaptureMs = Math.max(wasCaptureMs, TEST_CAPTURE_MS);
                        Config.logView3d = true;
                        Config.setMapMode(true, Config.DISPLAY_BLOCKS);
                        mc.gameSettings.pauseOnLostFocus = false;
                        mc.gameSettings.renderDistanceChunks = 16;
                        mc.gameSettings.clouds = false;
                        // Creative, no structures (villages, dungeons, strongholds), not hardcore.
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
                        quietGenerators();
                        sentUp = false;
                        mc.launchIntegratedServer(AllBlocksSave.NAME, AllBlocksSave.NAME, ws);
                        state = State.WAIT_WORLD;
                        ticks = 0;
                    }
                    break;
                case WAIT_WORLD:
                    if (mc.thePlayer != null && !sentUp) {
                        // At once, flying: the spawn may be over the void, and the world takes seconds to build.
                        sentUp = true;
                        log(
                            String.format(
                                "joined at %.1f %.1f %.1f",
                                mc.thePlayer.posX,
                                mc.thePlayer.posY,
                                mc.thePlayer.posZ));
                        teleport(NO_GRID ? NX + NATURE / 2.0 : OX, G + 40, NO_GRID ? NZ + NATURE / 2.0 : OZ, 0, 90);
                    }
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
                        builtAt = System.currentTimeMillis();
                        if (NO_GRID && !multis.isEmpty()) {
                            teleport((mfMinX + mfMaxX) / 2.0, G + 40, (mfMinZ + mfMaxZ) / 2.0, 0, 90);
                        } else if (NO_GRID) {
                            settlingNature = NATURE_ON;
                            teleport(NX + NATURE / 2.0, G + 40, NZ + NATURE / 2.0, 0, 90);
                        } else {
                            // A grid wider than the client keeps around the player: gone along in parts, each
                            // waited for till the map has it, or the far ends were drawn from old copies.
                            settleStops = spread(OX, maxX + 1, SETTLE_PART);
                            settleStop = 0;
                            teleportToStop();
                        }
                        state = State.SETTLE;
                        ticks = 0;
                    }
                    break;
                case SETTLE:
                    if (mc.currentScreen != null) {
                        mc.displayGuiScreen(null);
                    }
                    // Until the client has every chunk of what was built and the map has recorded them all, for 5
                    // ticks in a row; the old fixed wait only if that can't be seen.
                    settleReady = mc.theWorld != null && builtRecorded(mc) ? settleReady + 1 : 0;
                    boolean settled = ticks >= 20 && settleReady >= 5;
                    if (!NO_GRID && settleStops.length > 1
                        && settleStop < settleStops.length - 1
                        && (settled || ticks > 600)) {
                        // A part of a wide grid: on to the next.
                        log(
                            (settled ? "settled part " : "settle: part not all recorded, ") + (settleStop + 1)
                                + " of "
                                + settleStops.length
                                + " (x "
                                + stopFrom()
                                + ".."
                                + stopTo()
                                + ") after "
                                + ticks
                                + " ticks");
                        settleStop++;
                        settleReady = 0;
                        ticks = 0;
                        teleportToStop();
                        break;
                    }
                    if (settled || ticks > (NO_GRID ? 300 : 600)) {
                        log(
                            settled ? "settled: every chunk recorded after " + ticks + " ticks"
                                : "settle: not all recorded, went on after " + ticks + " ticks");
                        settleReady = 0;
                        if (NATURE_ON && !settlingNature) {
                            // The island lies beyond the grid's view distance. Load and record it separately.
                            settlingNature = true;
                            ticks = 0;
                            teleport(NX + NATURE / 2.0, G + 40, NZ + NATURE / 2.0, 0, 90);
                            break;
                        }
                        if (settlingNature) checkNature(mc.theWorld);
                        plan();
                        TestReport.bindPlan(out(), mc.displayWidth, mc.displayHeight, ScaledScreen.factor(mc), shots);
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
                    if (mc.thePlayer == null || mc.theWorld == null) {
                        if (++ingameStuck > 900) throw new IOException("Test world or player unavailable");
                        break;
                    }
                    if (mc.thePlayer.getDistanceSq(eye[0], eye[1], eye[2]) < 4) {
                        ingameWait++;
                    } else {
                        ingameStuck++;
                    }
                    // Taken as soon as the world is seen drawn, frame by frame (frameEnd); these fixed waits only if
                    // that can't be told.
                    if (!snapPending && (ingameWait > ingameNeed || ingameStuck > 900)) {
                        Shot late = shots.get(shotIndex);
                        late.diagnostic = true;
                        String reason = waitingForGame(mc);
                        log(
                            "ingame " + late.name
                                + ": not seen drawn, diagnostic only after "
                                + (ingameWait + ingameStuck)
                                + " ticks, waiting for "
                                + (reason == null ? "15 consecutive ready frames" : reason));
                        mc.gameSettings.hideGUI = true;
                        snapPending = true; // taken at the end of the next frame
                    }
                    break;
                case OPEN_MAP:
                    if (ticks > 80 && mc.currentScreen instanceof GuiWorldMap) {
                        shotIndex = -1;
                        state = State.SHOTS;
                        nextMapShot((GuiWorldMap) mc.currentScreen);
                    }
                    break;
                case SHOTS:
                    if (!(mc.currentScreen instanceof GuiWorldMap)) {
                        log("map closed unexpectedly: " + mc.currentScreen);
                        mc.displayGuiScreen(new GuiWorldMap());
                    }
                    break;
                case BENCH:
                    if (field("bench").get(mc.currentScreen) == null) {
                        closeBench();
                        log("bench finished");
                        motionFrame = 0;
                        state = State.MOTION;
                    }
                    break;
                case DONE:
                    if (ticks <= 20) break;
                    if (!TestSettings.sweep) {
                        endRun(mc);
                        break;
                    }
                    if (hud == null) {
                        // A game shot may have left the player well outside the test area.
                        double x = NATURE_ON ? NX + NATURE / 2.0
                            : NO_GRID ? (mfMinX + mfMaxX) / 2.0 : (OX + gridMaxX) / 2.0;
                        double z = NATURE_ON ? NZ + NATURE / 2.0
                            : NO_GRID ? (mfMinZ + mfMaxZ) / 2.0 : (OZ + gridMaxZ) / 2.0;
                        hud = new HudSweep(mc, x, z);
                        teleport(x, G + 40, z, 0, 65);
                        log("Starting HUD and 2D map sweep");
                    }
                    if (hud.tick(mc)) {
                        log(hud.summary());
                        endRun(mc);
                    }
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            log("error: " + t);
            runFailure = t;
            if (state != State.FINISHED) endRun(mc);
        }
    }

    /** Report an unsuccessful run without publishing DONE or leaving test settings active. */
    private void endRun(Minecraft mc) {
        state = State.FINISHED;
        try {
            log(runFailure == null ? "Collecting results" : "Test failed: " + runFailure);
            if (log != null) log.close();
            if (runFailure != null && layout != null) layout.close();
            closeBench();
            if (log != null && log.checkError()) throw new IOException("Cannot close allblocks.log");
            if (runFailure == null) {
                collect(mc);
                System.out.println("[wayfarmap allblocks] DONE");
            } else {
                ShotSaver.flush();
            }
        } catch (IOException | RuntimeException e) {
            runFailure = e;
            e.printStackTrace();
        } finally {
            if (QUIT) {
                restoreSettings(mc);
                mc.shutdown();
            } else {
                finish(mc);
            }
        }
    }

    private int ingameNeed = 20, ingameStuck, ingameReady, ingameFrames, settleReady;
    private boolean settlingNature;

    /**
     * Whether the map has recorded every chunk of what was built: the grid, the patch.
     */
    private boolean builtRecorded(Minecraft mc) {
        WayFarMap.client.map.iso.IsoMap map = WayFarMap.client.map.iso.IsoMap.INSTANCE;
        if (!NO_GRID && !settlingNature) {
            // The player is over the grid from the start: the map copied its chunks empty before the build. Every
            // chunk of the grid has platforms: the client has them all, and the copies are from after the build.
            // Of a wide grid, the part the player is over now (the client has no other).
            int fromX = stopFrom(), toX = stopTo();
            for (int cx = fromX >> 4; cx <= toX >> 4; cx++) {
                for (int cz = OZ >> 4; cz <= maxZ >> 4; cz++) {
                    net.minecraft.world.chunk.storage.ExtendedBlockStorage floor = mc.theWorld
                        .getChunkFromChunkCoords(cx, cz)
                        .getBlockStorageArray()[G >> 4];
                    if (floor == null || floor.isEmpty()) {
                        return false;
                    }
                }
            }
            map.copyAgain(mc.theWorld, (fromX >> 4) - 1, (OZ >> 4) - 1, (toX >> 4) + 1, (maxZ >> 4) + 1, builtAt);
            if (!map.recorded(mc.theWorld, (fromX >> 4) - 1, (OZ >> 4) - 1, (toX >> 4) + 1, (maxZ >> 4) + 1, builtAt)) {
                return false;
            }
            if (settleStop < settleStops.length - 1) {
                // Not the last part: the multiblocks and the natural patch are waited for at the end.
                return true;
            }
        }
        if (settlingNature) {
            map.copyAgain(
                mc.theWorld,
                (NX >> 4) - 1,
                (NZ >> 4) - 1,
                ((NX + NATURE - 1) >> 4) + 1,
                ((NZ + NATURE - 1) >> 4) + 1,
                builtAt);
        }
        if (!settlingNature && !multis.isEmpty()
            && !map.recorded(mc.theWorld, (mfMinX >> 4) - 1, (mfMinZ >> 4) - 1, (mfMaxX >> 4) + 1, (mfMaxZ >> 4) + 1)) {
            return false;
        }
        return !settlingNature || map.recorded(
            mc.theWorld,
            (NX >> 4) - 1,
            (NZ >> 4) - 1,
            ((NX + NATURE - 1) >> 4) + 1,
            ((NZ + NATURE - 1) >> 4) + 1,
            builtAt);
    }

    /**
     * The widest part of the grid waited for from one place, in blocks: the client keeps 16 chunks (256 blocks) round
     * the player, and the part reaches half this to each side, well within.
     */
    private static final double SETTLE_PART = 192;
    /** The middles (x) of the parts of the grid the settling goes along, and which one it is at. */
    private double[] settleStops = new double[0];
    private int settleStop;

    /** Where the part of the grid being settled starts and ends (x, in blocks; the whole grid if not in parts). */
    private int stopFrom() {
        if (settleStops.length <= 1) {
            return OX;
        }
        double half = (maxX + 1 - OX) / (2.0 * settleStops.length);
        return Math.max(OX, (int) Math.floor(settleStops[settleStop] - half));
    }

    private int stopTo() {
        if (settleStops.length <= 1) {
            return maxX;
        }
        double half = (maxX + 1 - OX) / (2.0 * settleStops.length);
        return Math.min(maxX, (int) Math.ceil(settleStops[settleStop] + half) - 1);
    }

    /** The player over the middle of the part of the grid being settled, looking down. */
    private void teleportToStop() {
        double x = settleStops.length <= 1 ? (OX + maxX) / 2.0 : settleStops[settleStop];
        teleport(x, G + 40, (OZ + maxZ) / 2.0, 0, 90);
    }

    /** When the client saw the build done: copies of the map from before are of the empty place. */
    private long builtAt;

    /** Where the in-game camera of the shot stands (the player's feet). */
    private final double[] eye = new double[3];

    /** Whether a picture was taken by an earlier run that stopped: the next run goes on from where it stopped. */
    private boolean done(String kind, Shot s) {
        File f = new File(
            new File(out(), "screenshots"),
            String.format("ab-%03d-%s-%s.png", shotIndex + 1, kind, s.name));
        return TestReport.completeShot(f);
    }

    /**
     * The in-game camera lined up with the map's: looking along the map's rays (heading {@code 180 - azimuth}, pitch
     * the map's tilt) at the point the map has in its middle, from 56 blocks, with the field of view that makes the
     * screen's height hold as much world as the map's does: near enough that tile entities are drawn.
     */
    private void nextIngame(Minecraft mc) {
        if (!TestSettings.game) {
            shotIndex = shots.size();
        } else {
            // Resume iteratively even when thousands of pictures are already complete.
            while (++shotIndex < shots.size()) {
                Shot next = shots.get(shotIndex);
                if (next.scale >= 4 && next.cut == FreeView.NO_CUT
                    && (!next.area()
                        .equals("grid") || !done("game", next)))
                    break;
            }
        }
        ingameWait = 0;
        if (shotIndex >= shots.size()) {
            mc.gameSettings.hideGUI = false;
            mc.gameSettings.fovSetting = 70;
            setNight(baseNight());
            mc.displayGuiScreen(new GuiWorldMap());
            state = State.OPEN_MAP;
            ticks = 0;
            return;
        }
        Shot s = shots.get(shotIndex);
        boolean timeChanges = s.night != nightNow;
        setNight(s.night);
        // Three waits: going to another place (the grid, the natural patch), the client has to get and draw
        // all its chunks, 15 s; in the same place but farther than FAR_MOVE (along the grid, say), some chunks come
        // into
        // view to be drawn, 8 s; close by every chunk is drawn already, 2 s for the move and the new view. A new time
        // of day reaches the client within a second: 2 s more.
        boolean newArea = !s.area()
            .equals(lastArea);
        ingameStuck = 0;
        ingameReady = 0;
        ingameFrames = 0;
        lastArea = s.area();
        mc.gameSettings.viewBobbing = false;
        // World blocks the map's screen holds from top to bottom, across the view (the map is a true orthographic
        // view).
        double high = mc.displayHeight / (double) ScaledScreen.factor(mc) / s.scale;
        // Close shots from 56 blocks: the game draws tile entities (chests, most machines' models) only within 64 of
        // the camera, and from the 110 it was a row of chests came out as bare ground. Wider ones from farther, so the
        // nearer side is not much bigger than the farther (the map's view has no perspective), but no more than 110:
        // from 270 the camera was in the clouds.
        double d = s.scale >= 16 ? 56 : Math.min(110, Math.max(56, 2 * high));
        double fov = Math.toDegrees(2 * Math.atan(high / 2 / d));
        // Flying widens the view by a tenth.
        mc.gameSettings.fovSetting = (float) (fov / 1.1);
        double a = Math.toRadians(s.yaw), e = Math.toRadians(s.pitch);
        double eyeX = s.x + Math.sin(a) * Math.cos(e) * d, eyeZ = s.z + Math.cos(a) * Math.cos(e) * d;
        double eyeY = IsoProjection.REFERENCE_Y + Math.sin(e) * d;
        // Two views of the very same blocks from opposite sides move the camera almost 100 blocks.
        boolean farMove = Math.hypot(eyeX - eye[0], eyeZ - eye[2]) > FAR_MOVE;
        ingameNeed = (newArea ? 300 : farMove ? 160 : 40) + (timeChanges && !newArea ? 40 : 0);
        log(String.format("ingame %s: fov %.1f, %.1f blocks away", s.name, fov, d));
        eye[0] = eyeX;
        eye[1] = eyeY - 1.62;
        eye[2] = eyeZ;
        teleport(eyeX, eyeY - 1.62, eyeZ, (float) (180 - s.yaw), (float) s.pitch);
    }

    /** Called via serverTasks before the next teleport. Never load a remote chunk just for diagnostics. */
    private static String serverPlayers() {
        StringBuilder b = new StringBuilder();
        WorldServer w = MinecraftServer.getServer()
            .worldServerForDimension(0);
        if (!NO_GRID && w != null) {
            b.append("; grid origin on server: ")
                .append(
                    w.theChunkProviderServer.chunkExists(OX >> 4, OZ >> 4)
                        ? Block.blockRegistry.getNameForObject(w.getBlock(OX, G + 1, OZ))
                        : "unloaded");
        }
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            b.append(
                String.format(
                    "; server player in dim %d at %.1f %.1f %.1f, watching the grid %s, in the world's entities %s,"
                        + " added to chunk %s, chunks to send %d, own chunk loaded %s",
                    p.dimension,
                    p.posX,
                    p.posY,
                    p.posZ,
                    w != null && w.getPlayerManager()
                        .isPlayerWatchingChunk(p, OX >> 4, OZ >> 4),
                    w != null && w.loadedEntityList.contains(p),
                    p.addedToChunk,
                    p.loadedChunks.size(),
                    w != null && w.theChunkProviderServer
                        .chunkExists((int) Math.floor(p.posX) >> 4, (int) Math.floor(p.posZ) >> 4)));
        }
        return b.toString();
    }

    private void teleport(double x, double y, double z, float yaw, float pitch) {
        toX = x;
        toY = y;
        toZ = z;
        toYaw = yaw;
        toPitch = pitch;
        serverTasks.add(() -> {
            for (Object o : MinecraftServer.getServer()
                .getConfigurationManager().playerEntityList) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                p.capabilities.isFlying = true;
                p.capabilities.disableDamage = true;
                p.sendPlayerAbilities();
                p.playerNetServerHandler.setPlayerLocation(x, y, z, yaw, pitch);
                // Into the chunk it is sent to at once: else it stays in the chunk it left until its next update,
                // and that chunk, let go as the player left it, unloaded it with it (out of the world: no more
                // chunks sent to it, every picture empty).
                WorldServer w = p.getServerForPlayer();
                w.theChunkProviderServer.loadChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
                w.updateEntityWithOptionalForce(p, false);
            }
        });
    }

    /**
     * A player the world let go of (unloaded with a chunk) put back: in no list of the world's entities it is never
     * updated, and the server sends no chunks to it.
     */
    private void keepPlayersInWorld() {
        for (Object o : MinecraftServer.getServer()
            .getConfigurationManager().playerEntityList) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            WorldServer w = p.getServerForPlayer();
            if (p.isDead || w.loadedEntityList.contains(p)) {
                continue;
            }
            int cx = (int) Math.floor(p.posX) >> 4, cz = (int) Math.floor(p.posZ) >> 4;
            w.theChunkProviderServer.loadChunk(cx, cz);
            if (p.addedToChunk && w.theChunkProviderServer.chunkExists(p.chunkCoordX, p.chunkCoordZ)) {
                w.getChunkFromChunkCoords(p.chunkCoordX, p.chunkCoordZ)
                    .removeEntity(p);
            }
            w.getChunkFromChunkCoords(cx, cz)
                .addEntity(p);
            w.loadedEntityList.add(p);
            if (!w.playerEntities.contains(p)) {
                w.playerEntities.add(p);
            }
            log(String.format("player was out of the world at %.1f %.1f %.1f: put back", p.posX, p.posY, p.posZ));
        }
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
        if (unavailableTicks > 0) return;
        try {
            if (state == State.DONE && hud != null) {
                hud.frame(mc);
                return;
            }
            if (state == State.INGAME && snapPending && mc.currentScreen == null) {
                Shot s = shots.get(shotIndex);
                if (!s.diagnostic && waitingForGame(mc) != null) {
                    snapPending = false;
                    ingameReady = 0;
                    return;
                }
                log(
                    String.format(
                        (s.diagnostic ? "diagnostic " : "game ")
                            + "%s: player at %.1f %.1f %.1f, yaw %.0f pitch %.0f, eye wanted %.1f %.1f %.1f; client %s",
                        s.name,
                        mc.thePlayer.posX,
                        mc.thePlayer.posY,
                        mc.thePlayer.posZ,
                        mc.thePlayer.rotationYaw,
                        mc.thePlayer.rotationPitch,
                        eye[0],
                        eye[1],
                        eye[2],
                        mc.theWorld.getProviderName())
                        + (NO_GRID ? ""
                            : "; grid origin on client: "
                                + Block.blockRegistry.getNameForObject(mc.theWorld.getBlock(OX, G + 1, OZ))
                                + " te "
                                + mc.theWorld.getTileEntity(OX, G + 1, OZ)
                                + ", client chunk "
                                + (mc.theWorld.getChunkFromBlockCoords(OX, OZ)
                                    .isEmpty() ? "empty" : "there")));
                serverTasks.add(() -> log("server for " + s.name + serverPlayers()));
                ShotSaver
                    .save(out(), s.gameFile(shotIndex + 1), mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
                snapPending = false;
                nextIngame(mc);
                return;
            }
            if (state == State.INGAME && !snapPending
                && mc.currentScreen == null
                && mc.thePlayer != null
                && shotIndex >= 0
                && shotIndex < shots.size()
                && mc.thePlayer.getDistanceSq(eye[0], eye[1], eye[2]) < 4) {
                // Counted in frames, not ticks: once the client is where the shot is taken from, every chunk round
                // it there and drawn and the time of day right for 15 frames in a row (after 10 there at least).
                ingameFrames++;
                ingameReady = waitingForGame(mc) == null ? ingameReady + 1 : 0;
                if (ingameFrames >= 10 && ingameReady >= 15) {
                    mc.gameSettings.hideGUI = true;
                    snapPending = true; // taken at the end of the next frame
                }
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
            // Recheck the actual frame being captured. New geometry can arrive after the depth check.
            shotFrames++;
            boolean timeRight = clientIsNight(mc) == shots.get(shotIndex).night;
            boolean idle = FreeView.INSTANCE.backlog() == 0 && !FreeView.INSTANCE.stats.pending && timeRight;
            settledFrames = idle ? settledFrames + 1 : 0;
            if (snapPending) {
                if (!mapSettled() && shotFrames <= (timeRight ? 600 : 1200)) return;
                Shot s = shots.get(shotIndex);
                ShotSaver.save(
                    out(),
                    String.format("ab-%03d-map-%s.png", shotIndex + 1, s.name),
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                boolean settled = mapSettled();
                log(String.format("map %s after %d frames (settled=%b)", s.name, shotFrames, settled));
                snapPending = false;
                nextMapShot(map);
                return;
            }
            apply(map, shots.get(shotIndex));
            if (checkStage == 0) {
                if ((shotFrames > (mapNewArea ? 30 : mapFarMove ? 12 : 4) && mapSettled())
                    || shotFrames > (timeRight ? 600 : 1200)) {
                    // Settled: the drawing checked against the blocks recorded first (holes).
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
            runFailure = t;
            snapPending = false;
        }
    }

    /** Whether the 3D view has had nothing left to draw long enough for the shot: longer where new chunks come. */
    private boolean mapSettled() {
        return settledFrames >= (mapNewArea ? 15 : mapFarMove ? 8 : 4);
    }

    /** Whether the map shot is the first of its place (the natural patch, the grid). */
    private boolean mapNewArea = true;
    private String mapLastArea;
    /** Whether the map shot is in the same place as the one before but farther than {@link #FAR_MOVE}. */
    private boolean mapFarMove;
    private double mapLastX, mapLastZ;
    /** A move between two shots of a place farther than this (blocks) brings chunks into view to be drawn. */
    static final double FAR_MOVE = 40;

    /** 0 settling, 1 the check asked, 2 checked: the picture next. */
    private int checkStage, checkWait;
    /** Each map shot's check: name, points, holes. */
    private final List<Object[]> checks = new ArrayList<>();

    /** Writes a shot's check to {@code checks.tsv} and the log. */
    private void recordCheck(Shot s, int[] c) {
        if (c == null) {
            log("check " + s.name + ": none (the 3D view did not draw it)");
            return;
        }
        checks.add(new Object[] { s.name, c[0], c[1] });
        log(String.format("check %s: %d points, %d holes", s.name, c[0], c[1]));
        File f = new File(out(), "checks.tsv");
        boolean fresh = !f.isFile();
        try (PrintWriter p = new PrintWriter(new FileWriter(f, true))) {
            if (fresh) {
                p.println("shot\tpoints\tholes\tholes per 1000");
            }
            p.println(s.name + "\t" + c[0] + "\t" + c[1] + "\t" + perMille(c[0], c[1]));
            if (p.checkError()) throw new IOException("Failed to write " + f);
        } catch (IOException e) {
            log("could not write " + f + ": " + e);
            runFailure = e;
        }
    }

    private static long perMille(int points, int holes) {
        return points == 0 ? 0 : Math.round(1000.0 * holes / points);
    }

    /** The shots with the most holes, worst first, to the log. */
    private void logWorstChecks() {
        checks.sort(
            (a, b) -> Long.compare(perMille((Integer) b[1], (Integer) b[2]), perMille((Integer) a[1], (Integer) a[2])));
        int holes = 0;
        for (Object[] c : checks) {
            holes += (Integer) c[2];
        }
        checkedShots = checks.size();
        holesAll = holes;
        log("CHECK " + checks.size() + " shots: " + holes + " holes in all" + (holes > 0 ? "; worst:" : ""));
        for (int i = 0; i < Math.min(10, checks.size()) && (Integer) checks.get(i)[2] > 0; i++) {
            Object[] c = checks.get(i);
            log(
                String.format(
                    "  %s: %d holes of %d points (%d per 1000)",
                    c[0],
                    c[2],
                    c[1],
                    perMille((Integer) c[1], (Integer) c[2])));
        }
    }

    private void nextMapShot(GuiWorldMap map) {
        do {
            shotIndex++;
        } while (shotIndex < shots.size() && done("map", shots.get(shotIndex)));
        shotFrames = 0;
        settledFrames = 0;
        checkStage = 0;
        if (shotIndex >= shots.size()) {
            logWorstChecks();
            setNight(baseNight());
            if (NO_GRID || !TestSettings.bench) {
                state = State.DONE;
                ticks = 0;
                return;
            }
            startBench(map);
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

    private void closeBench() throws IOException {
        if (activeBench != null) {
            activeBench.close();
            activeBench = null;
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
            File previous = new File(out(), "wayfarmap-bench");
            if (!WayFarMap.io.SafeFile.unlinked(previous)) throw new IOException("Linked benchmark folder");
            if (previous.exists()) {
                java.nio.file.Path keep = java.nio.file.Files.createTempDirectory(out().toPath(), "previous-bench-");
                java.nio.file.Files.move(previous.toPath(), keep.resolve(previous.getName()));
            }
            activeBench = (Closeable) c.newInstance(camera, out());
            field("bench").set(map, activeBench);
            log("bench started");
            state = State.BENCH;
        } catch (Throwable t) {
            t.printStackTrace();
            log("bench failed to start: " + t);
            runFailure = t;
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
            apply(map, new Shot("tilt", cx, cz, 45, 16), 15 + 75 * t);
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
            String filename = "ab-motion-" + name + ".png";
            ShotSaver.save(out(), filename, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            motionShots.add(filename);
        }
    }

    private static void copyLog(File source, File logs) throws IOException {
        if (!source.isFile() || !WayFarMap.io.SafeFile.unlinked(source)) return;
        File target = new File(logs, source.getName());
        WayFarMap.io.SafeFile.replace(target, output -> java.nio.file.Files.copy(source.toPath(), output));
    }

    /** Drain the screenshot workers and snapshot the logs before publishing the verified archive. */
    private void collect(Minecraft mc) throws IOException {
        ShotSaver.flush();
        File dir = out();
        File logs = new File(dir, "logs");
        File[] view = new File(mc.mcDataDir, "wayfarmap/logs").listFiles();
        for (File f : view == null ? new File[0] : view) {
            if (TestReport.gameLog(f.getName()) && f.lastModified() >= startedAt) copyLog(f, logs);
        }
        for (String name : new String[] { "logs/fml-client-latest.log", "logs/latest.log",
            "ForgeModLoader-client-0.log" }) {
            File f = new File(mc.mcDataDir, name);
            copyLog(f, logs);
        }
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < shots.size(); i++) {
            Shot shot = shots.get(i);
            expected.add(String.format("ab-%03d-map-%s.png", i + 1, shot.name));
            if (TestSettings.game && shot.scale >= 4 && shot.cut == FreeView.NO_CUT) {
                expected.add(shot.gameFile(i + 1));
            }
        }
        expected.addAll(motionShots);
        TestReport.publish(dir, expected);
        System.out.println("[wayfarmap allblocks] results in " + dir);
    }

    private static Field field(String name) throws Exception {
        Field f = GuiWorldMap.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static void apply(GuiWorldMap map, Shot s) throws Exception {
        apply(map, s, s.pitch);
    }

    private static void apply(GuiWorldMap map, Shot s, double finalPitch) throws Exception {
        Method view = GuiWorldMap.class.getDeclaredMethod(
            "applyTestView",
            double.class,
            double.class,
            int.class,
            double.class,
            double.class,
            double.class,
            double.class,
            double.class);
        view.setAccessible(true);
        view.invoke(map, s.yaw, s.pitch, s.cut, s.scale, s.x, G + 1.0, s.z, finalPitch);
    }

    // ---------------------------------------------------------------- server side

    /** One thing to place: a block item stack, or a fluid's block. */
    static final class Entry {

        final String mod, label;
        final ItemStack stack;
        final Block fluid;
        /** How it stands in the grid ({@link #PAIR} ...), found by trying it ({@link #probe}). */
        int kind = PAIR;
        /** For {@link #TURNS}: the ways of placing it ({@link #VARIANTS}) that each give a different block. */
        int[] variants = { 0 };
        /** Its place in the grid: the north-west corner of its first platform. */
        int x, z;
        /** For a multiblock StructureLib knows nothing of: how it is built ({@link ModMultiblocks}). */
        ModMultiblocks.Recipe recipe;

        Entry(String mod, String label, ItemStack stack, Block fluid) {
            this.mod = mod;
            this.label = label;
            this.stack = stack;
            this.fluid = fluid;
        }

        /** The group it is listed and chosen in: its mod, or {@link TestSettings#FLUIDS}. */
        String group() {
            return fluid != null ? TestSettings.FLUIDS : mod;
        }

        String kindName() {
            return kind == FLUID ? "fluid"
                : kind == PATCH ? "patch" : kind == TURNS ? "turns " + variants.length : "pair";
        }
    }

    /**
     * Kinds of grid spot, each a 3 x 3 patch on bedrock in the air (connected textures, pipes, fences, panes: corners,
     * T joins and a crossing): a plain cube; a block whose look may depend on its neighbours; a row of patches of a
     * block that can be turned, one each way it can be placed that gives a different block; a fluid shut in by
     * barriers.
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
    private volatile PrintWriter layout;

    @SubscribeEvent
    public void serverTick(TickEvent.ServerTickEvent event) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.worldServers == null
            || server.worldServers.length == 0
            || !isTestWorld(server.worldServers[0])
            || runFailure != null) return;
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
        try {
            keepPlayersInWorld();
        } catch (Throwable t) {
            t.printStackTrace();
        }
        if (built && ++sweepTicks % 20 == 0) {
            sweepBlockEntities();
        }
        if (buildRequested && MinecraftServer.getServer() != null
            && MinecraftServer.getServer()
                .getTickCounter() % 20 == 0) {
            for (WorldServer ws : MinecraftServer.getServer().worldServers) {
                if (isTestWorld(ws)) {
                    clearWeather(ws);
                }
            }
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
                calm(w);
                w.loadedTileEntityList = new TickedTiles(w.loadedTileEntityList);
                entries = NO_GRID ? new ArrayList<>() : collect();
                TestSettings.checkSelection(entries.size());
                multiCandidates = MULTI_ON ? multiCandidates() : new ArrayList<>();
                layout = new PrintWriter(new FileWriter(new File(out(), TestReport.NEW_LAYOUT)));
                // The client may have lost the world while this tick was enumerating a large registry.
                if (runFailure != null) {
                    layout.close();
                    return;
                }
                layout.println("x\tz\tmod\tname\tnote");
                System.out.println("[wayfarmap allblocks] entries: " + entries.size());
            }
            FakePlayer fake = FakePlayerFactory.getMinecraft(w);
            // Each block tried first, apart, to know how it stands in the grid; then the grid laid out, the ground
            // cleared and floored round it, the grid placed.
            if (!probeAll(w, fake)) {
                return;
            }
            if (!tryMultis(w, fake)) {
                return;
            }
            if (!laidOut) {
                layOut();
                layOutMultis();
                laidOut = true;
            }
            if (!clearClean(w, fake)) {
                return;
            }
            long end = System.nanoTime() + 40_000_000L;
            while (placed < entries.size() && System.nanoTime() < end) {
                Entry e = entries.get(placed);
                // Its platforms (one, or one each way of placing it) in the next free places of the grid.
                int n = platforms(e);
                for (int i = 0; i < n; i++) {
                    int px = slotX(slot + i), pz = slotZ(slot + i);
                    for (int cx = (px - 1) >> 4; cx <= (px + 3) >> 4; cx++) {
                        for (int cz = (pz - 1) >> 4; cz <= (pz + 3) >> 4; cz++) {
                            w.theChunkProviderServer.loadChunk(cx, cz);
                        }
                    }
                }
                int x = slotX(slot), z = slotZ(slot);
                e.x = x;
                e.z = z;
                try {
                    for (int i = 0; i < n; i++) {
                        int px = slotX(slot + i), pz = slotZ(slot + i);
                        if (e.fluid != null) {
                            fluidPlatform(w, e.fluid, px, pz);
                        } else {
                            patch(w, fake, e.stack, px, pz, e.kind == TURNS ? e.variants[i] : 0);
                        }
                    }
                    for (int i = 0; i < n; i++) {
                        maxX = Math.max(maxX, slotX(slot + i) + 3);
                        maxZ = Math.max(maxZ, slotZ(slot + i) + 3);
                    }
                    layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\t" + e.kindName());
                    modSpots.computeIfAbsent(e.stack == null ? "~fluids" : e.mod, k -> new ArrayList<>())
                        .add(new int[] { x, z });
                } catch (Throwable t) {
                    layout.println(x + "\t" + z + "\t" + e.mod + "\t" + e.label + "\tFAILED " + t);
                }
                slot += n;
                placed++;
            }
            layout.flush();
            if (placed >= entries.size()) {
                if (!buildMultis(w, fake)) {
                    layout.flush();
                    return;
                }
                if (NATURE_ON) {
                    buildNature(w, fake);
                }
                removeMobs(w);
                logStray(w);
                unloadUnwatched(w);
                layout.close();
                if (layout.checkError()) throw new IOException("Cannot close allblocks-layout.tsv");
                System.out.println("[wayfarmap allblocks] placed " + placed);
                resendGrid(w);
                built = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("[wayfarmap allblocks] build failed: " + t);
            if (layout != null) layout.close();
            runFailure = t;
        }
    }

    /**
     * Whether a place gets no scheduled ticks nor entities: everywhere but round the natural patch (the grid, however
     * far east it goes, and the trying pad).
     */
    static boolean frozen(double x, double z) {
        return x < NX - 16 || x >= NX + NATURE + 16 || z < NZ - 16 || z >= NZ + NATURE + 16;
    }

    private Field pendingSet, pendingTree;

    /**
     * Drops the scheduled block ticks of the grid before the world runs them: what is photographed stays as placed
     * (no fluid flows, nothing falls, no redstone changes), and no block's tick crashes the server. A fluid shut in on
     * every side did (Hard Ender Expansion's ender goo picks a random side to flow to, and had none). The
     * natural patch keeps its: the waterfall flows.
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
                if (frozen(e.xCoord, e.zCoord)) {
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
    }

    /** Lays the grid out in rows {@link #ROW} * 3 wide, each spot a block from the next, each row from the next. */
    private void layOut() {
        int total = 0;
        for (Entry e : entries) {
            total += platforms(e);
        }
        int last = Math.max(0, total - 1);
        gridMaxX = slotX(last) + 2;
        gridMaxZ = slotZ(Math.min(last, ROWS - 1)) + 2;
        System.out.println(
            "[wayfarmap allblocks] grid of " + total
                + " platforms laid out over "
                + OX
                + ".."
                + gridMaxX
                + " x "
                + OZ
                + ".."
                + gridMaxZ);
    }

    /**
     * The grid: 3 x 3 platforms ({@link #patch}) a block of air apart, {@link #ROWS} of them from north to south, then
     * the next {@link #ROWS} east of them, on and on.
     */
    static final int ROWS = 3, PITCH = 4;
    /** The next free place of the grid. */
    private int slot;

    static int slotX(int slot) {
        return OX + slot / ROWS * PITCH;
    }

    static int slotZ(int slot) {
        return OZ + slot % ROWS * PITCH;
    }

    /** How many platforms a block takes: one each way of placing it that gives a different block. */
    static int platforms(Entry e) {
        return e.fluid == null && e.kind == TURNS ? e.variants.length : 1;
    }

    /**
     * A fluid on a platform as the blocks round it stand, on bedrock, shut in by barriers on every side and over it:
     * gases rise and spread (steam's cloud covered the blocks round it), liquids flow. Barriers are drawn neither in
     * game nor on the map, so its sides show; those round it stand in the air between the platforms.
     */
    private static void fluidPlatform(WorldServer w, Block fluid, int x, int z) {
        Block wall = block("etfuturum:barrier", Blocks.glass);
        for (int dx = -1; dx <= 3; dx++) {
            for (int dz = -1; dz <= 3; dz++) {
                if (dx < 0 || dx > 2 || dz < 0 || dz > 2) {
                    w.setBlock(x + dx, G + 1, z + dz, wall, 0, 2);
                }
            }
        }
        for (int dz = 0; dz < 3; dz++) {
            for (int dx = 0; dx < 3; dx++) {
                w.setBlock(x + dx, G, z + dz, Blocks.bedrock, 0, 2);
                w.setBlock(x + dx, G + 2, z + dz, wall, 0, 2);
                w.setBlock(x + dx, G + 1, z + dz, fluid, 0, 2);
            }
        }
    }

    /**
     * Places a block as a player would, one of the ways of {@link #VARIANTS}: the fake player stands and looks so,
     * the block chooses its metadata from the face clicked and where on it ({@code onBlockPlaced}), then from the
     * player ({@code placeBlockAt}). True if placed.
     */
    /** What stands high over the grid, which the test never puts there: counted by block, for the log. */
    private static void logStray(WorldServer w) {
        Map<String, Integer> found = new java.util.TreeMap<>();
        for (int x = OX - 64; x < OX + 160; x++) {
            for (int z = OZ - 64; z < OZ + 160; z++) {
                for (int y = G + 8; y < 256; y++) {
                    Block b = w.getBlock(x, y, z);
                    if (b != Blocks.air) {
                        found.merge(Block.blockRegistry.getNameForObject(b) + " y" + (y / 16 * 16), 1, Integer::sum);
                    }
                }
            }
        }
        System.out.println("[wayfarmap allblocks] stray blocks over the grid: " + found);
    }

    /**
     * A 3 x 3 patch of a block, one way of placing it, at {@link #G} + 1 over bedrock. It is placed on grass (plants
     * and the like want ground), then the grass is made bedrock without telling the blocks over it, so they stay.
     */
    private static void patch(WorldServer w, FakePlayer fake, ItemStack stack, int x, int z, int variant) {
        fill(w, x, G, z, x + 2, G, z + 2, Blocks.grass, 0);
        Block b = Block.getBlockFromItem(stack.getItem());
        // Where a player could place it: chests go no more than two side by side (nine in a square were drawn by
        // the game as one or two chests and by the map as nine). A block that would go on none of the spots (it
        // wants some other ground) goes on all, as before.
        boolean anywhere = !canPlace(b, w, x, z);
        for (int dz = 0; dz < 3; dz++) {
            for (int dx = 0; dx < 3; dx++) {
                if (anywhere || canPlace(b, w, x + dx, z + dz)) {
                    place(w, fake, stack, x + dx, G + 1, z + dz, variant);
                }
            }
        }
        fill(w, x, G, z, x + 2, G, z + 2, Blocks.bedrock, 0);
    }

    private static boolean canPlace(Block b, WorldServer w, int x, int z) {
        try {
            return b.canPlaceBlockAt(w, x, G + 1, z);
        } catch (Throwable t) {
            return true;
        }
    }

    static boolean place(WorldServer w, FakePlayer fake, ItemStack stack, int x, int y, int z, int variant) {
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
    private List<int[]> toClear, toLoad, around;
    private boolean unloaded;

    /**
     * Clears the ground round the grid and lays the floor there (three chunks past them: void beyond), a
     * share each tick.
     * True once done.
     */
    private boolean clearClean(WorldServer w, FakePlayer fake) {
        if (toClear == null) {
            toClear = new ArrayList<>();
            toLoad = new ArrayList<>();
            int pad = 3;
            if (!NO_GRID) {
                int gridX = gridMaxX, gridZ = gridMaxZ;
                for (int cx = (OX >> 4) - pad; cx <= (gridX >> 4) + pad; cx++) {
                    for (int cz = (OZ >> 4) - pad; cz <= (gridZ >> 4) + pad; cz++) {
                        toClear.add(new int[] { cx, cz, 0 });
                    }
                }
            }
            // The multiblocks' field, void as the grid's.
            if (!multis.isEmpty()) {
                for (int cx = (mfMinX >> 4) - 1; cx <= (mfMaxX >> 4) + 1; cx++) {
                    for (int cz = (mfMinZ >> 4) - 1; cz <= (mfMaxZ >> 4) + 1; cz++) {
                        toClear.add(new int[] { cx, cz, 0 });
                    }
                }
            }
            // The natural patch: its chunks only (it is an island; its floor is built over by buildNature).
            for (int cx = NX >> 4; NATURE_ON && cx < (NX + NATURE) >> 4; cx++) {
                for (int cz = NZ >> 4; cz < (NZ + NATURE) >> 4; cz++) {
                    toClear.add(new int[] { cx, cz, 1 });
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
            around = new ArrayList<>(toLoad);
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
            clearChunk(w, c[0], c[1], c[2] == 1);
        }
        if (toClear.isEmpty() && !unloaded) {
            // The chunks round the floor, loaded so the world decorated those it clears: void again, as the world is
            // (Natura's clouds over them showed on the map round the grid).
            int voided = 0;
            for (int[] c : around) {
                if (!cleared.contains(((long) c[0] << 32) ^ (c[1] & 0xffffffffL))) {
                    voided += voidChunk(w, c[0], c[1]);
                }
            }
            System.out.println("[wayfarmap allblocks] blocks taken from the chunks round the floor: " + voided);
            // A thousand chunks held for nothing: the game ran out of memory with them.
            unloaded = true;
            unloadUnwatched(w);
        }
        return toClear.isEmpty();
    }

    /**
     * Every chunk let go but the grid's and those the players see: a chunk unloaded while a player watched it kept
     * the client's old copy in some packs (the grid stood empty in game and on the map, the server had it built).
     */
    private void unloadUnwatched(WorldServer w) {
        w.theChunkProviderServer.unloadAllChunks();
        int pad = 3, kept = 0;
        // loadChunk takes a loaded chunk off the unload queue.
        if (!NO_GRID) {
            for (int cx = (OX >> 4) - pad; cx <= (gridMaxX >> 4) + pad; cx++) {
                for (int cz = (OZ >> 4) - pad; cz <= (gridMaxZ >> 4) + pad; cz++) {
                    if (w.theChunkProviderServer.chunkExists(cx, cz)) {
                        w.theChunkProviderServer.loadChunk(cx, cz);
                        kept++;
                    }
                }
            }
        }
        int view = MinecraftServer.getServer()
            .getConfigurationManager()
            .getViewDistance() + 1;
        for (Object o : w.playerEntities) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            int pcx = (int) Math.floor(p.posX) >> 4, pcz = (int) Math.floor(p.posZ) >> 4;
            for (int cx = pcx - view; cx <= pcx + view; cx++) {
                for (int cz = pcz - view; cz <= pcz + view; cz++) {
                    if (w.theChunkProviderServer.chunkExists(cx, cz)) {
                        w.theChunkProviderServer.loadChunk(cx, cz);
                        kept++;
                    }
                }
            }
        }
        System.out.println("[wayfarmap allblocks] chunks let go, " + kept + " kept (grid and in sight)");
    }

    /**
     * The grid's chunks sent again to every player, whole, with their tile entities: whatever the client had of
     * them before the build (the player is over the grid from the start), it has them as built now.
     */
    private void resendGrid(WorldServer w) {
        List<net.minecraft.world.chunk.Chunk> chunks = new ArrayList<>();
        // Without a grid the player was already over the island as it was built. Column writes, including biome
        // changes, bypass block updates and need a new full chunk packet.
        if (NO_GRID && NATURE_ON) {
            for (int cx = NX >> 4; cx < (NX + NATURE) >> 4; cx++) {
                for (int cz = NZ >> 4; cz < (NZ + NATURE) >> 4; cz++) {
                    chunks.add(w.getChunkFromChunkCoords(cx, cz));
                }
            }
        }
        if (NO_GRID && chunks.isEmpty()) return;
        for (int cx = (OX >> 4) - 1; !NO_GRID && cx <= (gridMaxX >> 4) + 1; cx++) {
            for (int cz = (OZ >> 4) - 1; cz <= (gridMaxZ >> 4) + 1; cz++) {
                chunks.add(w.getChunkFromChunkCoords(cx, cz));
            }
        }
        int packets = 0;
        for (Object o : w.playerEntities) {
            EntityPlayerMP p = (EntityPlayerMP) o;
            // Let go on the client first, as the server does when a player stops watching a chunk: a chunk sent over
            // one the client has replaces it without unloading it, and the old one's tile entities stayed in the world.
            for (net.minecraft.world.chunk.Chunk c : chunks) {
                p.playerNetServerHandler.sendPacket(
                    new net.minecraft.network.play.server.S21PacketChunkData(
                        new net.minecraft.world.chunk.Chunk(w, c.xPosition, c.zPosition),
                        true,
                        0));
            }
            for (int i = 0; i < chunks.size(); i += 5) {
                p.playerNetServerHandler.sendPacket(
                    new net.minecraft.network.play.server.S26PacketMapChunkBulk(
                        chunks.subList(i, Math.min(chunks.size(), i + 5))));
                packets++;
            }
            for (net.minecraft.world.chunk.Chunk c : chunks) {
                for (Object t : new ArrayList<Object>(c.chunkTileEntityMap.values())) {
                    try {
                        net.minecraft.network.Packet d = ((net.minecraft.tileentity.TileEntity) t)
                            .getDescriptionPacket();
                        if (d != null) {
                            p.playerNetServerHandler.sendPacket(d);
                        }
                    } catch (Throwable e) {
                        System.out.println("[wayfarmap allblocks] tile entity not sent: " + t + ": " + e);
                    }
                }
            }
        }
        System.out.println(
            "[wayfarmap allblocks] grid sent again: " + chunks
                .size() + " chunks in " + packets + " packets to " + w.playerEntities.size() + " players");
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

    private static Block block(String name, Block fallback) {
        Object b = Block.blockRegistry.getObject(name);
        return b instanceof Block && b != Blocks.air ? (Block) b : fallback;
    }

    /**
     * Takes away what generation put there, then, with {@code floor} (the natural patch), lays the floor:
     * grass at {@link #G} over dirt, written straight into the chunk (no one sees it yet), once a chunk. The grid's
     * chunks stay void.
     */
    private void clearChunk(WorldServer w, int cx, int cz, boolean floor) {
        if (!cleared.add(((long) cx << 32) ^ (cz & 0xffffffffL))) {
            return;
        }
        if (!floor) {
            // The grid's: nothing at all, its blocks stand in the air on their own bedrock.
            voidChunk(w, cx, cz);
            return;
        }
        // Up to the chunk's highest part, not its height map: Natura's clouds let the light through, so the height
        // map is under them, and they stayed over the grid (on the map, not in game: their clouds are see-through).
        int h = w.getChunkFromChunkCoords(cx, cz)
            .getTopFilledSegment() + 15;
        for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            for (int z = cz << 4; z < (cz << 4) + 16; z++) {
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

    /** Every block of the chunk taken away; how many there were. */
    private static int voidChunk(WorldServer w, int cx, int cz) {
        net.minecraft.world.chunk.Chunk chunk = w.getChunkFromChunkCoords(cx, cz);
        int top = chunk.getTopFilledSegment() + 15, n = 0;
        for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                for (int y = top; y >= 0; y--) {
                    if (!w.isAirBlock(x, y, z)) {
                        w.setBlock(x, y, z, Blocks.air, 0, 2);
                        n++;
                    }
                }
            }
        }
        return n;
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

    /** Each quadrant is a different biome and a different map region, on chunk boundaries. */
    static final int NATURE = 96, NX = 6 * MapRegion.SIZE - NATURE / 2, NZ = 5 * MapRegion.SIZE - NATURE / 2;
    private static final int ROOM_X = NX + NATURE / 2, ROOM_Z = NZ + 24, ROOM_BOTTOM = G - 9, ROOM_TOP = G - 6;

    private static BiomeGenBase natureBiome(int u, int v) {
        if (v < NATURE / 2) return u < NATURE / 2 ? BiomeGenBase.icePlains : BiomeGenBase.desert;
        return u < NATURE / 2 ? BiomeGenBase.forest : BiomeGenBase.swampland;
    }

    /** The biome boundaries are on chunk lines. EndlessIDs forbids even reading the old byte array. */
    static void setNatureBiome(Chunk chunk, int id) throws ReflectiveOperationException {
        try {
            short[] biomes = (short[]) chunk.getClass()
                .getMethod("getBiomeShortArray")
                .invoke(chunk);
            Arrays.fill(biomes, (short) id);
        } catch (NoSuchMethodException vanilla) {
            if (id < 0 || id >= 255) throw new IllegalArgumentException("Invalid vanilla biome " + id);
            Arrays.fill(chunk.getBiomeArray(), (byte) id);
        }
    }

    /** Verify what reached the client, not the server's own copy of the scene. */
    private void checkNature(World world) throws IOException {
        int middle = NATURE / 2;
        for (int u = middle - 1; u <= middle; u++) {
            for (int v = middle - 1; v <= middle; v++) {
                int x = NX + u, z = NZ + v;
                int actual = world.getChunkFromBlockCoords(x, z)
                    .getBiomeGenForWorldCoords(x & 15, z & 15, world.getWorldChunkManager()).biomeID;
                int expected = natureBiome(u, v).biomeID;
                if (actual != expected) {
                    throw new IOException("Wrong biome at " + x + " " + z + ": " + actual + ", expected " + expected);
                }
            }
        }
        int x = ROOM_X, y = ROOM_BOTTOM + 1, z = ROOM_Z;
        int sky = world.getSavedLightValue(EnumSkyBlock.Sky, x - 10, y, z);
        int dark = world.getSavedLightValue(EnumSkyBlock.Block, x - 10, y, z);
        int lit = world.getSavedLightValue(EnumSkyBlock.Block, x + 1, y, z);
        boolean rooms = world.isAirBlock(x - 10, y, z) && world.getBlock(x - 1, y - 1, z) == Blocks.torch
            && world.getBlock(x, y, z) == Blocks.glass;
        log(
            "nature: four biomes across regions at " + x
                + " "
                + (NZ + middle)
                + ", rooms="
                + rooms
                + ", dark sky="
                + sky
                + ", dark block="
                + dark
                + ", through glass="
                + lit);
        if (!rooms || sky != 0 || dark != 0 || lit <= 0) throw new IOException("Invalid light or blocks in test rooms");
    }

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
    private void buildNature(WorldServer w, FakePlayer fake) throws ReflectiveOperationException {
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
                setNatureBiome(chunk, natureBiome((cx << 4) - NX, (cz << 4) - NZ).biomeID);
                chunk.generateSkylightMap();
                chunk.isModified = true;
            }
        }
        // Two sealed chambers below the surface: one completely dark, one lit across a region boundary and glass.
        int rx = ROOM_X, rz = ROOM_Z;
        fill(w, rx - 14, ROOM_BOTTOM, rz - 3, rx - 6, ROOM_TOP, rz + 3, Blocks.air, 0);
        fill(w, rx - 3, ROOM_BOTTOM, rz - 3, rx + 6, ROOM_TOP, rz + 3, Blocks.air, 0);
        fill(w, rx, ROOM_BOTTOM, rz - 3, rx, ROOM_TOP, rz + 3, Blocks.glass, 0);
        set(w, rx - 1, ROOM_BOTTOM, rz, Blocks.torch, 5);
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

    // ---------------------------------------------------------------- multiblocks

    /**
     * A multiblock built whole: its controller's block, the box it fills (its corner from the controller, its size)
     * and how many blocks it is, as found on the trying pad; its place in the field.
     */
    static final class Multi {

        final Entry e;
        final int dx, dy, dz, w, h, d, blocks;
        /** The projector's stack size it was built with: its tier, for those with tiers. */
        int size = 1;
        /** Whether its controller builds more than one tier (each a multiblock of its own, named with its size). */
        boolean tiers;
        /** What its builder found of it on the pad (formed or not), for those {@link ModMultiblocks} builds. */
        String note = "";
        /** The north-west corner of its box in the field, on the floor. */
        int x, z;

        Multi(Entry e, int[] box, int cx, int cy, int cz, int blocks) {
            this.e = e;
            dx = box[0] - cx;
            dy = box[1] - cy;
            dz = box[2] - cz;
            w = box[3] - box[0] + 1;
            h = box[4] - box[1] + 1;
            d = box[5] - box[2] + 1;
            this.blocks = blocks;
        }
    }

    /**
     * Where a controller is tried and its multiblock built to be measured: high in the air, far from the grid, the
     * field and the blocks' trying pad, beyond what the game draws from any of them.
     */
    static final int MPX = OX - 640, MPY = 128, MPZ = OZ - 640;
    /** The farthest a multiblock may reach from its controller, every way; a bigger one is left out. */
    static final int MULTI_R = 48;
    /** How far past the box found so far another of its blocks is looked for: parts a gap apart are still found. */
    private static final int MULTI_LOOK = 3;
    /**
     * The multiblocks' field: rows westward to eastward from {@link #OX}, no wider than {@link #MULTI_ROW}, the first
     * row's south side {@link #MULTI_SOUTH}, the next rows north of it, at least {@link #MULTI_GAP} of air between any
     * two (more round tall ones: {@link #multiGap}).
     * North of the grid, out of the grid's pictures.
     */
    static final int MULTI_ROW = 384, MULTI_SOUTH = OZ - 160, MULTI_GAP = 4;

    /** The blocks that may control a multiblock (those with a tile entity), tried one by one. */
    private List<Entry> multiCandidates;
    private int multiTried, multiBuilt;
    private boolean multiPadReady;
    private final List<Multi> multis = new ArrayList<>();
    /** The field's corners once laid out. */
    private int mfMinX = OX, mfMinZ = MULTI_SOUTH, mfMaxX = OX, mfMaxZ = MULTI_SOUTH;

    /**
     * The blocks with a tile entity whose multiblock is to be built ({@link TestSettings#multiOf}): among those chosen
     * (every such block of the game if none is), of every mod, or of the mods ticked for it; then the multiblocks
     * StructureLib knows nothing of ({@link ModMultiblocks}), chosen the same way by their controller and mod.
     */
    private static List<Entry> multiCandidates() {
        List<Entry> found = new ArrayList<>();
        if (!Multiblocks.AVAILABLE) {
            System.out
                .println("[wayfarmap allblocks] multiblocks: StructureLib is not there, only the mods' own built");
        } else {
            for (Entry e : collectAll()) {
                if (e.stack != null && TestSettings.multiOf(e.group(), e.label, shownName(e)) && hasTile(e)) {
                    found.add(e);
                }
            }
        }
        int tiles = found.size();
        for (ModMultiblocks.Recipe r : ModMultiblocks.all()) {
            if (TestSettings.multiOf(r.mod, r.controller, r.name)) {
                Entry e = new Entry(r.mod, r.controller, r.stack(), null);
                e.recipe = r;
                found.add(e);
            }
        }
        System.out.println(
            "[wayfarmap allblocks] multiblocks (" + TestSettings.describe()
                + "): "
                + tiles
                + " blocks with a tile entity to try, "
                + (found.size() - tiles)
                + " multiblocks StructureLib doesn't know of");
        return found;
    }

    /** Whether the kind is a block with a tile entity: what may control a multiblock. */
    static boolean hasTile(Entry e) {
        if (e.stack == null) {
            return false;
        }
        try {
            Block b = Block.getBlockFromItem(e.stack.getItem());
            return b.hasTileEntity(((ItemBlock) e.stack.getItem()).getMetadata(e.stack.getItemDamage()));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The mods with blocks that have a tile entity, each with how many kinds: the mods whose multiblocks can be built,
     * for the list to tick them in (none if StructureLib is not there); and those with multiblocks StructureLib
     * doesn't know of, each counted once more for each.
     */
    static Map<String, Integer> multiMods() {
        Map<String, Integer> mods = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (Multiblocks.AVAILABLE) {
            for (Entry e : collectAll()) {
                if (hasTile(e)) {
                    mods.merge(e.group(), 1, Integer::sum);
                }
            }
        }
        for (ModMultiblocks.Recipe r : ModMultiblocks.all()) {
            mods.merge(r.mod, 1, Integer::sum);
        }
        return mods;
    }

    /**
     * Tries each candidate on the pad, a share each tick: placed as every block of the grid is, its multiblock (if it
     * controls one) built, measured and taken away again. True once done.
     */
    private boolean tryMultis(WorldServer w, FakePlayer fake) {
        if (multiTried >= multiCandidates.size()) {
            return true;
        }
        if (!multiPadReady) {
            // The pad's chunks, those round them decorated first, then made void: nothing of the world's in the boxes.
            int r = (MULTI_R + MULTI_LOOK + 16) >> 4;
            for (int cx = (MPX >> 4) - r - 2; cx <= (MPX >> 4) + r + 2; cx++) {
                for (int cz = (MPZ >> 4) - r - 2; cz <= (MPZ >> 4) + r + 2; cz++) {
                    w.theChunkProviderServer.loadChunk(cx, cz);
                }
            }
            for (int cx = (MPX >> 4) - r; cx <= (MPX >> 4) + r; cx++) {
                for (int cz = (MPZ >> 4) - r; cz <= (MPZ >> 4) + r; cz++) {
                    voidChunk(w, cx, cz);
                }
            }
            multiPadReady = true;
        }
        long end = System.nanoTime() + 40_000_000L;
        while (multiTried < multiCandidates.size() && System.nanoTime() < end) {
            Entry e = multiCandidates.get(multiTried++);
            try {
                multis.addAll(tryMulti(w, fake, e));
            } catch (Throwable t) {
                System.out.println("[wayfarmap allblocks] multiblock of " + e.label + " failed: " + t);
                clearBox(w, new int[] { MPX, MPY, MPZ, MPX, MPY, MPZ }, MULTI_R + RECIPE_LOOK);
            }
        }
        if (multiTried < multiCandidates.size()) {
            return false;
        }
        System.out.println(
            "[wayfarmap allblocks] multiblocks: " + multis.size()
                + " of "
                + multiCandidates.size()
                + " blocks tried control one");
        // How many each mod has: built of tried.
        Map<String, int[]> byMod = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Entry e : multiCandidates) {
            byMod.computeIfAbsent(e.group(), k -> new int[2])[1]++;
        }
        for (Multi m : multis) {
            byMod.get(m.e.group())[0]++;
        }
        for (Map.Entry<String, int[]> b : byMod.entrySet()) {
            if (b.getValue()[0] > 0) {
                log(
                    "multiblocks of " + b
                        .getKey() + ": " + b.getValue()[0] + " of " + b.getValue()[1] + " blocks with a tile entity");
            }
        }
        return true;
    }

    /** How far apart the parts of a multiblock {@link ModMultiblocks} builds may stand: stabilizers, pedestals. */
    private static final int RECIPE_LOOK = 12;
    /** The most tiers of a multiblock built: sizes past the last that adds blocks are not tried. */
    private static final int MAX_TIERS = 12;

    /**
     * One candidate on the pad: its multiblock, measured; for a multiblock with tiers ({@link Multiblocks#tiered}),
     * one for each size that builds more than the size before. None if it controls none or it could not be built.
     */
    private List<Multi> tryMulti(WorldServer w, FakePlayer fake, Entry e) throws Exception {
        List<Multi> out = new ArrayList<>();
        int x = MPX, y = MPY, z = MPZ;
        if (e.recipe != null) {
            String note = e.recipe.builder.build(w, fake, x, y, z);
            int[] box = grow(w, x, y, z, RECIPE_LOOK);
            int n = box == null ? 0 : count(w, box);
            clearBox(w, box == null ? new int[] { x, y, z, x, y, z } : box, box == null ? MULTI_R + RECIPE_LOOK : 1);
            String why = box == null ? "bigger than " + (2 * MULTI_R + 1) + " blocks" : n <= 1 ? "nothing built" : null;
            if (why != null) {
                System.out.println("[wayfarmap allblocks] multiblock " + e.recipe.name + " left out: " + why);
                return out;
            }
            Multi m = new Multi(e, box, x, y, z, n);
            m.note = note == null ? "" : note;
            log("multiblock " + e.recipe.name + ": " + m.w + "x" + m.h + "x" + m.d + " " + n + " blocks " + m.note);
            out.add(m);
            return out;
        }
        int last = -1;
        boolean tiered = false;
        for (int size = 1; size <= MAX_TIERS; size++) {
            // Nothing left round the pad by the one before (a block dropped, a part outside its box): it would be
            // measured with this one, and make a tier of its own.
            clearBox(w, new int[] { x, y, z, x, y, z }, 4);
            place(w, fake, e.stack, x, y, z, 0);
            TileEntity te = w.getTileEntity(x, y, z);
            Object c = Multiblocks.constructable(te);
            if (c == null) {
                clearBox(w, new int[] { x, y, z, x, y, z }, 2);
                break;
            }
            tiered = Multiblocks.tiered(te);
            String why = null;
            try {
                Multiblocks.build(c, size);
            } catch (Throwable t) {
                why = "building it threw " + t;
            }
            int[] box = grow(w, x, y, z);
            int n = box == null ? 0 : count(w, box);
            clearBox(w, box == null ? new int[] { x, y, z, x, y, z } : box, box == null ? MULTI_R + MULTI_LOOK : 1);
            if (box == null) {
                why = "bigger than " + (2 * MULTI_R + 1) + " blocks";
            } else if (why == null && n <= 1) {
                why = "nothing built";
            }
            if (why != null) {
                if (tiered && box != null && n <= 1) {
                    continue; // a tier that is the controller alone (Blood Magic's first altar): on to the next
                }
                System.out.println(
                    "[wayfarmap allblocks] multiblock of " + e.label
                        + (size > 1 ? " size " + size : "")
                        + " left out: "
                        + why);
                break;
            }
            if (n == last) {
                break; // this size builds what the one before did: no more tiers
            }
            last = n;
            Multi m = new Multi(e, box, x, y, z, n);
            m.size = size;
            out.add(m);
            if (!tiered) {
                break;
            }
        }
        if (out.size() > 1) {
            for (Multi m : out) {
                m.tiers = true;
            }
            log("multiblock of " + e.label + " (" + shownName(e) + "): " + out.size() + " tiers");
        }
        return out;
    }

    /** A multiblock's name: its controller's (or its builder's), and its size if it has tiers. */
    private static String multiName(Multi m) {
        return shownName(m.e) + (m.tiers ? " size " + m.size : "");
    }

    /**
     * The box of what stands round x y z, every block of it within {@link #MULTI_LOOK} of another: grown from the
     * block itself by what is found round the box so far, until nothing more is. Null if it reaches farther than
     * {@link #MULTI_R} from x y z.
     */
    private static int[] grow(WorldServer w, int x, int y, int z) {
        return grow(w, x, y, z, MULTI_LOOK);
    }

    /** As {@link #grow(WorldServer, int, int, int)}, its parts found as far as look apart. */
    private static int[] grow(WorldServer w, int x, int y, int z, int look) {
        int[] b = { x, y, z, x, y, z };
        while (true) {
            int x0 = b[0] - look, y0 = Math.max(0, b[1] - look), z0 = b[2] - look, x1 = b[3] + look,
                y1 = Math.min(255, b[4] + look), z1 = b[5] + look;
            int[] f = null;
            for (int i = x0; i <= x1; i++) {
                for (int k = z0; k <= z1; k++) {
                    boolean inside = i >= b[0] && i <= b[3] && k >= b[2] && k <= b[5];
                    for (int j = y0; j <= y1; j++) {
                        if (inside && j == b[1]) {
                            j = b[4]; // the box's own blocks are known: on to those over it
                            continue;
                        }
                        if (!w.isAirBlock(i, j, k)) {
                            if (f == null) {
                                f = new int[] { i, j, k, i, j, k };
                            } else {
                                f[0] = Math.min(f[0], i);
                                f[1] = Math.min(f[1], j);
                                f[2] = Math.min(f[2], k);
                                f[3] = Math.max(f[3], i);
                                f[4] = Math.max(f[4], j);
                                f[5] = Math.max(f[5], k);
                            }
                        }
                    }
                }
            }
            if (f == null) {
                return b;
            }
            for (int a = 0; a < 3; a++) {
                b[a] = Math.min(b[a], f[a]);
                b[a + 3] = Math.max(b[a + 3], f[a + 3]);
            }
            if (x - b[0] > MULTI_R || b[3] - x > MULTI_R
                || y - b[1] > MULTI_R
                || b[4] - y > MULTI_R
                || z - b[2] > MULTI_R
                || b[5] - z > MULTI_R) {
                return null;
            }
        }
    }

    /** The blocks in a box that aren't air. */
    private static int count(WorldServer w, int[] b) {
        int n = 0;
        for (int i = b[0]; i <= b[3]; i++) {
            for (int k = b[2]; k <= b[5]; k++) {
                for (int j = b[1]; j <= b[4]; j++) {
                    if (!w.isAirBlock(i, j, k)) {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    /** Air in a box and as far round it, the tile entities taken first so that nothing they hold is dropped. */
    private static void clearBox(WorldServer w, int[] b, int margin) {
        for (int i = b[0] - margin; i <= b[3] + margin; i++) {
            for (int k = b[2] - margin; k <= b[5] + margin; k++) {
                for (int j = Math.max(0, b[1] - margin); j <= Math.min(255, b[4] + margin); j++) {
                    if (!w.isAirBlock(i, j, k)) {
                        try {
                            w.removeTileEntity(i, j, k);
                            w.setBlock(i, j, k, Blocks.air, 0, 2);
                        } catch (Throwable t) {
                            w.setBlockToAir(i, j, k);
                        }
                    }
                }
            }
        }
    }

    /**
     * The air between two multiblocks so that neither hides the other from the shots: looked at from 30 degrees up,
     * a box h high (on its floor of bedrock) hides the ground for h / tan 30 behind it, from either side.
     */
    private static int multiGap(int h1, int h2) {
        return Math.max(MULTI_GAP, (int) Math.ceil((Math.max(h1, h2) + 1) / Math.tan(Math.toRadians(30))));
    }

    /**
     * Lays the field out: the multiblocks from the lowest to the tallest (rows of alike heights, the field no bigger
     * than it must be), each box in the next place of its row, a new row north once one is full; between any two
     * the air {@link #multiGap} asks for, so that a tall one hides none behind it.
     */
    private void layOutMultis() {
        if (multis.isEmpty()) {
            return;
        }
        List<Multi> byHeight = new ArrayList<>(multis);
        byHeight.sort(java.util.Comparator.comparingInt(m -> m.h));
        // Rows first: each as many as fit in its width, the gaps after each one's taller neighbour.
        List<List<Multi>> rows = new ArrayList<>();
        List<Multi> inRow = new ArrayList<>();
        int x = OX;
        for (Multi m : byHeight) {
            Multi prev = inRow.isEmpty() ? null : inRow.get(inRow.size() - 1);
            int at = prev == null ? OX : x + multiGap(prev.h, m.h);
            if (prev != null && at + m.w > OX + MULTI_ROW) {
                rows.add(inRow);
                inRow = new ArrayList<>();
                at = OX;
            }
            m.x = at;
            x = at + m.w;
            inRow.add(m);
        }
        rows.add(inRow);
        // Then northward: each row along its south side, the next north of its deepest, as far as the taller of the
        // two rows asks.
        mfMinX = OX;
        mfMaxX = OX;
        mfMaxZ = MULTI_SOUTH - 1;
        int south = MULTI_SOUTH, north = south;
        for (int i = 0; i < rows.size(); i++) {
            int deep = 0, high = 0;
            for (Multi r : rows.get(i)) {
                deep = Math.max(deep, r.d);
                high = Math.max(high, r.h);
                r.z = south - r.d;
                mfMaxX = Math.max(mfMaxX, r.x + r.w - 1);
            }
            north = south - deep;
            if (i + 1 < rows.size()) {
                int nextHigh = 0;
                for (Multi r : rows.get(i + 1)) {
                    nextHigh = Math.max(nextHigh, r.h);
                }
                south = north - multiGap(high, nextHigh);
            }
        }
        int row = rows.size();
        mfMinZ = north;
        System.out.println(
            "[wayfarmap allblocks] multiblocks: " + multis
                .size() + " in " + row + " rows over " + mfMinX + ".." + mfMaxX + " x " + mfMinZ + ".." + mfMaxZ);
    }

    /**
     * Builds the multiblocks in the field, a share each tick: each on bedrock under its box, its controller placed as
     * on the pad and its multiblock built again; what came out unlike the pad's is noted. True once done.
     */
    private boolean buildMultis(WorldServer w, FakePlayer fake) {
        long end = System.nanoTime() + 40_000_000L;
        while (multiBuilt < multis.size() && System.nanoTime() < end) {
            Multi m = multis.get(multiBuilt++);
            for (int cx = (m.x - 1) >> 4; cx <= (m.x + m.w) >> 4; cx++) {
                for (int cz = (m.z - 1) >> 4; cz <= (m.z + m.d) >> 4; cz++) {
                    w.theChunkProviderServer.loadChunk(cx, cz);
                }
            }
            int[] box = { m.x, G + 1, m.z, m.x + m.w - 1, G + m.h, m.z + m.d - 1 };
            String note = "multiblock " + multiName(m)
                + " "
                + m.w
                + "x"
                + m.h
                + "x"
                + m.d
                + " "
                + m.blocks
                + " blocks"
                + (m.note.isEmpty() ? "" : ", " + m.note);
            try {
                fill(w, m.x, G, m.z, m.x + m.w - 1, G, m.z + m.d - 1, Blocks.bedrock, 0);
                int cx = m.x - m.dx, cy = G + 1 - m.dy, cz = m.z - m.dz;
                if (m.e.recipe != null) {
                    String again = m.e.recipe.builder.build(w, fake, cx, cy, cz);
                    int n = count(w, box);
                    if (n != m.blocks || again != null && !again.equals(m.note)) {
                        note += ", in the field " + n + " blocks " + again;
                    }
                } else {
                    place(w, fake, m.e.stack, cx, cy, cz, 0);
                    Object c = Multiblocks.constructable(w.getTileEntity(cx, cy, cz));
                    if (c == null) {
                        note += ", NO CONTROLLER in the field";
                    } else {
                        Multiblocks.build(c, m.size);
                        int n = count(w, box);
                        if (n != m.blocks) {
                            note += ", built " + n + " in the field";
                        }
                    }
                }
            } catch (Throwable t) {
                note += ", FAILED " + t;
            }
            layout.println(m.x + "\t" + m.z + "\t" + m.e.mod + "\t" + m.e.label + "\t" + note);
        }
        return multiBuilt >= multis.size();
    }

    /**
     * The multiblocks' shots: the field from above as the grid's overviews, then each multiblock from two sides at
     * the scale that fits it on the screen, its middle (half its height up) in the middle of the picture.
     */
    private void planMultis() {
        if (multis.isEmpty()) {
            log("no multiblocks built");
            return;
        }
        for (double z : spread(mfMinZ, mfMaxZ + 1, 120)) {
            for (double x : spread(mfMinX, mfMaxX + 1, 120)) {
                shots.add(new Shot(String.format("multi-overview-x%d-z%d", (int) x, (int) z), x, z, 45, 8));
            }
        }
        Minecraft mc = Minecraft.getMinecraft();
        int factor = ScaledScreen.factor(mc);
        double sw = mc.displayWidth / (double) factor, sh = mc.displayHeight / (double) factor;
        double e = Math.toRadians(30);
        for (Multi m : multis) {
            // Looking down at 30 degrees from a corner: (w + d) / sqrt 2 across; the footprint half that times
            // sin 30 from top to bottom, and the height cos 30 more. A block of room all round.
            double across = (m.w + m.d) / Math.sqrt(2) + 2,
                high = (m.w + m.d) / Math.sqrt(2) * Math.sin(e) + m.h * Math.cos(e) + 2;
            double scale = Math.min(40, Math.min(sw / across, sh / high));
            // The map is centred on the floor: the point under the middle moved away from the camera so that the
            // middle half its height up comes into the middle of the picture.
            double lift = m.h / 2.0 * Math.cos(e) / Math.sin(e);
            String name = "multi-" + (m.e.label + "-" + multiName(m)).replaceAll("[^A-Za-z0-9@.]+", "_");
            for (int yaw : new int[] { 45, 225 }) {
                double a = Math.toRadians(yaw);
                double x = m.x + m.w / 2.0 - Math.sin(a) * lift, z = m.z + m.d / 2.0 - Math.cos(a) * lift;
                shots.add(new Shot(name + "-yaw" + yaw, x, z, yaw, scale));
            }
        }
        log("planned multiblock shots of " + multis.size() + " multiblocks");
    }

    /** Blocks that act on the world by themselves: blow up, spread, eat blocks, open portals, spawn mobs. */
    private static final java.util.regex.Pattern UNSAFE = java.util.regex.Pattern.compile(
        "(?i)hole|tnt|nuke|nuclear_bomb|explos|bomb|charge|fire|portal|taint|flux|spawner|rift|eldritch|void_?gate|"
            + "teleport|anchor|meteor|blackhole|singularity_?bomb|mine$|landmine|hungry|creative_?dimension|vortex|golden_?egg");

    /**
     * What UNSAFE names but is safe: Botania's Alfheim portal opens only when a player's wand wakes it with mana,
     * and it controls a multiblock.
     */
    private static final java.util.regex.Pattern SAFE = java.util.regex.Pattern.compile("(?i)alfheimportal");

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

    /** The blocks the settings choose of {@link #collectAll}. */
    private static List<Entry> collect() {
        List<Entry> all = new ArrayList<>();
        for (Entry e : collectAll()) {
            if (TestSettings.selected(e.group(), e.label, shownName(e))) {
                all.add(e);
            }
        }
        if (TestSettings.partial()) {
            System.out
                .println("[wayfarmap allblocks] custom run: " + all.size() + " blocks, " + TestSettings.describe());
        }
        return all;
    }

    /**
     * Every block item sub-type and every fluid block, grouped by mod (the settings screen lists them too): every kind
     * of an item, GregTech's thousands of machines (kinds of one block) too.
     */
    static List<Entry> collectAll() {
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
                .find()
                && !SAFE.matcher(id)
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
            for (ItemStack s : subs) {
                if (s == null || s.getItem() != item) {
                    continue;
                }
                if (isDebug(s)) {
                    System.out.println("[wayfarmap allblocks] skipped (a debug tool): " + id + "@" + s.getItemDamage());
                    continue;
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

    /** What the game shows as a block's name. */
    static String shownName(Entry e) {
        if (e.recipe != null) {
            return e.recipe.name;
        }
        try {
            return e.stack == null ? e.label : e.stack.getDisplayName();
        } catch (Throwable t) {
            return "";
        }
    }
}
