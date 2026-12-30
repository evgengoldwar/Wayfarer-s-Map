package WayFarMap.share;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.block.Block;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.World;

import WayFarMap.WayFarMap;

/**
 * A test of how fast heavy chunks get onto the 3D map: {@code /wfstress fill} fills a whole chunk, from the bottom
 * to the top of the world, with one block (its tile entity copied from a sample block, or Little Tiles made here),
 * and the client logs when the chunk reaches each step of the map. Only with {@code -Dwayfarmap.devStress=true}.
 */
public final class StressTools {

    public static final boolean ENABLED = Boolean.getBoolean("wayfarmap.devStress");

    /** Filled chunks: when the fill ended ({@link System#nanoTime()}). Shared by the server and the client. */
    private static final Map<Long, Long> FILLED = new ConcurrentHashMap<>();
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    private static final Map<Long, String> NAMES = new ConcurrentHashMap<>();

    private StressTools() {}

    private static long key(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    /** A step a chunk reached on the client; logged the first time after its fill, with the time since. */
    public static void step(String what, int cx, int cz) {
        step(what, cx, cz, "");
    }

    /** {@link #step} for each filled chunk of a square of chunks. */
    public static void stepArea(String what, int cx0, int cz0, int size) {
        if (FILLED.isEmpty()) {
            return;
        }
        for (long k : FILLED.keySet()) {
            int cx = (int) (k >> 32), cz = (int) k;
            if (cx >= cx0 && cx < cx0 + size && cz >= cz0 && cz < cz0 + size) {
                step(what, cx, cz);
            }
        }
    }

    public static void step(String what, int cx, int cz, String detail) {
        if (!ENABLED || FILLED.isEmpty()) {
            return;
        }
        long k = key(cx, cz);
        Long since = FILLED.get(k);
        if (since == null || what.startsWith("on the 3D map") && !SEEN.contains(k + " stored")) {
            // On the map: only once the copy made after the fill is stored (the one before may be shown first).
            return;
        }
        if (!SEEN.add(k + " " + what)) {
            return;
        }
        WayFarMap.LOG.info(
            "STRESS {} chunk {} {} ({}): {} ms after the fill {}",
            what,
            cx,
            cz,
            NAMES.get(k),
            (System.nanoTime() - since) / 1_000_000,
            detail);
    }

    /** Only the disposable automated save or the explicit developer world type, in the Overworld. */
    static void checkWorld(File save, String type, int dimension) {
        if (dimension != 0 || !("wfm_allblocks".equals(type) || BlockTestMode.owns(save))) {
            throw new WrongUsageException("Use an isolated WayFarMap test world for this command");
        }
    }

    /** Check the entire cleared area (one extra chunk on every side) before the first world edit. */
    static void checkArea(int cx, int cz, int wide, int deep) {
        int limit = 30000000 / 16;
        if (wide < 1 || deep < 1
            || wide > 32
            || deep > 32
            || cx <= -limit
            || cz <= -limit
            || cx >= limit - wide
            || cz >= limit - deep) {
            throw new WrongUsageException("Choose 1 to 32 chunks per side inside the world border");
        }
    }

    static int gridWidth(int columns) {
        if (columns == 0) throw new WrongUsageException("No matching blocks");
        return (int) Math.ceil(Math.sqrt((columns + 255L) / 256));
    }

    public static final class Command extends CommandBase {

        @Override
        public String getCommandName() {
            return "wfstress";
        }

        @Override
        public String getCommandUsage(ICommandSender sender) {
            return "/wfstress list x0 y0 z0 x1 y1 z1 | fill cx cz (sample x y z | littletiles | block name meta)"
                + " | allblocks cx cz [height] [tileEntityHeight] [filter] | build cx cz [chunks]";
        }

        @Override
        public int getRequiredPermissionLevel() {
            return 2;
        }

        @Override
        public void processCommand(ICommandSender sender, String[] args) {
            if (args.length == 0) {
                throw new WrongUsageException(getCommandUsage(sender));
            }
            World world = sender.getEntityWorld();
            if (world == null) throw new WrongUsageException("No world available");
            if (args[0].equals("fill") || args[0].equals("build") || args[0].equals("allblocks")) {
                checkWorld(
                    world.getSaveHandler()
                        .getWorldDirectory(),
                    world.getWorldInfo()
                        .getTerrainType()
                        .getWorldTypeName(),
                    world.provider.dimensionId);
            }
            if (args[0].equals("list") && args.length == 7) {
                list(sender, world, args);
            } else if (args[0].equals("fill") && args.length >= 4) {
                fill(sender, world, args);
            } else if (args[0].equals("allblocks") && args.length >= 3) {
                allBlocks(sender, world, args);
            } else if (args[0].equals("build") && args.length >= 3) {
                build(sender, world, args);
            } else if (args[0].equals("pick") && args.length == 4) {
                // What the 3D map has at a block, written to its view log (as I over it does): on the client.
                if (net.minecraft.server.MinecraftServer.getServer()
                    .isDedicatedServer()) {
                    throw new WrongUsageException("The 3D view is available only in the integrated client");
                }
                int dimension = world.provider.dimensionId;
                int x = Integer.parseInt(args[1]), y = Integer.parseInt(args[2]), z = Integer.parseInt(args[3]);
                net.minecraft.client.Minecraft.getMinecraft()
                    .func_152344_a(() -> {
                        try {
                            Object view = Class.forName("WayFarMap.client.map.iso.FreeView")
                                .getField("INSTANCE")
                                .get(null);
                            view.getClass()
                                .getMethod("inspect", int.class, int.class, int.class, int.class)
                                .invoke(view, dimension, x, y, z);
                        } catch (ReflectiveOperationException e) {
                            WayFarMap.LOG.warn("STRESS pick failed", e);
                        }
                    });
            } else {
                throw new WrongUsageException(getCommandUsage(sender));
            }
        }

        private static void list(ICommandSender sender, World world, String[] a) {
            int x0 = parseInt(sender, a[1]), y0 = parseInt(sender, a[2]), z0 = parseInt(sender, a[3]);
            int x1 = parseInt(sender, a[4]), y1 = parseInt(sender, a[5]), z1 = parseInt(sender, a[6]);
            if (Math.abs((long) x0) >= 30000000 || Math.abs((long) x1) >= 30000000
                || Math.abs((long) z0) >= 30000000
                || Math.abs((long) z1) >= 30000000
                || Math.min(y0, y1) < 0
                || Math.max(y0, y1) > 255
                || (Math.abs((long) x1 - x0) + 1) * (Math.abs((long) z1 - z0) + 1) * (Math.abs((long) y1 - y0) + 1)
                    > 65536) {
                throw new WrongUsageException("List up to one chunk of blocks at a time inside world bounds");
            }
            for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
                for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++) {
                    for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                        Block block = world.getBlock(x, y, z);
                        if (block == Blocks.air) {
                            continue;
                        }
                        TileEntity te = world.getTileEntity(x, y, z);
                        String line = x + " "
                            + y
                            + " "
                            + z
                            + " "
                            + Block.blockRegistry.getNameForObject(block)
                            + " "
                            + world.getBlockMetadata(x, y, z)
                            + (te == null ? ""
                                : " " + te.getClass()
                                    .getName());
                        WayFarMap.LOG.info("STRESS list {}", line);
                    }
                }
            }
            sender.addChatMessage(new ChatComponentText("listed in the log"));
        }

        /**
         * Buildings as players make them, for the 3D map's drawing up close and from afar: in a square of emptied
         * chunks from {@code cx cz}, a round tower in each chunk, its walls of microblocks (Forge Multipart: every
         * material, every kind of part, one to three in a block), of the blocks the game's renderers draw (stairs,
         * panes, fences, plants, connected textures...) and of whole blocks, mixed next to and over each other.
         */
        private static void build(ICommandSender sender, World world, String[] a) {
            int cx0 = parseInt(sender, a[1]), cz0 = parseInt(sender, a[2]);
            int size = a.length > 3 ? parseInt(sender, a[3]) : 4;
            checkArea(cx0, cz0, size, size);
            java.util.Random random = new java.util.Random(1);
            List<Block> special = new ArrayList<>(), whole = new ArrayList<>();
            for (Object o : Block.blockRegistry) {
                Block block = (Block) o;
                try {
                    if (block == Blocks.air || block.getMaterial()
                        .isLiquid()
                        || block instanceof net.minecraftforge.fluids.IFluidBlock
                        || block.hasTileEntity(0)) {
                        continue;
                    }
                    int type = block.getRenderType();
                    if (type == 0 && block.isOpaqueCube()) {
                        whole.add(block);
                    } else if (type > 0) {
                        special.add(block);
                    }
                } catch (Throwable ignored) {}
            }
            Micro micro = new Micro();
            if (whole.isEmpty() && special.isEmpty() && !micro.ok) throw new WrongUsageException("No building blocks");
            for (int cz = cz0 - 1; cz <= cz0 + size; cz++) {
                for (int cx = cx0 - 1; cx <= cx0 + size; cx++) {
                    for (int y = 255; y >= 1; y--) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                int wx = (cx << 4) + x, wz = (cz << 4) + z;
                                if (world.getBlock(wx, y, wz) != Blocks.air) {
                                    world.removeTileEntity(wx, y, wz);
                                    world.setBlock(wx, y, wz, Blocks.air, 0, 2);
                                }
                            }
                        }
                    }
                }
            }
            int parts = 0, specials = 0, wholes = 0;
            for (int cz = cz0; cz < cz0 + size; cz++) {
                for (int cx = cx0; cx < cx0 + size; cx++) {
                    int mx = (cx << 4) + 8, mz = (cz << 4) + 8;
                    int radius = 4 + random.nextInt(3), top = 70 + random.nextInt(40);
                    for (int y = 64; y < top; y++) {
                        for (int x = -7; x <= 7; x++) {
                            for (int z = -7; z <= 7; z++) {
                                double d = Math.sqrt(x * x + z * z);
                                boolean wall = Math.abs(d - radius) < 0.7;
                                boolean floor = y % 8 == 0 && d < radius;
                                boolean ring = y % 12 == 6 && Math.abs(d - radius - 1.5) < 0.7;
                                if (!wall && !floor && !ring) {
                                    continue;
                                }
                                int wx = mx + x, wz = mz + z;
                                int pick = random.nextInt(10);
                                try {
                                    if ((pick < 4 || ring) && micro.ok) {
                                        parts += micro.place(world, wx, y, wz, random);
                                    } else if (pick < 7 && !special.isEmpty()) {
                                        Block block = special.get(random.nextInt(special.size()));
                                        if (world.setBlock(wx, y, wz, block, meta(block, random), 2)) {
                                            specials++;
                                        }
                                    } else if (!whole.isEmpty()) {
                                        Block block = whole.get(random.nextInt(whole.size()));
                                        if (world.setBlock(wx, y, wz, block, meta(block, random), 2)) {
                                            wholes++;
                                        }
                                    }
                                } catch (Throwable t) {
                                    WayFarMap.LOG.info("STRESS build failed at {} {} {}", wx, y, wz, t);
                                }
                            }
                        }
                    }
                }
            }
            String done = "built: " + parts
                + " microblock parts ("
                + micro.materials
                + " materials), "
                + specials
                + " blocks drawn by the game's renderers ("
                + special.size()
                + " kinds), "
                + wholes
                + " whole blocks";
            WayFarMap.LOG.info("STRESS build {}", done);
            sender.addChatMessage(new ChatComponentText(done));
        }

        private static final Map<Block, int[]> METAS = new java.util.HashMap<>();

        /**
         * One of a block's kinds as its item lists them (a meta it has no icon for crashes the game's drawing), 0 if
         * it lists none.
         */
        private static int meta(Block block, java.util.Random random) {
            int[] metas = METAS.computeIfAbsent(block, b -> {
                Set<Integer> found = new java.util.TreeSet<>();
                Item item = Item.getItemFromBlock(b);
                if (item != null) {
                    try {
                        List<ItemStack> sub = new ArrayList<>();
                        item.getSubItems(item, null, sub);
                        for (ItemStack stack : sub) {
                            if (stack != null && stack.getItem() == item) {
                                found.add(item.getMetadata(stack.getItemDamage()) & 15);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                found.removeIf(m -> {
                    try {
                        for (int side = 0; side < 6; side++) {
                            b.getIcon(side, m);
                        }
                        return false;
                    } catch (Throwable t) {
                        return true;
                    }
                });
                if (found.isEmpty()) {
                    found.add(0);
                }
                return found.stream()
                    .mapToInt(Integer::intValue)
                    .toArray();
            });
            return metas[random.nextInt(metas.length)];
        }

        /** Microblocks of Forge Multipart, by reflection (it is not needed to build the mod). */
        private static final class Micro {

            /** The kinds of part and the slots each takes. */
            private static final String[] NAMES = { "FaceMicroClass", "HollowMicroClass", "CornerMicroClass",
                "EdgeMicroClass", "PostMicroClass" };
            private static final int[][] SLOTS = { { 0, 6 }, { 0, 6 }, { 7, 15 }, { 15, 27 }, { 0, 3 } };
            boolean ok;
            int materials;
            private Object tiles, materialRegistry;
            private final Object[] classes = new Object[NAMES.length];
            private java.lang.reflect.Method create, setShape, canPlace, addPart;
            private java.lang.reflect.Constructor<?> coord;

            Micro() {
                try {
                    for (int i = 0; i < NAMES.length; i++) {
                        classes[i] = Class.forName("codechicken.microblock." + NAMES[i] + "$")
                            .getField("MODULE$")
                            .get(null);
                    }
                    tiles = Class.forName("codechicken.multipart.TileMultipart$")
                        .getField("MODULE$")
                        .get(null);
                    materialRegistry = Class.forName("codechicken.microblock.MicroMaterialRegistry$")
                        .getField("MODULE$")
                        .get(null);
                    Class<?> part = Class.forName("codechicken.multipart.TMultiPart");
                    Class<?> blockCoord = Class.forName("codechicken.lib.vec.BlockCoord");
                    Class<?> microblock = Class.forName("codechicken.microblock.Microblock");
                    create = Class.forName("codechicken.microblock.MicroblockClass")
                        .getMethod("create", boolean.class, int.class);
                    setShape = microblock.getMethod("setShape", int.class, int.class);
                    canPlace = tiles.getClass()
                        .getMethod("canPlacePart", World.class, blockCoord, part);
                    addPart = tiles.getClass()
                        .getMethod("addPart", World.class, blockCoord, part);
                    coord = blockCoord.getConstructor(int.class, int.class, int.class);
                    java.lang.reflect.Method name = materialRegistry.getClass()
                        .getMethod("materialName", int.class);
                    for (int id = 1; id < 100000; id++) {
                        Object n;
                        try {
                            n = name.invoke(materialRegistry, id);
                        } catch (ReflectiveOperationException e) {
                            break;
                        }
                        if (n == null) {
                            break;
                        }
                        materials = id;
                    }
                    ok = materials > 0;
                } catch (Throwable t) {
                    WayFarMap.LOG.info("STRESS build: no microblocks", t);
                }
            }

            /** One to three parts of one material at a block; returns how many were placed. */
            int place(World world, int x, int y, int z, java.util.Random random) throws ReflectiveOperationException {
                int material = 1 + random.nextInt(materials), placed = 0;
                Object at = coord.newInstance(x, y, z);
                int count = 1 + random.nextInt(3);
                for (int i = 0; i < count * 3 && placed < count; i++) {
                    int kind = random.nextInt(NAMES.length);
                    Object part = create.invoke(classes[kind], false, material);
                    if (part == null) {
                        continue;
                    }
                    int slot = SLOTS[kind][0] + random.nextInt(SLOTS[kind][1] - SLOTS[kind][0]);
                    int size = new int[] { 1, 2, 4 }[random.nextInt(3)];
                    try {
                        setShape.invoke(part, size, slot);
                    } catch (ReflectiveOperationException e) {
                        continue;
                    }
                    if ((Boolean) canPlace.invoke(tiles, world, at, part)) {
                        addPart.invoke(tiles, world, at, part);
                        placed++;
                    }
                }
                return placed;
            }
        }

        /**
         * Every block of the game (each kind its item lists) as a column of one block from the bottom up, 256 to a
         * chunk, chunk after chunk eastward from {@code cx cz}, in emptied chunks with an empty ring around. Tile
         * entities' columns are lower (thousands of machines would be millions of tile entities). The columns are
         * listed in the log ({@code STRESS allblocks}).
         */
        private static void allBlocks(ICommandSender sender, World world, String[] a) {
            int cx0 = parseInt(sender, a[1]), cz0 = parseInt(sender, a[2]);
            int height = a.length > 3 ? parseIntBounded(sender, a[3], 1, 256) : 128;
            int teHeight = a.length > 4 ? parseIntBounded(sender, a[4], 1, 256) : 32;
            String filter = a.length > 5 ? a[5] : null;
            EntityPlayer player = sender instanceof EntityPlayer ? (EntityPlayer) sender : null;
            List<Object[]> columns = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (Object o : Block.blockRegistry.getKeys()) {
                names.add((String) o);
            }
            java.util.Collections.sort(names);
            for (String name : names) {
                if (filter != null && !name.contains(filter)) {
                    continue;
                }
                Block block = (Block) Block.blockRegistry.getObject(name);
                if (block == null || block == Blocks.air
                    || block.getMaterial()
                        .isLiquid()
                    || block instanceof net.minecraftforge.fluids.IFluidBlock) {
                    continue;
                }
                Item item = Item.getItemFromBlock(block);
                List<ItemStack> stacks = new ArrayList<>();
                if (item != null) {
                    try {
                        List<ItemStack> sub = new ArrayList<>();
                        item.getSubItems(item, null, sub);
                        stacks.addAll(sub);
                    } catch (Throwable t) {
                        stacks.clear();
                    }
                }
                if (stacks.isEmpty()) {
                    columns.add(new Object[] { name, block, null, 0 });
                    continue;
                }
                Set<Integer> metas = new java.util.HashSet<>();
                for (ItemStack stack : stacks) {
                    if (stack == null || stack.getItem() != item) {
                        continue;
                    }
                    int meta = item.getMetadata(stack.getItemDamage()) & 15;
                    boolean te;
                    try {
                        te = block.hasTileEntity(meta);
                    } catch (Throwable t) {
                        te = false;
                    }
                    // A kind per meta, except tile entities (machines differ by what their item keeps).
                    if (!te && !metas.add(meta)) {
                        continue;
                    }
                    columns.add(new Object[] { name, block, stack, meta });
                }
            }
            long t0 = System.nanoTime();
            int chunks = (int) ((columns.size() + 255L) / 256);
            // A square of chunks (all in sight of a player in the middle), emptied with a ring around.
            int wide = gridWidth(columns.size()), deep = (chunks + wide - 1) / wide;
            checkArea(cx0, cz0, wide, deep);
            for (int cz = cz0 - 1; cz <= cz0 + deep; cz++) {
                for (int cx = cx0 - 1; cx <= cx0 + wide; cx++) {
                    for (int y = 255; y >= 0; y--) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                int wx = (cx << 4) + x, wz = (cz << 4) + z;
                                if (world.getBlock(wx, y, wz) != Blocks.air) {
                                    world.removeTileEntity(wx, y, wz);
                                    world.setBlock(wx, y, wz, Blocks.air, 0, 2);
                                }
                            }
                        }
                    }
                }
            }
            int placed = 0, failed = 0, tiles = 0;
            Set<String> failedNames = new java.util.HashSet<>();
            for (int i = 0; i < columns.size(); i++) {
                Object[] c = columns.get(i);
                int chunk = i / 256, cx = cx0 + chunk % wide, cz = cz0 + chunk / wide;
                int wx = (cx << 4) + (i & 15), wz = (cz << 4) + (i >> 4 & 15);
                Block block = (Block) c[1];
                ItemStack stack = (ItemStack) c[2];
                int meta = (Integer) c[3];
                boolean te;
                try {
                    te = block.hasTileEntity(meta);
                } catch (Throwable t) {
                    te = false;
                }
                int top = te ? teHeight : height;
                boolean ok = true;
                if (te) {
                    // A tile entity that fails to be made crashes the server once the world asks for it: left out.
                    try {
                        TileEntity made = block.createTileEntity(world, meta);
                        if (made == null) {
                            te = false;
                        }
                    } catch (Throwable t) {
                        ok = false;
                        top = 0;
                        if (failedNames.add(String.valueOf(c[0]))) {
                            WayFarMap.LOG.info("STRESS allblocks {} left out: its tile entity fails", c[0], t);
                        }
                    }
                }
                for (int y = 0; y < top && ok; y++) {
                    try {
                        if (stack != null && stack.getItem()
                            .getClass()
                            .getName()
                            .equals("gregtech.common.blocks.ItemMachines")) {
                            ok = gregTechMachine(world, wx, y, wz, block, stack, player);
                        } else if (stack != null && player != null && stack.getItem() instanceof ItemBlock) {
                            ok = ((ItemBlock) stack.getItem())
                                .placeBlockAt(stack.copy(), player, world, wx, y, wz, 1, 0.5f, 1f, 0.5f, meta);
                        } else {
                            ok = world.setBlock(wx, y, wz, block, meta, 2);
                        }
                    } catch (Throwable t) {
                        ok = false;
                        if (failedNames.add(String.valueOf(c[0]))) {
                            WayFarMap.LOG.info("STRESS allblocks {} failed at y {}", c[0], y, t);
                        }
                    }
                    if (!ok && failedNames.add(String.valueOf(c[0]))) {
                        WayFarMap.LOG.info("STRESS allblocks {} not placed at y {}", c[0], y);
                    }
                }
                if (ok) {
                    placed++;
                    tiles += te ? 1 : 0;
                } else {
                    failed++;
                }
                WayFarMap.LOG.info(
                    "STRESS allblocks {} {} {} {}:{}{} {}",
                    wx,
                    wz,
                    ok ? top : 0,
                    c[0],
                    meta,
                    stack == null ? "" : " (" + stack.getDisplayName() + ")",
                    te ? "tile entity" : "");
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            WayFarMap.LOG.info(
                "STRESS allblocks done: {} columns ({} with tile entities, {} failed) in chunks {}..{} {}..{} in {} ms",
                placed,
                tiles,
                failed,
                cx0,
                cx0 + wide - 1,
                cz0,
                cz0 + deep - 1,
                ms);
            sender.addChatMessage(
                new ChatComponentText(
                    placed + " columns ("
                        + failed
                        + " failed) in chunks "
                        + cx0
                        + ".."
                        + (cx0 + wide - 1)
                        + " "
                        + cz0
                        + ".."
                        + (cz0 + deep - 1)));
        }

        /** A GregTech machine as its item places it (its kind kept in the tile entity), without the item's checks. */
        private static boolean gregTechMachine(World world, int x, int y, int z, Block block, ItemStack stack,
            EntityPlayer player) throws ReflectiveOperationException {
            int damage = stack.getItemDamage();
            Object[] all = (Object[]) Class.forName("gregtech.api.GregTechAPI")
                .getField("METATILEENTITIES")
                .get(null);
            if (damage <= 0 || damage >= all.length
                || all[damage] == null
                || all[damage].getClass()
                    .getName()
                    .contains(".debug.")) {
                // Debug machines: one breaks the game's drawing of the world.
                return false;
            }
            byte meta = (Byte) all[damage].getClass()
                .getMethod("getTileEntityBaseType")
                .invoke(all[damage]);
            world.setBlock(x, y, z, block, meta, 2);
            TileEntity tile = world.getTileEntity(x, y, z);
            if (tile == null) {
                return false;
            }
            tile.getClass()
                .getMethod("setInitialValuesAsNBT", NBTTagCompound.class, short.class)
                .invoke(tile, stack.getTagCompound(), (short) damage);
            if (player != null) {
                // A machine with no owner fails every tick (its team is looked up by the owner's name).
                tile.getClass()
                    .getMethod("setOwnerName", String.class)
                    .invoke(tile, player.getCommandSenderName());
                tile.getClass()
                    .getMethod("setOwnerUuid", java.util.UUID.class)
                    .invoke(tile, player.getUniqueID());
            }
            return true;
        }

        private static void fill(ICommandSender sender, World world, String[] a) {
            int cx = parseInt(sender, a[1]), cz = parseInt(sender, a[2]);
            checkArea(cx, cz, 1, 1);
            Block block;
            int meta;
            NBTTagCompound sample = null;
            boolean little = false;
            String name;
            if (a[3].equals("sample") && a.length == 7) {
                int x = parseInt(sender, a[4]), y = parseInt(sender, a[5]), z = parseInt(sender, a[6]);
                block = world.getBlock(x, y, z);
                meta = world.getBlockMetadata(x, y, z);
                TileEntity te = world.getTileEntity(x, y, z);
                if (te != null) {
                    sample = new NBTTagCompound();
                    te.writeToNBT(sample);
                }
                name = Block.blockRegistry.getNameForObject(block);
            } else if (a[3].equals("littletiles")) {
                block = (Block) Block.blockRegistry.getObject("littletiles:BlockLittleTiles");
                meta = 0;
                little = true;
                name = "littletiles";
            } else if (a[3].equals("block") && a.length == 6) {
                block = (Block) Block.blockRegistry.getObject(a[4]);
                meta = parseInt(sender, a[5]);
                name = a[4];
            } else {
                throw new WrongUsageException("/wfstress fill cx cz (sample x y z | littletiles | block name meta)");
            }
            if (block == null || block == Blocks.air) {
                throw new WrongUsageException("no such non-air block");
            }
            long t0 = System.nanoTime();
            int ox = cx << 4, oz = cz << 4, tiles = 0;
            NBTTagCompound littleSample = null;
            for (int y = 0; y < 256; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int wx = ox + x, wz = oz + z;
                        world.setBlock(wx, y, wz, block, meta, 2);
                        TileEntity te = world.getTileEntity(wx, y, wz);
                        if (little) {
                            if (littleSample == null) {
                                littleSample = littleTiles(world, wx, y, wz);
                                if (littleSample == null) {
                                    throw new WrongUsageException("Little Tiles could not be made");
                                }
                                tiles++;
                                continue;
                            }
                            te = load(world, te, littleSample, wx, y, wz);
                        } else if (sample != null) {
                            te = load(world, te, sample, wx, y, wz);
                        }
                        if (te != null) {
                            tiles++;
                        }
                    }
                }
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            long k = key(cx, cz);
            NAMES.put(k, name);
            FILLED.put(k, System.nanoTime());
            final long key = k;
            SEEN.removeIf(s -> s.startsWith(key + " "));
            WayFarMap.LOG.info(
                "STRESS filled chunk {} {} ({}): 65536 blocks, {} tile entities in {} ms",
                cx,
                cz,
                name,
                tiles,
                ms);
            sender.addChatMessage(
                new ChatComponentText("filled " + cx + " " + cz + " with " + name + " in " + ms + " ms"));
        }

        private static TileEntity load(World world, TileEntity te, NBTTagCompound sample, int x, int y, int z) {
            NBTTagCompound tag = (NBTTagCompound) sample.copy();
            tag.setInteger("x", x);
            tag.setInteger("y", y);
            tag.setInteger("z", z);
            if (te == null) {
                te = TileEntity.createAndLoadEntity(tag);
                if (te != null) {
                    world.setTileEntity(x, y, z, te);
                }
            } else {
                te.readFromNBT(tag);
            }
            if (te != null) {
                te.markDirty();
            }
            return te;
        }

        /** A Little Tiles block of a few parts of different blocks, made at the place given; its tile entity data. */
        private static NBTTagCompound littleTiles(World world, int x, int y, int z) {
            try {
                Class<?> teClass = Class.forName("com.creativemd.littletiles.common.tileentity.TileEntityLittleTiles");
                Class<?> tileClass = Class.forName("com.creativemd.littletiles.common.utils.LittleTileBlock");
                Class<?> littleTile = Class.forName("com.creativemd.littletiles.common.utils.LittleTile");
                Class<?> boxClass = Class.forName("com.creativemd.littletiles.common.utils.small.LittleTileBox");
                TileEntity te = world.getTileEntity(x, y, z);
                if (!teClass.isInstance(te)) {
                    te = (TileEntity) teClass.newInstance();
                    world.setTileEntity(x, y, z, te);
                }
                Object[][] parts = { { Blocks.planks, 0, 0, 0, 0, 16, 8, 16 }, { Blocks.stone, 0, 0, 8, 0, 4, 16, 4 },
                    { Blocks.wool, 14, 8, 8, 8, 14, 12, 14 }, { Blocks.glass, 0, 12, 8, 0, 16, 16, 4 } };
                for (Object[] p : parts) {
                    Object tile = tileClass.getConstructor(Block.class, int.class)
                        .newInstance(p[0], p[1]);
                    Object box = boxClass
                        .getConstructor(int.class, int.class, int.class, int.class, int.class, int.class)
                        .newInstance(p[2], p[3], p[4], p[5], p[6], p[7]);
                    littleTile.getField("te")
                        .set(tile, te);
                    littleTile.getField("boundingBox")
                        .set(tile, box);
                    littleTile.getMethod("place")
                        .invoke(tile);
                }
                NBTTagCompound tag = new NBTTagCompound();
                te.writeToNBT(tag);
                world.markBlockForUpdate(x, y, z);
                return tag;
            } catch (ReflectiveOperationException | RuntimeException e) {
                WayFarMap.LOG.warn("STRESS Little Tiles failed", e);
                return null;
            }
        }
    }
}
