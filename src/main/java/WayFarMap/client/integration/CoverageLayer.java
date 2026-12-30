package WayFarMap.client.integration;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import WayFarMap.client.ClientJson;
import WayFarMap.client.map.MapManager;
import cpw.mods.fml.common.gameevent.TickEvent;

/** World lifetime, scanner bookkeeping and delayed JSON saves shared by the five coverage layers. */
abstract class CoverageLayer<P extends CoverageLayer.Point> implements MachineScanner.Layer {

    static class Point {

        final int kind, x, y, z;

        Point(int kind, int x, int y, int z) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private static final long SAVE_DELAY_MS = 5000;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
        .create();

    private final String fileName;
    private final Mods.Addon addon;
    private final BooleanSupplier available;
    private final ExecutorService writer;
    private File worldDirectory;
    private ClientJson store;
    private boolean inWorld, dirty;
    private long dirtySince;

    /** Dimension to packed position to the point learned from the client or server. */
    final Map<Integer, Map<Long, P>> seen = new HashMap<>();
    final Set<Long> present = new HashSet<>();

    CoverageLayer(String fileName, String threadName, Mods.Addon addon, BooleanSupplier available) {
        this.fileName = fileName;
        this.addon = addon;
        this.available = available;
        writer = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, threadName);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** The concrete layer keeps its own public Forge subscriber and message type. */
    final void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !available.getAsBoolean()) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) {
            if (inWorld) {
                inWorld = false;
                saveNow();
                seen.clear();
                clearSession();
                worldDirectory = null;
                store = null;
            }
            return;
        }
        inWorld = true;
        File directory = MapManager.INSTANCE.getWorldDirectory();
        if (directory != null && !directory.equals(worldDirectory)) {
            saveNow();
            seen.clear();
            dirty = false;
            worldDirectory = directory;
            store = new ClientJson(new File(directory, fileName));
        }
        // Keep incoming updates in the inbox until the previous session's last snapshot has been read.
        if (store != null && store.awaitingWrite()) return;
        if (store != null && store.shouldRead()) {
            seen.clear();
            load(store);
            dirty = false;
        }
        if (store != null && store.writeFailed()) markDirty();
        update(mc);
        if (dirty && System.currentTimeMillis() - dirtySince > SAVE_DELAY_MS) {
            saveNow();
        }
    }

    abstract void clearSession();

    abstract void update(Minecraft mc);

    abstract void load(ClientJson store);

    abstract Object snapshot();

    final void markDirty() {
        if (!dirty) {
            dirty = true;
            dirtySince = System.currentTimeMillis();
        }
    }

    private void saveNow() {
        if (!dirty || store == null || !store.writable()) {
            return;
        }
        store.saveAsync(writer, GSON.toJson(snapshot()));
        dirty = false;
    }

    @Override
    public final Mods.Addon addon() {
        return addon;
    }

    @Override
    public final boolean scans() {
        return inWorld && store != null && store.writable() && available.getAsBoolean();
    }

    @Override
    public void sweepStart() {
        present.clear();
    }

    /** Only forget a point when its chunk is loaded and the machine has actually gone. */
    @Override
    public void sweepEnd(World world, int dimension) {
        Map<Long, P> points = seen.get(dimension);
        if (points == null) {
            return;
        }
        for (Iterator<Map.Entry<Long, P>> it = points.entrySet()
            .iterator(); it.hasNext();) {
            Map.Entry<Long, P> entry = it.next();
            P point = entry.getValue();
            if (!present.contains(entry.getKey()) && isLoaded(world, point.x, point.z) && missing(world, point)) {
                it.remove();
                markDirty();
            }
        }
    }

    abstract boolean missing(World world, P point);

    private static boolean isLoaded(World world, int x, int z) {
        Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        return !(chunk instanceof EmptyChunk) && chunk.isChunkLoaded;
    }

    final P seenAt(int dimension, int kind, int x, int y, int z) {
        Map<Long, P> points = seen.computeIfAbsent(dimension, d -> new HashMap<>());
        long key = pack(x, y, z);
        P point = points.get(key);
        if (point == null || point.kind != kind) {
            point = createPoint(kind, x, y, z);
            points.put(key, point);
            markDirty();
        }
        return point;
    }

    abstract P createPoint(int kind, int x, int y, int z);

    static long pack(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | y & 0xFFF;
    }
}
