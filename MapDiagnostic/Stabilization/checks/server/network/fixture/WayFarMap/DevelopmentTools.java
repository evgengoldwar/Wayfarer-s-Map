package WayFarMap;

import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.MapRegion;
import WayFarMap.client.map.TeamMapClient;
import WayFarMap.share.ChunkRecord;
import WayFarMap.share.ShareNetwork;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiDisconnected;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.network.NetworkManager;

/** Isolated runClient25 probe. It never writes to the network or consumes network messages. */
public final class DevelopmentTools implements Development {
    private static final String ROLE = System.getProperty("net.probe.role", "");
    private static final int COL = "one".equals(ROLE) ? -12 : 12;
    private static final int ROW = 7;
    private static final boolean FRESH_READER = "restore".equals(ROLE);
    private final Set<String> marks = new HashSet<>();
    private boolean closing;
    private int closingTicks;
    private long receipt, liveReceipt;
    private File notes;
    private File account;

    public void preInit(File game) {}
    public void serverStarting(FMLServerStartingEvent event) {}
    public void step(String what, int cx, int cz, String detail) {}
    public void stepArea(String what, int cx, int cz, int size) {}

    public void clientInit() {
        if (!ROLE.matches("one|two|restore")) throw new IllegalStateException("Test profile required");
        Config.updateCheck = 0;
        notes = new File(Minecraft.getMinecraft().mcDataDir, "probe");
        if (!notes.isDirectory()) throw new IllegalStateException("Missing test control directory");
        FMLCommonHandler.instance().bus().register(this);
        mark("initialized");
    }

    private void mark(String state) {
        if (marks.add(state)) {
            System.out.println("NETTEST " + ROLE + " " + state);
            try {
                Files.createFile(new File(notes, state).toPath());
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static int pixel(int rx, int x, int z) {
        return (rx < 0 ? 0xFFA30000 : 0xFF3C0000) | (x << 8) | z;
    }

    private static boolean contains(ShareNetwork.Chunks message, int rx) {
        if (message.dimension != 0) return false;
        for (ChunkRecord r : message.records) {
            if (r.layer != -1 || r.chunkX != rx * 32 || r.chunkZ != ROW * 32) continue;
            for (int i = 0; i < 256; i++)
                if (r.colors[i] != pixel(rx, i & 15, i >> 4) || (r.extra[i] & 255) != 83) return false;
            return true;
        }
        return false;
    }

    private static boolean matches(MapRegion region, int rx) {
        if (region == null || !region.isFromTeammate(0, 0) || region.getChunkTime(0, 0) <= 0) return false;
        for (int z = 0; z < 16; ++z) for (int x = 0; x < 16; ++x)
            if (region.getPixel(x,z) != pixel(rx,x,z) || region.getExtra(x,z) != 83) return false;
        return true;
    }

    private void prepare(Minecraft mc) throws Exception {
        NetworkManager net = mc.getNetHandler().getNetworkManager();
        InetSocketAddress peer = (InetSocketAddress) net.getSocketAddress();
        if (net.isLocalChannel() || peer.getPort() != 25684 || !"127.0.0.1".equals(peer.getAddress().getHostAddress()))
            throw new IllegalStateException("Unexpected remote address");
        if (!("one".equals(ROLE) ? "MapAuditOne" : "MapAuditTwo").equals(mc.thePlayer.getCommandSenderName()))
            throw new IllegalStateException("Unexpected player");
        mark("loopback");
        File folder = MapManager.INSTANCE.getWorldDirectory();
        if (folder == null) return;
        if (!folder.getCanonicalFile().toPath().startsWith(mc.mcDataDir.getCanonicalFile().toPath()))
            throw new IllegalStateException("Unexpected account path");
        account = folder;
        File dim = new File(account, "dim0");
        if (MapRegion.getFile(dim, COL, ROW).exists() || MapRegion.getFile(dim, -COL, ROW).exists())
            throw new IllegalStateException("Preexisting data in fresh test account");
        if (FRESH_READER) {
            mark("empty");
            return;
        }
        if (TeamMapClient.INSTANCE.isActive()) throw new IllegalStateException("Late fixture");
        MapRegion region = new MapRegion(COL, ROW);
        for (int z = 0; z < 16; ++z) for (int x = 0; x < 16; ++x)
            region.setPixel(x, z, pixel(COL,x,z), 83);
        region.setChunkTime(0,0,System.currentTimeMillis() - 2500);
        MapRegion.write(MapRegion.getFile(dim, COL, ROW), region.snapshotForSave(), new MapRegion.IoTrace());
        mark("seed");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void before(TickEvent.ClientTickEvent event) throws Exception {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (closing) {
            if (++closingTicks >= 12) mc.shutdown();
            return;
        }
        if (new File(notes, "stop").exists() || mc.currentScreen instanceof GuiDisconnected) {
            if (mc.currentScreen instanceof GuiDisconnected) mark("disconnected");
            closing = true;
            if (mc.theWorld != null) {
                mc.theWorld.sendQuittingDisconnectingPacket();
                mc.loadWorld(null);
                mc.displayGuiScreen(new GuiMainMenu());
            }
            mark("closing");
            return;
        }
        if (mc.thePlayer == null || mc.theWorld == null || mc.getNetHandler() == null) return;
        if (mc.currentScreen == null) mc.displayGuiScreen(new GuiIngameMenu());
        if (account == null) prepare(mc);
        for (Object m : (Iterable<?>) field(TeamMapClient.INSTANCE, "inbox")) {
            if (m instanceof ShareNetwork.Hello) {
                ShareNetwork.Hello hello = (ShareNetwork.Hello) m;
                if (hello.protocol == 6 && "everyone".equals(hello.mapGroup)) mark("hello6");
            }
            if (m instanceof ShareNetwork.UploadAck && receipt > 0 && ((ShareNetwork.UploadAck) m).receipt == receipt)
                mark("ack");
            if (m instanceof ShareNetwork.UploadAck && liveReceipt > 0 && ((ShareNetwork.UploadAck) m).receipt == liveReceipt)
                mark("liveAck");
            if (m instanceof ShareNetwork.Chunks) {
                ShareNetwork.Chunks chunks = (ShareNetwork.Chunks) m;
                if (contains(chunks,-COL)) mark("wire");
                if (FRESH_READER && contains(chunks,COL)) mark("wireSelf");
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void after(TickEvent.ClientTickEvent event) throws Exception {
        if (event.phase != TickEvent.Phase.END || account == null || closing) return;
        TeamMapClient client = TeamMapClient.INSTANCE;
        if (!client.isActive() || !Boolean.TRUE.equals(field(client,"confirmedUploads"))) return;
        mark("active");
        Map<?,?> live = (Map<?,?>) field(field(client,"live"),"pending");
        if (liveReceipt == 0) for (Object entry : live.values()) {
            ShareNetwork.Chunks part = (ShareNetwork.Chunks) field(entry,"packet");
            if (!part.backfill && part.receipt > 0 && !part.records.isEmpty()) {
                liveReceipt = part.receipt;
                mark("liveSent");
                break;
            }
        }
        if (liveReceipt != 0 && !live.containsKey(liveReceipt) && marks.contains("liveAck")) mark("liveConfirmed");
        if (!FRESH_READER) {
            Object upload = field(client,"backfill");
            if (upload != null) synchronized (upload) {
                Map<?,?> pending = (Map<?,?>) field(field(upload,"pending"),"pending");
                if (receipt == 0) for (Object entry : pending.values()) {
                    ShareNetwork.Chunks part = (ShareNetwork.Chunks) field(entry,"packet");
                    if (part.backfill && part.receipt > 0 && contains(part,COL)) {
                        receipt = part.receipt;
                        mark("sent");
                    }
                }
                if (receipt != 0 && !pending.containsKey(receipt) && marks.contains("ack")) mark("confirmed");
            }
            File cursor = new File(account,"team-everyone.v3.dat");
            if (!marks.contains("cursor") && cursor.isFile()) {
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(cursor.toPath())) { p.load(in); }
                if (Long.parseLong(p.getProperty("dim0.surface","0")) > 0) mark("cursor");
            }
        }
        if (MapManager.INSTANCE.getSurfaceMap() == null) return;
        if (matches(MapManager.INSTANCE.getSurfaceMap().getLoadedRegion(-COL,ROW), -COL)) mark("applied");
        if (FRESH_READER && matches(MapManager.INSTANCE.getSurfaceMap().getLoadedRegion(COL,ROW),COL)) mark("appliedSelf");
    }
}
