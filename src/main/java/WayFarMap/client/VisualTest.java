package WayFarMap.client;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import WayFarMap.Config;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.map.iso.FreeView;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * Dev-only visual test of the 3D map ({@code -Dwayfarmap.visualTest=true}): makes a flat creative world, builds a test
 * scene (liquids, connected blocks, transparency, models, overhangs, a cave across chunk borders), opens the 3D map and
 * photographs it from many angles, zooms and cuts into {@code screenshots/vt-*.png}, then quits.
 */
public final class VisualTest {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.visualTest");

    static final int OX = 2000, OZ = 2000, G = 63;

    private static final VisualTest INSTANCE = new VisualTest();

    public static void register() {
        if (ENABLED) {
            FMLCommonHandler.instance()
                .bus()
                .register(INSTANCE);
        }
    }

    private enum State {
        MENU, WAIT_WORLD, BUILD, WAIT_BUILT, RECORD, OPEN_MAP, SHOTS, DONE
    }

    private State state = State.MENU;
    private int ticks;
    private volatile boolean buildRequested, built;
    private PrintWriter log;

    private static final class Spot {

        final String name;
        final double x, y, z, yaw, pitch, scale;
        final int cut;

        Spot(String name, double x, double y, double z, double yaw, double pitch, double scale, int cut) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.scale = scale;
            this.cut = cut;
        }
    }

    private final List<Spot> spots = new ArrayList<>();
    private int spotIndex = -1, spotFrames, settledFrames;
    private boolean snapPending;

    private void plan() {
        int nc = FreeView.NO_CUT;
        double cx = OX + 6, cz = OZ + 6, cy = G + 1;
        for (int yaw = 0; yaw < 360; yaw += 45) {
            spots.add(new Spot("overview-yaw" + yaw, cx, cy, cz, yaw, 30, 8, nc));
        }
        for (int p : new int[] { 15, 45, 60, 90 }) {
            spots.add(new Spot("overview-pitch" + p, cx, cy, cz, 45, p, 8, nc));
        }
        Object[][] close = { { "water-pool", OX, G - 1, OZ - 5 }, { "falls", OX + 13, G + 3, OZ - 7 },
            { "lava-pool", OX + 5, G, OZ + 5 }, { "connections", OX, G + 1, OZ + 28 },
            { "transparent", OX - 14, G + 3, OZ + 4 }, { "stairs-slabs", OX + 4, G + 3, OZ + 21 },
            { "models", OX + 20, G + 1, OZ + 10 }, { "bridge-island", OX - 14, G + 8, OZ + 12 },
            { "chunk-corner", OX, G + 1, OZ } };
        for (Object[] c : close) {
            for (int yaw : new int[] { 45, 225 }) {
                spots.add(
                    new Spot(
                        "close-" + c[0] + "-yaw" + yaw,
                        ((Integer) c[1]) + 0.5,
                        (Integer) c[2],
                        ((Integer) c[3]) + 0.5,
                        yaw,
                        35,
                        32,
                        nc));
            }
        }
        spots.add(new Spot("close-water-pool-top", OX + 0.5, G - 1, OZ - 4.5, 45, 90, 32, nc));
        spots.add(new Spot("close-water-pool-low", OX + 0.5, G - 1, OZ - 4.5, 135, 15, 32, nc));
        for (int cut : new int[] { 63, 61, 54 }) {
            spots.add(new Spot("cut" + cut + "-overview", cx, cut, cz, 45, 30, 8, cut));
            spots.add(new Spot("cut" + cut + "-close-pool", OX + 0.5, cut, OZ - 4.5, 45, 35, 24, cut));
        }
        spots.add(new Spot("cut54-close-cave", OX - 15, 51, OZ - 15, 45, 40, 24, 56));
        spots.add(new Spot("far-scale2", cx, cy, cz, 45, 30, 2, nc));
        spots.add(new Spot("far-scale0.5", cx, cy, cz, 45, 30, 0.5, nc));
        spots.add(new Spot("far-scale0.125", cx, cy, cz, 45, 30, 0.125, nc));
        spots.add(new Spot("odd-yaw17-pitch52", cx, cy, cz, 17, 52, 12, nc));
        spots.add(new Spot("odd-yaw200-pitch22", cx, cy, cz, 200, 22, 12, nc));
    }

    private void log(String s) {
        System.out.println("[wayfarmap visualtest] " + s);
        if (log != null) {
            log.println(s);
            log.flush();
        }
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
                    if (mc.currentScreen instanceof GuiMainMenu && ticks > 40) {
                        log = new PrintWriter(new FileWriter(new File(mc.mcDataDir, "visualtest.log")));
                        Config.record3d = true;
                        Config.isoWholeChunks = true;
                        Config.logView3d = true;
                        Config.setMapMode(true, Config.DISPLAY_BLOCKS);
                        mc.gameSettings.pauseOnLostFocus = false;
                        mc.getSaveLoader()
                            .deleteWorldDirectory("wftest");
                        WorldSettings ws = new WorldSettings(1234L, WorldSettings.GameType.CREATIVE, false, false,
                            WorldType.FLAT);
                        ws.enableCommands();
                        ws.func_82750_a("2;7,59x1,3x3,2;1;");
                        log("launching world");
                        mc.launchIntegratedServer("wftest", "wftest", ws);
                        state = State.WAIT_WORLD;
                        ticks = 0;
                    }
                    break;
                case WAIT_WORLD:
                    if (mc.theWorld != null && mc.thePlayer != null && ticks > 60) {
                        mc.gameSettings.hideGUI = false;
                        buildRequested = true;
                        state = State.WAIT_BUILT;
                        ticks = 0;
                    }
                    break;
                case WAIT_BUILT:
                    if (built) {
                        log("scene built, recording");
                        state = State.RECORD;
                        ticks = 0;
                    }
                    break;
                case RECORD:
                    if (ticks == 200) {
                        ScreenShotHelper.saveScreenshot(
                            mc.mcDataDir,
                            "vt-00-ingame.png",
                            mc.displayWidth,
                            mc.displayHeight,
                            mc.getFramebuffer());
                    }
                    if (ticks > 500) {
                        mc.displayGuiScreen(new GuiWorldMap());
                        state = State.OPEN_MAP;
                        ticks = 0;
                    }
                    break;
                case OPEN_MAP:
                    if (ticks > 60 && mc.currentScreen instanceof GuiWorldMap) {
                        plan();
                        nextSpot((GuiWorldMap) mc.currentScreen);
                        state = State.SHOTS;
                    }
                    break;
                case SHOTS:
                    if (!(mc.currentScreen instanceof GuiWorldMap)) {
                        log("map closed unexpectedly");
                        mc.displayGuiScreen(new GuiWorldMap());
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

    @SubscribeEvent
    public void renderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || state != State.SHOTS) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (!(mc.currentScreen instanceof GuiWorldMap)) {
            return;
        }
        GuiWorldMap map = (GuiWorldMap) mc.currentScreen;
        try {
            if (snapPending) {
                Spot s = spots.get(spotIndex);
                ScreenShotHelper.saveScreenshot(
                    mc.mcDataDir,
                    String.format("vt-%02d-%s.png", spotIndex + 1, s.name),
                    mc.displayWidth,
                    mc.displayHeight,
                    mc.getFramebuffer());
                log(String.format("shot %s after %d frames (settled=%b)", s.name, spotFrames, settledFrames >= 20));
                snapPending = false;
                nextSpot(map);
                return;
            }
            apply(map, spots.get(spotIndex));
            spotFrames++;
            boolean idle = FreeView.INSTANCE.backlog() == 0 && !FreeView.INSTANCE.stats.pending;
            settledFrames = idle ? settledFrames + 1 : 0;
            if ((spotFrames > 60 && settledFrames >= 20) || spotFrames > 900) {
                snapPending = true;
            }
        } catch (Throwable t) {
            t.printStackTrace();
            log("error: " + t);
            snapPending = false;
            nextSpot(map);
        }
    }

    private void nextSpot(GuiWorldMap map) {
        spotIndex++;
        spotFrames = 0;
        settledFrames = 0;
        if (spotIndex >= spots.size()) {
            state = State.DONE;
            ticks = 0;
            return;
        }
        try {
            apply(map, spots.get(spotIndex));
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static Field field(String name) throws Exception {
        Field f = GuiWorldMap.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private void apply(GuiWorldMap map, Spot s) throws Exception {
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
        centerOn.invoke(map, s.x, s.y, s.z);
    }

    // ---------------------------------------------------------------- server side

    @SubscribeEvent
    public void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !buildRequested || built) {
            return;
        }
        buildRequested = false;
        try {
            MinecraftServer server = MinecraftServer.getServer();
            WorldServer w = server.worldServerForDimension(0);
            for (int cx = (OX >> 4) - 4; cx <= (OX >> 4) + 4; cx++) {
                for (int cz = (OZ >> 4) - 4; cz <= (OZ >> 4) + 4; cz++) {
                    w.theChunkProviderServer.loadChunk(cx, cz);
                }
            }
            w.getGameRules()
                .setOrCreateGameRule("doDaylightCycle", "false");
            w.setWorldTime(6000);
            new Scene(w).build();
            System.out.println("[wayfarmap visualtest] server: top at origin=" + w.getTopSolidOrLiquidBlock(OX, OZ)
                + " block(X,G,Z-5)=" + w.getBlock(OX, G, OZ - 5) + " block(X,G,Z)=" + w.getBlock(OX, G, OZ)
                + " block(X,G+1,Z+29)=" + w.getBlock(OX, G + 1, OZ + 29) + " generator=" + w.getWorldInfo().getGeneratorOptions());
            for (Object o : server.getConfigurationManager().playerEntityList) {
                EntityPlayerMP p = (EntityPlayerMP) o;
                p.capabilities.isFlying = true;
                p.sendPlayerAbilities();
                p.playerNetServerHandler.setPlayerLocation(OX - 14.5, G + 14, OZ - 14.5, -45, 35);
            }
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("[wayfarmap visualtest] build failed: " + t);
        }
        built = true;
    }

    /** The test scene, around ({@link #OX}, {@link #OZ}): a chunk corner, so most things straddle chunk borders. */
    private static final class Scene {

        final WorldServer w;

        Scene(WorldServer w) {
            this.w = w;
        }

        void set(int x, int y, int z, Block b, int meta) {
            w.setBlock(x, y, z, b, meta, 2);
        }

        void set(int x, int y, int z, Block b) {
            set(x, y, z, b, 0);
        }

        /** Places a liquid that is allowed to flow. */
        void flow(int x, int y, int z, Block b) {
            w.setBlock(x, y, z, b, 0, 3);
        }

        void box(int x0, int y0, int z0, int x1, int y1, int z1, Block b, int meta) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, b, meta);
                    }
                }
            }
        }

        void build() {
            int X = OX, Z = OZ;
            // A: water pool across the x chunk border, stepped depth 1..4, with an island and a glass wall.
            for (int x = X - 10; x <= X + 9; x++) {
                int depth = 1 + Math.min(3, Math.abs(x - (X - 10)) / 5);
                for (int z = Z - 10; z <= Z - 1; z++) {
                    for (int d = 0; d < depth; d++) {
                        set(x, G - d, z, Blocks.water);
                    }
                    set(x, G - depth, z, Blocks.sand);
                }
            }
            box(X - 1, G - 3, Z - 6, X, G + 1, Z - 5, Blocks.stone, 0); // island across the border
            box(X + 4, G - 3, Z - 9, X + 4, G, Z - 3, Blocks.glass, 0); // glass wall in water
            set(X - 6, G + 1, Z - 8, Blocks.waterlily);
            set(X - 5, G + 1, Z - 3, Blocks.waterlily);
            box(X - 9, G, Z - 3, X - 7, G, Z - 2, Blocks.ice, 0); // ice on water
            set(X + 7, G, Z - 8, Blocks.stone_slab); // slab in water
            set(X + 8, G, Z - 6, Blocks.oak_stairs, 1); // stairs in water
            // Sugar cane on the shore.
            set(X - 11, G + 1, Z - 5, Blocks.reeds);
            set(X - 11, G + 2, Z - 5, Blocks.reeds);

            // B: lava pool, 1 block from the water, and lava next to glass.
            for (int x = X + 2; x <= X + 9; x++) {
                for (int z = Z + 3; z <= Z + 8; z++) {
                    set(x, G, z, Blocks.lava);
                    set(x, G - 1, z, (x + z) % 3 == 0 ? Blocks.lava : Blocks.netherrack);
                }
            }
            box(X + 2, G + 1, Z + 3, X + 2, G + 1, Z + 8, Blocks.glass, 0);
            set(X + 6, G + 1, Z + 6, Blocks.obsidian);

            // C: a tower with a waterfall and a lava fall that flow out on the ground.
            box(X + 12, G + 1, Z - 9, X + 13, G + 12, Z - 8, Blocks.stonebrick, 0);
            box(X + 12, G + 1, Z - 4, X + 13, G + 9, Z - 3, Blocks.stonebrick, 0);
            flow(X + 14, G + 12, Z - 9, Blocks.water);
            flow(X + 14, G + 9, Z - 4, Blocks.lava);
            flow(X + 12, G + 13, Z - 8, Blocks.water); // water on top of the tower

            // D: staircase of full blocks, stairs in all four turns, slabs top and bottom.
            for (int i = 0; i < 9; i++) {
                box(X - 4 + i, G + 1, Z + 18, X - 4 + i, G + 1 + i, Z + 19, Blocks.stone, 0);
            }
            for (int m = 0; m < 8; m++) {
                set(X - 4 + m * 2, G + 1, Z + 22, Blocks.stone_brick_stairs, m);
                set(X - 4 + m * 2, G + 1, Z + 24, Blocks.oak_stairs, m);
            }
            for (int i = 0; i < 8; i++) {
                set(X - 4 + i, G + 1, Z + 26, Blocks.stone_slab, i % 2 == 0 ? 0 : 8);
                set(X - 4 + i, G + 2, Z + 26, Blocks.wooden_slab, i % 2 == 0 ? 8 : 0);
            }
            box(X + 5, G + 1, Z + 22, X + 7, G + 1, Z + 24, Blocks.double_stone_slab, 0);

            // E: connections across the x border.
            int cz = Z + 29;
            for (int x = X - 8; x <= X + 8; x++) {
                set(x, G + 1, cz, Blocks.fence);
                set(x, G + 1, cz + 2, Blocks.glass_pane);
                set(x, G + 1, cz + 4, Blocks.iron_bars);
                set(x, G + 1, cz + 6, Blocks.cobblestone_wall, x % 4 == 0 ? 1 : 0);
                set(x, G + 1, cz + 8, Blocks.stained_glass_pane, (x & 15));
            }
            for (int d = 1; d <= 3; d++) { // corners and T-joints
                set(X - 8, G + 1, cz + d - 4 + 4, Blocks.fence);
                set(X, G + 1, cz + 2 - d, Blocks.glass_pane);
                set(X + 3, G + 1, cz + 4 + d, Blocks.iron_bars);
            }
            set(X + 2, G + 1, cz, Blocks.fence_gate, 0);
            set(X + 5, G + 1, cz, Blocks.nether_brick_fence);
            set(X + 6, G + 1, cz, Blocks.nether_brick_fence);
            set(X - 3, G + 2, cz, Blocks.fence);
            set(X - 3, G + 3, cz, Blocks.torch, 5);
            set(X - 1, G + 2, cz + 6, Blocks.cobblestone_wall);

            // F: transparency: hollow glass cube with a torch, stained glass, ice, leaves, an aquarium on stilts.
            int tx = X - 18, tz = Z + 1;
            box(tx, G + 1, tz, tx + 2, G + 3, tz + 2, Blocks.glass, 0);
            set(tx + 1, G + 2, tz + 1, Blocks.air);
            set(tx + 1, G + 1, tz + 1, Blocks.torch, 5);
            for (int i = 0; i < 8; i++) {
                set(tx + 4 + i, G + 1, tz, Blocks.stained_glass, i * 2);
                set(tx + 4 + i, G + 2, tz, Blocks.stained_glass, i * 2 + 1);
                set(tx + 4 + i, G + 1, tz + 2, i % 2 == 0 ? Blocks.ice : Blocks.packed_ice);
            }
            box(tx, G + 1, tz + 5, tx + 2, G + 3, tz + 7, Blocks.leaves, 0);
            set(tx + 1, G + 1, tz + 6, Blocks.log);
            int ax = X - 12, az = Z + 5;
            for (int[] c : new int[][] { { 0, 0 }, { 4, 0 }, { 0, 4 }, { 4, 4 } }) {
                box(ax + c[0], G + 1, az + c[1], ax + c[0], G + 3, az + c[1], Blocks.planks, 0);
            }
            box(ax, G + 4, az, ax + 4, G + 4, az + 4, Blocks.glass, 0);
            box(ax, G + 5, az, ax + 4, G + 7, az, Blocks.glass, 0);
            box(ax, G + 5, az + 4, ax + 4, G + 7, az + 4, Blocks.glass, 0);
            box(ax, G + 5, az, ax, G + 7, az + 4, Blocks.glass, 0);
            box(ax + 4, G + 5, az, ax + 4, G + 7, az + 4, Blocks.glass, 0);
            box(ax + 1, G + 5, az + 1, ax + 3, G + 6, az + 3, Blocks.water, 0);
            set(ax + 2, G + 5, az + 2, Blocks.sand);

            // G: a bridge with nothing under it and a floating island with a tree.
            box(X - 22, G + 6, Z + 12, X - 8, G + 6, Z + 13, Blocks.planks, 1);
            for (int x = X - 22; x <= X - 8; x++) {
                set(x, G + 7, Z + 12, Blocks.fence);
            }
            int ix = X - 18, iz = Z + 16, iy = G + 14;
            box(ix, iy - 2, iz, ix + 4, iy - 1, iz + 4, Blocks.dirt, 0);
            box(ix, iy, iz, ix + 4, iy, iz + 4, Blocks.grass, 0);
            box(ix + 1, iy - 3, iz + 1, ix + 3, iy - 3, iz + 3, Blocks.stone, 0);
            box(ix + 2, iy + 1, iz + 2, ix + 2, iy + 4, iz + 2, Blocks.log, 0);
            box(ix + 1, iy + 4, iz + 1, ix + 3, iy + 5, iz + 3, Blocks.leaves, 0);
            set(ix + 2, iy + 6, iz + 2, Blocks.leaves);
            flow(ix + 4, iy, iz + 2, Blocks.water); // water spilling off the island

            // H: a cave under the corner of four chunks, with a lava and a water puddle, torches and ore.
            box(X - 20, G - 12, Z - 20, X - 9, G - 8, Z - 9, Blocks.air, 0);
            box(X - 20, G - 13, Z - 20, X - 17, G - 13, Z - 17, Blocks.lava, 0);
            box(X - 12, G - 13, Z - 12, X - 10, G - 13, Z - 10, Blocks.water, 0);
            set(X - 15, G - 12, Z - 15, Blocks.torch, 5);
            set(X - 9, G - 9, Z - 15, Blocks.torch, 1);
            box(X - 15, G - 13, Z - 19, X - 14, G - 13, Z - 18, Blocks.diamond_ore, 0);
            box(X - 2, G - 6, Z - 2, X + 2, G - 3, Z + 2, Blocks.air, 0); // pocket under the corner
            set(X, G - 6, Z, Blocks.glowstone);

            // I: models and special blocks.
            int mx = X + 16, mz = Z + 4;
            set(mx, G + 1, mz, Blocks.chest, 3);
            set(mx + 1, G + 1, mz, Blocks.chest, 3);
            set(mx + 3, G + 1, mz, Blocks.bed, 0);
            set(mx + 3, G + 1, mz + 1, Blocks.bed, 8);
            set(mx + 5, G + 1, mz, Blocks.wooden_door, 1);
            set(mx + 5, G + 2, mz, Blocks.wooden_door, 8);
            set(mx + 7, G + 1, mz, Blocks.cauldron, 3);
            set(mx + 8, G + 1, mz, Blocks.brewing_stand);
            set(mx + 9, G + 1, mz, Blocks.enchanting_table);
            set(mx + 10, G + 1, mz, Blocks.anvil);
            set(mx, G + 1, mz + 3, Blocks.cake);
            set(mx + 1, G + 1, mz + 3, Blocks.flower_pot, 1);
            set(mx + 2, G + 1, mz + 3, Blocks.hopper);
            set(mx + 3, G + 1, mz + 3, Blocks.end_portal_frame, 4);
            set(mx + 4, G + 1, mz + 3, Blocks.iron_block);
            set(mx + 4, G + 2, mz + 3, Blocks.beacon);
            set(mx + 6, G + 1, mz + 3, Blocks.cactus);
            set(mx + 6, G + 2, mz + 3, Blocks.cactus);
            set(mx + 7, G + 1, mz + 3, Blocks.trapdoor, 0);
            set(mx + 8, G + 1, mz + 3, Blocks.standing_sign, 6);
            if (w.getTileEntity(mx + 8, G + 1, mz + 3) instanceof TileEntitySign) {
                ((TileEntitySign) w.getTileEntity(mx + 8, G + 1, mz + 3)).signText[1] = "3D test";
            }
            set(mx + 9, G + 1, mz + 3, Blocks.carpet, 14);
            set(mx + 10, G + 1, mz + 3, Blocks.carpet, 4);
            // Rails with a curve, redstone wire with a branch.
            for (int i = 0; i < 5; i++) {
                set(mx + i, G + 1, mz + 6, Blocks.rail);
                set(mx + i, G + 1, mz + 8, Blocks.redstone_wire);
            }
            set(mx + 5, G + 1, mz + 6, Blocks.rail);
            set(mx + 5, G + 1, mz + 7, Blocks.rail);
            set(mx + 2, G + 1, mz + 9, Blocks.redstone_wire);
            set(mx + 5, G + 1, mz + 8, Blocks.redstone_torch);
            // Plants: wheat stages, flowers, tall grass, a wall with vines and ladders.
            for (int i = 0; i < 8; i++) {
                set(mx + i, G, mz + 11, Blocks.farmland, 7);
                set(mx + i, G + 1, mz + 11, Blocks.wheat, i);
                set(mx + i, G + 1, mz + 13, i % 2 == 0 ? Blocks.red_flower : Blocks.tallgrass, i % 2 == 0 ? i : 1);
                set(mx + i, G + 1, mz + 14, Blocks.double_plant, i % 6);
                set(mx + i, G + 2, mz + 14, Blocks.double_plant, 8);
            }
            box(mx, G + 1, mz + 17, mx + 6, G + 5, mz + 17, Blocks.cobblestone, 0);
            for (int y = G + 1; y <= G + 5; y++) {
                set(mx + 1, y, mz + 16, Blocks.ladder, 2);
                set(mx + 3, y, mz + 16, Blocks.vine, 4);
                set(mx + 5, y, mz + 16, Blocks.torch, 4);
            }
            // Snow layers of every height over grass, snow on top of a wall.
            for (int i = 0; i < 8; i++) {
                set(mx + i, G + 1, mz - 3, Blocks.snow_layer, i);
            }
            set(mx + 9, G + 1, mz - 3, Blocks.snow);
            // L: a tall wool pillar for the cut and height.
            for (int y = G + 1; y < G + 40; y++) {
                set(X + 20, y, Z - 12, Blocks.wool, (y - G) & 15);
            }
        }
    }
}
