package WayFarMap.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.ForgeDirection;

import cpw.mods.fml.common.Loader;

/**
 * The multiblocks of GTNH's mods that StructureLib knows nothing of (GregTech's, Railcraft's ovens and boilers,
 * Botania's, Blood Magic's altar and the rest StructureLib builds are found through it in {@link Multiblocks}): each
 * built here as its mod's own code checks it, read from the mods themselves. Where a mod builds or forms its structure
 * itself (Railcraft's patterns, Thaumcraft's wand forming, Draconic Evolution's energy core) that code is called; the
 * rest are placed block by block. Every mod is reached by reflection: none of them is needed to build or run this.
 * <p>
 * Each builder places its multiblock with its controller (or the block named as such) at x y z, its front to the north
 * and the rest of it south, up and to the sides, as a player standing north of it would build it; it returns what it
 * found of the structure being whole (formed, or why not), empty if the mod forms it later by itself.
 */
final class ModMultiblocks {

    private ModMultiblocks() {}

    /** A multiblock built here: whose it is, its name, the block that controls it and how it is built. */
    static final class Recipe {

        /** The mod it is listed and chosen under: its controller's mod. */
        final String mod;
        /** Its name, for the log, the layout and the shots' names. */
        final String name;
        /** Its controller's kind ({@code mod:block@meta}): chosen with it in the block lists. */
        final String controller;
        final Builder builder;

        Recipe(String mod, String name, String controller, Builder builder) {
            this.mod = mod;
            this.name = name;
            this.controller = controller;
            this.builder = builder;
        }

        /** Its controller as an item stack, if the block has an item; null otherwise. */
        ItemStack stack() {
            int at = controller.lastIndexOf('@');
            Object item = Item.itemRegistry.getObject(at < 0 ? controller : controller.substring(0, at));
            if (!(item instanceof Item)) {
                return null;
            }
            return new ItemStack((Item) item, 1, at < 0 ? 0 : Integer.parseInt(controller.substring(at + 1)));
        }
    }

    interface Builder {

        String build(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception;
    }

    private static List<Recipe> all;

    /** Every multiblock built here whose mod is there, in the order they are tried. */
    static synchronized List<Recipe> all() {
        if (all == null) {
            List<Recipe> r = new ArrayList<>();
            try {
                add(r);
            } catch (Throwable t) {
                System.out.println("[wayfarmap allblocks] mod multiblocks: listing them failed: " + t);
            }
            all = r;
            System.out.println("[wayfarmap allblocks] mod multiblocks: " + r.size() + " not known to StructureLib");
        }
        return all;
    }

    private static void add(List<Recipe> r) {
        if (Loader.isModLoaded("TConstruct")) {
            r.add(
                new Recipe(
                    "TConstruct",
                    "Smeltery",
                    "TConstruct:Smeltery@0",
                    (w, f, x, y, z) -> smeltery(w, f, x, y, z, "TConstruct:Smeltery", "TConstruct:LavaTank")));
            if (block("TConstruct:SmelteryNether") != null) {
                r.add(
                    new Recipe(
                        "TConstruct",
                        "Nether Smeltery",
                        "TConstruct:SmelteryNether@0",
                        (w, f, x, y, z) -> smeltery(
                            w,
                            f,
                            x,
                            y,
                            z,
                            "TConstruct:SmelteryNether",
                            "TConstruct:LavaTankNether")));
            }
        }
        if (Loader.isModLoaded("IC2")) {
            r.add(new Recipe("IC2", "Nuclear Reactor", "IC2:blockGenerator@5", ModMultiblocks::reactor));
        }
        if (Loader.isModLoaded("Forestry")) {
            r.add(new Recipe("Forestry", "Alveary", "Forestry:alveary@0", (w, f, x, y, z) -> alveary(w, x, y, z, false)));
            r.add(new Recipe("Forestry", "Multifarm", "Forestry:ffarm@0", ModMultiblocks::farm));
            if (block("ExtraBees:alveary") != null) {
                r.add(
                    new Recipe(
                        "ExtraBees",
                        "Alveary with Extra Bees parts",
                        "ExtraBees:alveary@0",
                        (w, f, x, y, z) -> alveary(w, x, y, z, true)));
            }
        }
        if (Loader.isModLoaded("Railcraft")) {
            String[] names = { "Iron Tank", "Steel Tank" };
            int[] walls = { 0, 13 };
            for (int i = 0; i < 2; i++) {
                int wall = walls[i];
                r.add(
                    new Recipe(
                        "Railcraft",
                        names[i],
                        "Railcraft:machine.beta@" + wall,
                        (w, f, x, y, z) -> railcraftTank(w, x, y, z, "Railcraft:machine.beta", wall)));
            }
            // GTNH's tanks of further metals: wall, gauge and valve each, five of them.
            if (block("Railcraft:machine.zeta") != null) {
                for (int t = 0; t < 5; t++) {
                    int wall = t * 3;
                    r.add(
                        new Recipe(
                            "Railcraft",
                            "Tank " + (t + 1) + " (machine.zeta)",
                            "Railcraft:machine.zeta@" + wall,
                            (w, f, x, y, z) -> railcraftTank(w, x, y, z, "Railcraft:machine.zeta", wall)));
                }
            }
        }
        if (Loader.isModLoaded("Thaumcraft")) {
            r.add(
                new Recipe(
                    "Thaumcraft",
                    "Infernal Furnace",
                    "Thaumcraft:blockArcaneFurnace@0",
                    ModMultiblocks::infernalFurnace));
            r.add(
                new Recipe("Thaumcraft", "Infusion Altar", "Thaumcraft:blockStoneDevice@2", ModMultiblocks::infusion));
            r.add(
                new Recipe("Thaumcraft", "Thaumatorium", "Thaumcraft:blockMetalDevice@10", ModMultiblocks::thaumatorium));
            r.add(
                new Recipe(
                    "Thaumcraft",
                    "Advanced Alchemical Furnace",
                    "Thaumcraft:blockAlchemyFurnace@0",
                    ModMultiblocks::alchemyFurnace));
        }
        if (Loader.isModLoaded("DraconicEvolution")) {
            for (int t = 0; t <= 6; t++) {
                int tier = t;
                r.add(
                    new Recipe(
                        "DraconicEvolution",
                        "Energy Core tier " + (t + 1),
                        "DraconicEvolution:energyStorageCore@0",
                        (w, f, x, y, z) -> energyCore(w, x, y, z, tier)));
            }
            r.add(
                new Recipe(
                    "DraconicEvolution",
                    "Draconic Reactor",
                    "DraconicEvolution:reactorCore@0",
                    ModMultiblocks::draconicReactor));
        }
        if (Loader.isModLoaded("SGCraft")) {
            r.add(new Recipe("SGCraft", "Stargate", "SGCraft:stargateBase@0", ModMultiblocks::stargate));
        }
        if (Loader.isModLoaded("witchery")) {
            r.add(new Recipe("witchery", "Altar", "witchery:altar@0", ModMultiblocks::witcheryAltar));
        }
        if (Loader.isModLoaded("GalacticraftCore")) {
            r.add(
                new Recipe(
                    "GalacticraftCore",
                    "Rocket Launch Pad",
                    "GalacticraftCore:tile.landingPad@0",
                    (w, f, x, y, z) -> pad(w, x, y, z, 0)));
            r.add(
                new Recipe(
                    "GalacticraftCore",
                    "Cargo Pad",
                    "GalacticraftCore:tile.landingPad@1",
                    (w, f, x, y, z) -> pad(w, x, y, z, 1)));
        }
        if (Loader.isModLoaded("appliedenergistics2")) {
            r.add(
                new Recipe(
                    "appliedenergistics2",
                    "Quantum Network Bridge",
                    "appliedenergistics2:tile.BlockQuantumLinkChamber@0",
                    ModMultiblocks::quantumBridge));
            r.add(
                new Recipe(
                    "appliedenergistics2",
                    "Crafting CPU",
                    "appliedenergistics2:tile.BlockCraftingStorage@0",
                    ModMultiblocks::craftingCpu));
        }
    }

    // ---------------------------------------------------------------- the builders

    /**
     * TConstruct's smeltery: three by three inside, two high, a floor of seared bricks under the inside, the walls
     * round it (no corners), a drain and a tank in the side walls, the controller in the front wall facing north. The
     * controller checks itself at once: if it faced another way, every way is tried.
     */
    private static String smeltery(WorldServer w, FakePlayer fake, int x, int y, int z, String smeltery, String tank)
        throws Exception {
        Block s = need(smeltery), t = need(tank);
        for (int i = -1; i <= 1; i++) {
            for (int k = 1; k <= 3; k++) {
                w.setBlock(x + i, y - 1, z + k, s, 2, 3);
            }
        }
        for (int j = 0; j <= 1; j++) {
            for (int i = -1; i <= 1; i++) {
                if (j > 0 || i != 0) {
                    w.setBlock(x + i, y + j, z, s, 2, 3);
                }
                w.setBlock(x + i, y + j, z + 4, s, 2, 3);
            }
            for (int k = 1; k <= 3; k++) {
                w.setBlock(x - 2, y + j, z + k, s, j == 0 && k == 2 ? 1 : 2, 3); // the drain, west
                if (j == 0 && k == 2) {
                    w.setBlock(x + 2, y, z + k, t, 0, 3); // a tank, east
                } else {
                    w.setBlock(x + 2, y + j, z + k, s, 2, 3);
                }
            }
        }
        AllBlocksTest.place(w, fake, new ItemStack(s, 1, 0), x, y, z, 0);
        TileEntity te = w.getTileEntity(x, y, z);
        if (te == null) {
            return "no controller";
        }
        call(te, "checkValidPlacement");
        if (Boolean.TRUE.equals(get(te, "validStructure"))) {
            return "formed";
        }
        for (int d = 2; d <= 5; d++) {
            call(te, "setDirection", d);
            call(te, "checkValidPlacement");
            if (Boolean.TRUE.equals(get(te, "validStructure"))) {
                return "formed facing " + ForgeDirection.getOrientation(d);
            }
        }
        return "NOT FORMED";
    }

    /** IC2's nuclear reactor: the reactor with a reactor chamber on each of its six sides. */
    private static String reactor(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block g = need("IC2:blockGenerator"), c = need("IC2:blockReactorChamber");
        AllBlocksTest.place(w, fake, new ItemStack(g, 1, 5), x, y, z, 0);
        for (ForgeDirection d : ForgeDirection.VALID_DIRECTIONS) {
            w.setBlock(x + d.offsetX, y + d.offsetY, z + d.offsetZ, c, 0, 3);
        }
        return "";
    }

    /**
     * Forestry's alveary, as its controller checks it: three by three by three of alveary blocks, plain on top and
     * inside, wooden slabs on top. Below the top, a fan and a heater in front; with Extra Bees, its parts round the
     * sides as well. The alveary forms by itself a tick later.
     */
    private static String alveary(WorldServer w, int x, int y, int z, boolean extraBees) throws Exception {
        Block a = need("Forestry:alveary"), slab = Blocks.wooden_slab;
        Block eb = extraBees ? need("ExtraBees:alveary") : null;
        for (int i = -1; i <= 1; i++) {
            for (int k = 0; k <= 2; k++) {
                for (int j = 0; j <= 2; j++) {
                    w.setBlock(x + i, y + j, z + k, a, 0, 3);
                }
                w.setBlock(x + i, y + 3, z + k, slab, 0, 3);
            }
        }
        w.setBlock(x - 1, y, z, a, 3, 3); // fan
        w.setBlock(x + 1, y, z, a, 4, 3); // heater
        if (eb != null) {
            // Extra Bees' parts (mutator, frame housing, rain shield, lighting, stimulator, hatchery, transmission)
            // on the sides and back, below the top.
            int[][] at = { { -1, 0, 1 }, { -1, 1, 1 }, { 1, 0, 1 }, { 1, 1, 1 }, { 0, 0, 2 }, { 0, 1, 2 }, { 0, 1, 0 } };
            for (int m = 0; m < at.length; m++) {
                w.setBlock(x + at[m][0], y + at[m][1], z + at[m][2], eb, m, 3);
            }
        }
        return "";
    }

    /**
     * Forestry's multifarm, as its controller checks it: three by three, four high, the third layer plain, plain
     * inside, a gearbox; a control, a hatch and a valve too.
     */
    private static String farm(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block b = need("Forestry:ffarm");
        for (int i = -1; i <= 1; i++) {
            for (int k = 0; k <= 2; k++) {
                for (int j = 0; j <= 3; j++) {
                    w.setBlock(x + i, y + j, z + k, b, 0, 3);
                }
            }
        }
        w.setBlock(x, y + 1, z, b, 5, 3); // control
        w.setBlock(x - 1, y + 1, z + 1, b, 2, 3); // gearbox
        w.setBlock(x + 1, y + 1, z + 1, b, 3, 3); // hatch
        w.setBlock(x, y + 1, z + 2, b, 4, 3); // valve
        return "";
    }

    /**
     * A Railcraft tank, built by Railcraft from its own smallest pattern: walls where the pattern has them, gauges
     * (the wall's meta + 1) up the middle of the sides. The tank forms by itself once its blocks tick.
     */
    private static String railcraftTank(WorldServer w, int x, int y, int z, String id, int wall) throws Exception {
        Block b = need(id);
        w.setBlock(x, y, z, b, wall, 3);
        TileEntity te = w.getTileEntity(x, y, z);
        Object patterns = te == null ? null : get(te, "patterns");
        if (!(patterns instanceof List) || ((List<?>) patterns).isEmpty()) {
            return "NO PATTERNS";
        }
        Object smallest = null;
        int volume = Integer.MAX_VALUE;
        for (Object p : (List<?>) patterns) {
            int v = (int) call(p, "getPatternWidthX") * (int) call(p, "getPatternHeight")
                * (int) call(p, "getPatternWidthZ");
            if (v < volume) {
                volume = v;
                smallest = p;
            }
        }
        // Every mark but outside and air is a wall; the marks found go to the log.
        char[][][] map = (char[][][]) get(smallest, "pattern");
        TreeSet<Character> marks = new TreeSet<>();
        for (char[][] a : map) {
            for (char[] b2 : a) {
                for (char c : b2) {
                    marks.add(c);
                }
            }
        }
        Map<Character, Integer> metas = new HashMap<>();
        for (char c : marks) {
            if (c != 'O' && c != 'A') {
                metas.put(c, wall);
            }
        }
        w.setBlockToAir(x, y, z);
        call(smallest, "placeStructure", w, x, y, z, b, metas);
        return "pattern " + call(smallest, "getPatternWidthX")
            + "x"
            + call(smallest, "getPatternHeight")
            + "x"
            + call(smallest, "getPatternWidthZ")
            + " marks "
            + marks;
    }

    /**
     * Thaumcraft's infernal furnace: three by three by three of nether bricks and obsidian with lava inside and iron
     * bars in the middle of its north face, as its wand trigger checks it, then formed by Thaumcraft's own code (what
     * the wand does, no vis needed). x y z is its north-west bottom corner.
     */
    private static String infernalFurnace(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block o = Blocks.obsidian, n = Blocks.nether_brick;
        // [layer from the top][x][z], as WandManager.fitArcaneFurnace has it: nether brick corners and obsidian
        // edges on every layer; air in the middle of the top, lava in the middle, obsidian at the bottom.
        Block[][][] f = { { { n, o, n }, { o, Blocks.air, o }, { n, o, n } },
            { { n, o, n }, { o, Blocks.lava, o }, { n, o, n } }, { { n, o, n }, { o, o, o }, { n, o, n } } };
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                for (int k = 0; k < 3; k++) {
                    w.setBlock(x + j, y - i + 2, z + k, f[i][j][k], 0, 2);
                }
            }
        }
        // The mouth: iron bars for the obsidian in the middle of the north face.
        w.setBlock(x + 1, y + 1, z, Blocks.iron_bars, 0, 2);
        Class<?> wm = Class.forName("thaumcraft.common.items.wands.WandManager");
        if (!Boolean.TRUE.equals(callStatic(wm, "fitArcaneFurnace", w, x, y, z))) {
            return "NOT FITTING";
        }
        callStatic(wm, "replaceArcaneFurnace", w, x, y, z);
        return "formed";
    }

    /**
     * Thaumcraft's infusion altar: the runic matrix over a pedestal, arcane stone pillars on the corners, formed by
     * Thaumcraft's own code; eight pedestals round it. x y z is the north-west bottom corner of the pillars.
     */
    private static String infusion(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block stone = need("Thaumcraft:blockCosmeticSolid"), device = need("Thaumcraft:blockStoneDevice");
        w.setBlock(x + 1, y + 2, z + 1, device, 2, 3); // the runic matrix
        for (int i = 0; i <= 2; i += 2) {
            for (int k = 0; k <= 2; k += 2) {
                w.setBlock(x + i, y + 1, z + k, stone, 6, 3);
                w.setBlock(x + i, y, z + k, stone, 7, 3);
            }
        }
        w.setBlock(x + 1, y, z + 1, device, 1, 3); // the pedestal under the matrix
        int[][] ring = { { -2, 1 }, { 4, 1 }, { 1, -2 }, { 1, 4 }, { -1, -1 }, { 3, -1 }, { -1, 3 }, { 3, 3 } };
        for (int[] p : ring) {
            w.setBlock(x + p[0], y, z + p[1], device, 1, 3);
        }
        Class<?> wm = Class.forName("thaumcraft.common.items.wands.WandManager");
        if (!Boolean.TRUE.equals(callStatic(wm, "fitInfusionAltar", w, x, y, z))) {
            return "NOT FITTING";
        }
        callStatic(wm, "replaceInfusionAltar", w, x, y, z);
        return "formed";
    }

    /** Thaumcraft's thaumatorium as the wand leaves it: on a crucible, its two blocks one over the other. */
    private static String thaumatorium(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block m = need("Thaumcraft:blockMetalDevice");
        w.setBlock(x, y, z, m, 0, 3);
        w.setBlock(x, y + 1, z, m, 10, 3);
        w.setBlock(x, y + 2, z, m, 11, 3);
        return "";
    }

    /**
     * Thaumcraft's advanced alchemical furnace as the wand leaves it: three by three by two of its blocks, each part
     * the meta the wand gives it (centre 0, sides 1, corners 4; above, sides 3 and corners 2).
     */
    private static String alchemyFurnace(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block b = need("Thaumcraft:blockAlchemyFurnace");
        for (int i = -1; i <= 1; i++) {
            for (int k = -1; k <= 1; k++) {
                boolean corner = i != 0 && k != 0, centre = i == 0 && k == 0;
                w.setBlock(x + i, y, z + k, b, centre ? 0 : corner ? 4 : 1, 3);
                if (!centre) {
                    w.setBlock(x + i, y + 1, z + k, b, corner ? 2 : 3, 3);
                }
            }
        }
        return "";
    }

    /**
     * Draconic Evolution's energy core of a tier, its blocks placed by the core itself (as it does for a creative
     * player), a particle generator on each side as its stabilizer, then activated as a player's click does.
     */
    private static String energyCore(WorldServer w, int x, int y, int z, int tier) throws Exception {
        Block core = need("DraconicEvolution:energyStorageCore"), gen = need("DraconicEvolution:particleGenerator");
        w.setBlock(x, y, z, core, 0, 3);
        TileEntity te = w.getTileEntity(x, y, z);
        if (te == null) {
            return "no core";
        }
        set(te, "tier", tier);
        Class<?> action = Class.forName(te.getClass().getName() + "$IBlockAction");
        Object inner = blockAction(action, te, "setInnerBlock"), outer = blockAction(action, te, "setOuterBlock");
        call(te, "scanStructure", inner, outer);
        // The stabilizers two blocks past the structure on each side; the core finds them up to 11 away.
        int r = 0;
        while (r < 8 && !w.isAirBlock(x + r + 1, y, z)) {
            r++;
        }
        for (ForgeDirection d : new ForgeDirection[] { ForgeDirection.EAST, ForgeDirection.WEST, ForgeDirection.SOUTH,
            ForgeDirection.NORTH }) {
            w.setBlock(x + d.offsetX * (r + 2), y, z + d.offsetZ * (r + 2), gen, 0, 3);
        }
        Object on = call(te, "tryActivate", false);
        return Boolean.TRUE.equals(on) ? "formed, tier " + call(te, "getTier") : "NOT ACTIVATED";
    }

    /** One of the core's IBlockAction calls: process(x, y, z) as the named private method of the core. */
    private static Object blockAction(Class<?> action, TileEntity te, String method) throws Exception {
        Method m = find(te.getClass(), method, 3);
        return Proxy.newProxyInstance(
            action.getClassLoader(),
            new Class<?>[] { action },
            (proxy, called, args) -> {
                switch (called.getName()) {
                    case "process":
                        return m.invoke(te, args);
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    default:
                        return method;
                }
            });
    }

    /**
     * Draconic Evolution's reactor: the core, a stabilizer five blocks away on each side facing it, an energy injector
     * five below facing up; the core then checks itself.
     */
    private static String draconicReactor(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block core = need("DraconicEvolution:reactorCore"), stab = need("DraconicEvolution:reactorStabilizer"),
            inj = need("DraconicEvolution:reactorEnergyInjector");
        w.setBlock(x, y + 5, z, core, 0, 3);
        int cy = y + 5;
        ForgeDirection[] sides = { ForgeDirection.EAST, ForgeDirection.WEST, ForgeDirection.SOUTH,
            ForgeDirection.NORTH };
        for (ForgeDirection d : sides) {
            int sx = x + d.offsetX * 5, sz = z + d.offsetZ * 5;
            w.setBlock(sx, cy, sz, stab, 0, 3);
            TileEntity s = w.getTileEntity(sx, cy, sz);
            if (s != null) {
                // As the block does when placed: its facing, then onPlaced, where it finds the core it faces.
                set(s, "facing", d.getOpposite());
                call(s, "onPlaced");
                w.markBlockForUpdate(sx, cy, sz);
            }
        }
        w.setBlock(x, y, z, inj, 0, 3);
        TileEntity i = w.getTileEntity(x, y, z);
        if (i != null) {
            set(i, "facing", ForgeDirection.UP);
            try {
                call(i, "onPlaced");
            } catch (NoSuchMethodException ignored) {
                // an injector that finds its core by itself
            }
            w.markBlockForUpdate(x, y, z);
        }
        TileEntity c = w.getTileEntity(x, cy, z);
        if (c == null) {
            return "no core";
        }
        call(c, "validateStructure");
        return Boolean.TRUE.equals(get(c, "isStructureValid")) ? "formed" : "not formed (stabilizers unlinked)";
    }

    /**
     * SGCraft's stargate: the base facing north, the ring of ring blocks and chevrons five by five over it as
     * SGBaseBlock's pattern has it, a dialling device in front. If the base faced another way, the ring is turned.
     */
    private static String stargate(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block base = need("SGCraft:stargateBase"), ring = need("SGCraft:stargateRing");
        // SGBaseBlock.pattern: [4 - up][2 + across]; 1 a ring block, 2 a chevron, 0 nothing (the base at the bottom).
        int[][] p = { { 2, 1, 2, 1, 2 }, { 1, 0, 0, 0, 1 }, { 2, 0, 0, 0, 2 }, { 1, 0, 0, 0, 1 }, { 2, 1, 0, 1, 2 } };
        AllBlocksTest.place(w, fake, new ItemStack(base, 1, 0), x, y, z, 0);
        TileEntity te = w.getTileEntity(x, y, z);
        for (int turn = 0; turn < 2; turn++) {
            for (int i = -2; i <= 2; i++) {
                for (int j = 0; j <= 4; j++) {
                    int c = p[4 - j][2 + i];
                    int rx = turn == 0 ? x + i : x, rz = turn == 0 ? z : z + i;
                    int ox = turn == 0 ? x : x + i, oz = turn == 0 ? z + i : z;
                    if (i != 0 || j != 0) {
                        if (turn == 1) {
                            w.setBlockToAir(ox, y + j, oz);
                        }
                        if (c > 0) {
                            w.setBlock(rx, y + j, rz, ring, c - 1, 3);
                        }
                    }
                }
            }
            merge(w, x, y, z);
            if (te != null && Boolean.TRUE.equals(get(te, "isMerged"))) {
                Block dhd = block("SGCraft:stargateController");
                if (dhd != null) {
                    int dz = turn == 0 ? -3 : 0, dx = turn == 0 ? 0 : -3;
                    AllBlocksTest.place(w, fake, new ItemStack(dhd, 1, 0), x + dx, y, z + dz, 0);
                }
                return turn == 0 ? "formed" : "formed, turned";
            }
        }
        return "NOT FORMED";
    }

    /** Asks SGCraft's base to check its ring now. */
    private static void merge(WorldServer w, int x, int y, int z) {
        try {
            Object v = Class.forName("org.joml.Vector3i")
                .getConstructor(int.class, int.class, int.class)
                .newInstance(x, y, z);
            call(w.getBlock(x, y, z), "checkForMerge", w, v);
        } catch (Throwable ignored) {
            // The ring blocks' own neighbour updates check it as well.
        }
    }

    /** Witchery's altar: three by two of altar blocks, which join by themselves. */
    private static String witcheryAltar(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block a = need("witchery:altar");
        for (int i = -1; i <= 1; i++) {
            for (int k = 0; k <= 1; k++) {
                w.setBlock(x + i, y, z + k, a, 0, 3);
            }
        }
        return "";
    }

    /** Galacticraft's rocket launch pad (meta 0) or cargo pad (1): three by three pads, joined as they are placed. */
    private static String pad(WorldServer w, int x, int y, int z, int meta) throws Exception {
        Block b = need("GalacticraftCore:tile.landingPad");
        for (int i = -1; i <= 1; i++) {
            for (int k = 0; k <= 2; k++) {
                if (i != 0 || k != 1) {
                    w.setBlock(x + i, y, z + k, b, meta, 3);
                }
            }
        }
        w.setBlock(x, y, z + 1, b, meta, 3); // the middle last: the pad joins round it
        return "";
    }

    /** AE2's quantum network bridge: the link chamber in the middle of eight quantum rings, flat. */
    private static String quantumBridge(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block ring = need("appliedenergistics2:tile.BlockQuantumRing"),
            link = need("appliedenergistics2:tile.BlockQuantumLinkChamber");
        for (int i = -1; i <= 1; i++) {
            for (int k = 0; k <= 2; k++) {
                if (i != 0 || k != 1) {
                    w.setBlock(x + i, y, z + k, ring, 0, 3);
                }
            }
        }
        w.setBlock(x, y, z + 1, link, 0, 3);
        return "";
    }

    /**
     * AE2's crafting CPU: three by three by three of crafting units, co-processors on the corners, 64k storage inside,
     * a monitor in the middle of the front.
     */
    private static String craftingCpu(WorldServer w, FakePlayer fake, int x, int y, int z) throws Exception {
        Block unit = need("appliedenergistics2:tile.BlockCraftingUnit"),
            storage = need("appliedenergistics2:tile.BlockCraftingStorage"),
            monitor = need("appliedenergistics2:tile.BlockCraftingMonitor");
        for (int i = -1; i <= 1; i++) {
            for (int j = 0; j <= 2; j++) {
                for (int k = 0; k <= 2; k++) {
                    boolean corner = i != 0 && j != 1 && k != 1;
                    w.setBlock(x + i, y + j, z + k, unit, corner ? 1 : 0, 3);
                }
            }
        }
        w.setBlock(x, y + 1, z + 1, storage, 3, 3);
        w.setBlock(x, y, z, storage, 0, 3);
        AllBlocksTest.place(w, fake, new ItemStack(monitor, 1, 0), x, y + 1, z, 0);
        return "";
    }

    // ---------------------------------------------------------------- reflection

    static Block block(String id) {
        Object b = Block.blockRegistry.getObject(id);
        return b instanceof Block && b != Blocks.air ? (Block) b : null;
    }

    private static Block need(String id) {
        Block b = block(id);
        if (b == null) {
            throw new IllegalStateException("no block " + id);
        }
        return b;
    }

    private static Method find(Class<?> c, String name, int args) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getName()
                    .equals(name) && m.getParameterTypes().length == args) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(c.getName() + "." + name);
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // its superclass then
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }

    static Object call(Object o, String name, Object... args) throws Exception {
        return find(o.getClass(), name, args.length).invoke(o, args);
    }

    private static Object callStatic(Class<?> c, String name, Object... args) throws Exception {
        return find(c, name, args.length).invoke(null, args);
    }

    static Object get(Object o, String name) throws Exception {
        return field(o.getClass(), name).get(o);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        field(o.getClass(), name).set(o, v);
    }
}
