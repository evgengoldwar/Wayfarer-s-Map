package wfmlab;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.init.Blocks;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.IChunkProvider;

import WayFarMap.client.map.iso.BlockStore;
import WayFarMap.client.map.iso.ChunkBlocks;
import WayFarMap.client.map.iso.FreeView;

/** Loaded alongside Sweep in the isolated client only. Does not draw, log, serialize, or mutate the live world. */
public final class Interop {
    private static final String ISO = "WayFarMap.client.map.iso.";
    private static final String FLOWER = "vazkii.botania.common.block.BlockFloatingSpecialFlower";
    private static final String CASE = "li.cil.oc.common.tileentity.Case";
    private static final int X = 8, Y = 64, Z = 8, MIN_Y = Y - 1, MAX_Y = Y + 2;
    private static final int LIGHT = (11 << 24) | (7 << 20);
    private static final int EXPECTED = (11 << 20) | (7 << 4);
    private static final int FLOWER_NPE = -2;

    private Interop() {}

    /** One lever-light control and a read-only observation. Safe to pass the result to Sweep.event. */
    public static String run() {
        Minecraft mc = Minecraft.func_71410_x();
        if (mc == null || !mc.func_152345_ab()) return "interop=wrong-thread";
        String result;
        try {
            result = botania();
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof VirtualMachineError) throw (VirtualMachineError) cause;
            if (cause instanceof ThreadDeath) throw (ThreadDeath) cause;
            result = "botania=invocation-error";
        } catch (ReflectiveOperationException e) {
            result = "botania=api-mismatch";
        } catch (LinkageError e) {
            result = "botania=linkage-error";
        } catch (RuntimeException e) {
            result = "botania=unexpected-error";
        }
        return result + " " + observe();
    }

    /** Optional second observation after ordinary map work. Does not repeat the lighting control. */
    public static String observe() {
        Minecraft mc = Minecraft.func_71410_x();
        if (mc == null || !mc.func_152345_ab()) return "interop=wrong-thread";
        String cases;
        try {
            cases = cases(mc);
        } catch (RuntimeException | LinkageError e) {
            cases = "oc=unavailable";
        }
        try {
            Object view = FreeView.INSTANCE;
            Object session = field(view, "session");
            Set<?> broken = (Set<?>) field(session, "broken");
            return cases + " leverBroken=" + (broken.contains(Blocks.field_150442_at) ? 1 : 0);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return cases + " leverBroken=unknown";
        }
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static Class<?> iso(String name) throws ClassNotFoundException {
        return Class.forName(ISO + name, false, ChunkBlocks.class.getClassLoader());
    }

    private static Block flower() throws ReflectiveOperationException {
        Block b = Block.func_149684_b("Botania:floatingSpecialFlower");
        if (b == null || !FLOWER.equals(b.getClass().getName())) {
            // The namespace can differ between packs. Use the actual registered singleton.
            Class<?> mod = Class.forName("vazkii.botania.common.block.ModBlocks", false, ChunkBlocks.class.getClassLoader());
            Field f = mod.getDeclaredField("floatingSpecialFlower");
            f.setAccessible(true);
            b = (Block) f.get(null);
        }
        return b;
    }

    private static int id(Block block) {
        int n = Block.func_149682_b(block);
        if (n <= 0 || n > 65535 || Block.func_149729_e(n) != block) throw new IllegalStateException();
        return n;
    }

    /** Every possible neighbour is inside this one preset chunk. No backing store or world is attached. */
    private static IBlockAccess snapshot(Block lever, Block flower) throws ReflectiveOperationException {
        int[] cells = new int[(MAX_Y - MIN_Y + 1) * 256];
        Arrays.fill(cells, LIGHT);
        // ChunkBlocks raises skylight along open columns. The roof keeps the recorded 11/7 sample exact.
        int stone = id(Blocks.field_150348_b);
        Arrays.fill(cells, (MAX_Y - MIN_Y) * 256, cells.length, stone);
        cells[ChunkBlocks.index(X, Y - 1, Z, MIN_Y)] = stone;
        cells[ChunkBlocks.index(X, Y, Z, MIN_Y)] = id(lever) | (5 << 16) | LIGHT;
        cells[ChunkBlocks.index(X + 1, Y, Z, MIN_Y)] = id(flower) | LIGHT;
        ChunkBlocks chunk = new ChunkBlocks(MIN_Y, MAX_Y, cells, new int[256], new int[256], new int[256]);
        Class<?> type = iso("FreeAccess");
        Constructor<?> ctor = type.getDeclaredConstructor(BlockStore.class);
        ctor.setAccessible(true);
        IBlockAccess original = (IBlockAccess) ctor.newInstance((Object) null);
        Method preset = type.getDeclaredMethod("preset", int.class, int.class, ChunkBlocks.class);
        preset.setAccessible(true);
        preset.invoke(original, 0, 0, chunk);
        return original;
    }

    private static boolean intact(IBlockAccess a, Block lever, Block flower) throws ReflectiveOperationException {
        return field(a, "live") == null && a.func_147439_a(X,Y,Z) == lever && a.func_72805_g(X,Y,Z) == 5
            && a.func_147439_a(X+1,Y,Z) == flower && a.func_147438_o(X+1,Y,Z) == null
            && a.func_72802_i(X+1,Y,Z,0) == EXPECTED;
    }

    /** The same vanilla virtual call reached by the lever's ambient-occlusion renderer. No tessellator or GL. */
    private static int brightness(Block lever, IBlockAccess access) {
        try {
            return lever.func_149677_c(access, X+1, Y, Z);
        } catch (NullPointerException e) {
            // An unrelated NPE (or an omitted fast-throw stack) cannot count as a reproduction.
            StackTraceElement[] frames = e.getStackTrace();
            if (frames.length > 0 && FLOWER.equals(frames[0].getClassName())
                && "getLightValue".equals(frames[0].getMethodName())) return FLOWER_NPE;
            throw e;
        }
    }

    private static String botania() throws ReflectiveOperationException {
        Block lever = Blocks.field_150442_at;
        Block flower = flower();
        if (flower == null || !FLOWER.equals(flower.getClass().getName())) return "botania=no-flower";
        IBlockAccess original = snapshot(lever, flower);
        if (!intact(original, lever, flower)) return "botania=invalid-snapshot";
        int raw = brightness(lever, original);
        Method select;
        try {
            select = iso("FreeViewSpecials").getDeclaredMethod("accessFor",
                IBlockAccess.class, Block.class, int.class, int.class, int.class);
        } catch (NoSuchMethodException oldVersion) {
            return raw == FLOWER_NPE ? "botania=flower-npe route=original" : "botania=unconfirmed route=original";
        }
        select.setAccessible(true);
        IBlockAccess effective = (IBlockAccess) select.invoke(null, original, lever, X, Y, Z);
        if (effective == null || effective.func_147439_a(X,Y,Z) != lever
            || effective.func_147438_o(X+1,Y,Z) != null) return "botania=invalid-view";
        int actual = effective == original ? raw : brightness(lever, effective);
        if (!intact(original, lever, flower)) return "botania=snapshot-changed";
        if (raw != FLOWER_NPE) return "botania=unconfirmed route=accessFor";
        if (actual == FLOWER_NPE) return "botania=flower-npe route=accessFor";
        return "botania=" + (actual == EXPECTED ? "ok" : "wrong-light")
            + " route=accessFor raw=flower-npe light=" + Integer.toHexString(actual);
    }

    /** Read actual loaded maps only. Never invoke Case methods, create a TE or touch description packets. */
    private static String cases(Minecraft mc) {
        WorldClient world = mc.field_71441_e;
        if (world == null || mc.field_71439_g == null || !mc.func_71356_B() || mc.func_71401_C() == null
            || !mc.func_71401_C().func_71270_I().matches("WFM-Load[23]?")
            || world.field_73011_w.field_76574_g != 0
            || Math.abs(mc.field_71439_g.field_70165_t + 360.5) > 16
            || Math.abs(mc.field_71439_g.field_70161_v - 280.5) > 16) return "oc=outside";
        IChunkProvider provider = world.func_72863_F();
        if (!(provider instanceof ChunkProviderClient)) return "oc=unknown-provider";
        int loaded = 0, count = 0;
        // ChunkProviderClient.chunkExists() can report true even for the blank sentinel.
        for (int x = -25; x <= -21; x++) for (int z = 15; z <= 19; z++) {
            Chunk chunk = provider.func_73154_d(x,z);
            if (chunk == null || chunk instanceof EmptyChunk || !chunk.field_76636_d
                || chunk.field_76635_g != x || chunk.field_76647_h != z || chunk.field_76637_e != world) continue;
            loaded++;
            for (Object te : chunk.field_150816_i.values()) {
                if (te != null && CASE.equals(te.getClass().getName())) count++;
            }
        }
        return "ocCases=" + count + " ocChunks=" + loaded;
    }
}
