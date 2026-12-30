package WayFarMap.client;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.init.Blocks;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.MapRegion;

/** Instrument only the disposable client containing our known wfall profile, never a regular launch. */
final class WorldRoundTrip {
    static final String ACCOUNT = "wayfarmap/singleplayer/wfall/player-31c4910d-9b69-4725-8969-9ed53ac8a7dc";
    static final String WORLD = "saves/wfall/level.dat";
    static int stage, ticks, generation, endAt;
    static long started;
    static List<Future<?>> saves;
    static File account, image;
    static void require(boolean value, String what) throws IOException {
        if (!value) throw new IOException("Round trip assertion: " + what);
    }

    static void verify(MapRegion r, int expected, String kind) throws Exception {
        require(r != null, "region not loaded " + kind);
        int color = r.getPixel(464, 464);
        int mark = r.getPixel(3, 3);
        System.out.printf("[WORLD-CHECK] %s gen=%d stone=%08X marker=%08X extra=%d light=%d time=%d team=%b%n",
            kind, expected, color, mark, r.getExtra(3, 3), r.getLight(3, 3), r.getChunkTime(0, 0), r.isFromTeammate(0, 0));
        require(color == 0xff848484, "original stone pixel");
        if (expected == 0) require(mark == 0, "empty far corner");
        else require(mark == (0xff331100 | expected) && r.getExtra(3, 3) == (70 + expected)
            && r.getLight(3, 3) == expected + 3 && r.getChunkTime(0, 0) == 234567L + expected
            && r.isFromTeammate(0, 0) == (expected % 2 != 0), "incomplete generation " + expected);
    }
    static void tick() {
        if (stage < 0) return;
        Minecraft mc = Minecraft.getMinecraft();
        try {
            if (++ticks > 2400) throw new IOException("Timeout stage " + stage + " screen " + mc.currentScreen);
            if (stage == 0) {
                if (ticks < 35 || mc.currentScreen == null || mc.theWorld != null) return;
                File marker = new File(mc.mcDataDir, ".isolated-wfm-probe");
                require(marker.isFile(), "isolation marker");
                List<String> plan = Files.readAllLines(marker.toPath(), StandardCharsets.UTF_8);
                require("wfall-1234-from-metaref".equals(plan.get(0)), "source profile");
                generation = Integer.parseInt(plan.get(1));
                endAt = Integer.parseInt(plan.get(2));
                require(generation >= 0 && generation < endAt && endAt <= 4, "generation range");
                account = new File(mc.mcDataDir, ACCOUNT);
                image = new File(account, "dim0/r.3.3.png");
                require(image.isFile() && new File(mc.mcDataDir, WORLD).isFile(), "missing source");
                stage = 1;
            }
            if (stage == 1) {
                if (mc.theWorld != null || ticks < 5) return;
                require(new File(mc.mcDataDir, WORLD).isFile(), "world no longer present");
                verify(MapRegion.read(image, 3, 3), generation, "before");
                started = System.nanoTime();
                ticks = 0;
                stage = 2;
                System.out.println("[WORLD-CHECK] launch gen=" + generation);
                mc.launchIntegratedServer("wfall", "wfall", null);
                return;
            }
            if (stage == 2) {
                if (mc.theWorld == null || mc.thePlayer == null || ticks < 100) return;
                MapManager manager = MapManager.INSTANCE;
                MapDimension surface = manager.getSurfaceMap();
                if (surface == null || manager.getWorldDirectory() == null) return;
                require(mc.isSingleplayer() && "wfall".equals(mc.getIntegratedServer().getFolderName()), "server profile");
                require(account.getCanonicalFile().equals(manager.getWorldDirectory().getCanonicalFile()), "account path");
                require(mc.thePlayer.dimension == 0, "dimension");
                if (mc.theWorld.getBlock(2000, 64, 2000) != Blocks.stone) {
                    if (ticks >= 600) throw new IOException("The original test stone is absent");
                    return;
                }
                MapRegion region = surface.getRegion(3, 3, false);
                verify(region, generation, "live");
                System.out.println("[WORLD-CHECK] readyMs=" + (System.nanoTime() - started) / 1000000L
                    + " loadedExistingStone=true account=true dim=0");
                // Remote corner of the original map region, outside the player's simulation distance.
                generation++;
                region.setPixel(3, 3, 0xff331100 | generation, 70 + generation);
                region.setLight(3, 3, generation + 3);
                region.setChunkTime(0, 0, 234567L + generation, generation % 2 != 0);
                saves = manager.saveAll();
                ticks = 0;
                stage = 3;
                return;
            }
            if (stage == 3) {
                for (Future<?> future : saves) {
                    if (!future.isDone()) return;
                    future.get(1, TimeUnit.SECONDS);
                }
                verify(MapRegion.read(image, 3, 3), generation, "saved");
                System.out.println("[WORLD-CHECK] saved gen=" + generation + " futures=" + saves.size());
                stage = 4;
                ticks = 0;
                mc.theWorld.sendQuittingDisconnectingPacket();
                mc.loadWorld(null);
                mc.displayGuiScreen(new GuiMainMenu());
                return;
            }
            if (stage == 4 && mc.theWorld == null && ticks >= 5) {
                verify(MapRegion.read(image, 3, 3), generation, "unloaded");
                System.out.println("[WORLD-CHECK] PASS gen=" + generation + " unloadMs=" + (System.nanoTime() - started) / 1000000L);
                if (generation == endAt) {
                    stage = -1;
                    mc.shutdown();
                } else {
                    stage = 1;
                }
            }
        } catch (Exception | AssertionError error) {
            System.out.println("[WORLD-CHECK] FAIL stage=" + stage + " " + error);
            error.printStackTrace();
            stage = -1;
            mc.shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        verify(MapRegion.read(new File(root, ACCOUNT + "/dim0/r.3.3.png"), 3, 3), Integer.parseInt(args[1]), "external");
    }
}
