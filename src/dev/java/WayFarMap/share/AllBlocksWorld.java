package WayFarMap.share;

import java.io.DataOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBed;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemDoor;
import net.minecraft.item.ItemReed;
import net.minecraft.item.ItemSkull;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.GameRules;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.biome.WorldChunkManagerHell;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.ExplosionEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.IWorldGenerator;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameRegistry;
import cpw.mods.fml.relauncher.ReflectionHelper;
import io.netty.buffer.Unpooled;

/**
 * A world type with every block of the game and its mods, to look at them (on the 3D map, in the game): a flat floor of
 * bedrock at {@link #FLOOR} over the void, and on it every block, each on its own with a block of air between it and
 * the next ({@link #SPACING}), in rows from the world's 0, 0 eastward and southward: every block item of every mod with
 * each of its kinds (tile entities too: chests, machines, pipes, as a player places them), doors, beds and heads, and
 * a block of every fluid shut in by glass. Nothing changes there on its own: no explosions, no random block ticks (no
 * tree grows, no crop ripens, no leaves decay, no grass spreads), no fire spreading, no rain, and always noon.
 * <p>
 * Blocks are placed as chunks are made, each chunk's share once: the list is the same as long as the mods are, so the
 * rows go on where they stopped when the world is opened again. What other mods' generation puts there is cleared.
 */
public final class AllBlocksWorld {

    /** Height of the bedrock floor; the blocks stand one higher. */
    public static final int FLOOR = 50;
    /** From one block to the next: one block of air between them. */
    private static final int SPACING = 2;
    /** Blocks per row (eastward); then the next row, {@link #SPACING} south. */
    private static final int ROW = 256;
    /** Noon. */
    private static final long NOON = 6000;

    /** Blocks that act on the world by themselves even so: eat blocks, open portals or rifts, move players away. */
    private static final Pattern UNSAFE = Pattern.compile(
        "(?i)black_?hole|hungry|portal(\\b|main)|rift|eldritch|void_?gate|vortex|golden_?egg|creative_?dimension|"
            + "teleport");

    public static final WorldType TYPE = new WorldType("wfm_allblocks") {

        @Override
        public WorldChunkManager getChunkManager(World world) {
            return new WorldChunkManagerHell(BiomeGenBase.plains, 0.5F);
        }

        @Override
        public IChunkProvider getChunkGenerator(World world, String generatorOptions) {
            return new Provider(world);
        }

        @Override
        public int getMinimumSpawnHeight(World world) {
            return FLOOR + 1;
        }

        @Override
        public double getHorizon(World world) {
            return 0;
        }

        @Override
        public boolean hasVoidParticles(boolean flag) {
            return false;
        }

        @Override
        public int getSpawnFuzz() {
            return 1;
        }
    };

    private static final AllBlocksWorld INSTANCE = new AllBlocksWorld();

    private AllBlocksWorld() {}

    /** Before the worlds are made (pre-init): the type is in the list of world types from then on. */
    public static void register() {
        WayFarMap.LOG.info("World type {} registered (id {})", TYPE.getWorldTypeName(), TYPE.getWorldTypeID());
        MinecraftForge.EVENT_BUS.register(INSTANCE);
        FMLCommonHandler.instance()
            .bus()
            .register(INSTANCE);
        // After every other mod's generation: what they put on the floor is cleared before the blocks go there.
        GameRegistry.registerWorldGenerator(new Placer(), Integer.MAX_VALUE);
    }

    static boolean isOurs(World world) {
        return world != null && world.getWorldInfo() != null
            && world.getWorldInfo()
                .getTerrainType() == TYPE;
    }

    // ---------------------------------------------------------------- nothing changes on its own

    @SubscribeEvent
    public void onExplosion(ExplosionEvent.Start event) {
        if (isOurs(event.world)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onSpawnPosition(WorldEvent.CreateSpawnPosition event) {
        if (isOurs(event.world)) {
            // Beside the first block, on the floor.
            event.world.getWorldInfo()
                .setSpawnPosition(-3, FLOOR + 1, -3);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (event.world.isRemote || !isOurs(event.world)) {
            return;
        }
        GameRules rules = event.world.getGameRules();
        rules.setOrCreateGameRule("doDaylightCycle", "false");
        rules.setOrCreateGameRule("doFireTick", "false");
        if (event.world.provider.dimensionId == 0) {
            event.world.setWorldTime(NOON);
            stopRandomTicks();
        }
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (!event.world.isRemote && isOurs(event.world) && event.world.provider.dimensionId == 0) {
            restoreRandomTicks();
        }
    }

    @SubscribeEvent
    public void onWorldTick(TickEvent.WorldTickEvent event) {
        if (event.world.isRemote || !isOurs(event.world)) {
            return;
        }
        if (event.phase == TickEvent.Phase.START) {
            checkSomeTiles(event.world);
            return;
        }
        WorldInfo info = event.world.getWorldInfo();
        if (info.isRaining() || info.isThundering()) {
            // No rain: machines that stand in it would break, and no snow or lightning.
            info.setRaining(false);
            info.setThundering(false);
            info.setRainTime(Integer.MAX_VALUE / 2);
            info.setThunderTime(Integer.MAX_VALUE / 2);
        }
    }

    /** Blocks that wanted random ticks before they were stopped, to give them back when the world is left. */
    private static final Map<Block, Boolean> RANDOM_TICKS = new IdentityHashMap<>();

    /**
     * No block gets random ticks: the game has no setting for it in this version, so each block's own flag is turned
     * off while the world is open (one world at a time on a server: every dimension of it is the same type).
     */
    private static void stopRandomTicks() {
        Field f = randomTickField();
        if (f == null || !RANDOM_TICKS.isEmpty()) {
            return;
        }
        for (Object o : Block.blockRegistry) {
            try {
                if (f.getBoolean(o)) {
                    f.setBoolean(o, false);
                    RANDOM_TICKS.put((Block) o, Boolean.TRUE);
                }
            } catch (Throwable ignored) {}
        }
        WayFarMap.LOG.info("All blocks world: random ticks stopped for {} blocks", RANDOM_TICKS.size());
    }

    private static void restoreRandomTicks() {
        Field f = randomTickField();
        if (f == null) {
            return;
        }
        for (Block b : RANDOM_TICKS.keySet()) {
            try {
                f.setBoolean(b, true);
            } catch (Throwable ignored) {}
        }
        RANDOM_TICKS.clear();
    }

    private static Field randomTickField() {
        try {
            return ReflectionHelper.findField(Block.class, "needsRandomTick", "field_149789_z");
        } catch (Throwable t) {
            WayFarMap.LOG.warn("All blocks world: random ticks can't be stopped", t);
            return null;
        }
    }

    // ---------------------------------------------------------------- broken tile entities

    /**
     * Some tile entities, placed with no player and never set up, keep an empty value in what they save or send to the
     * players: writing it then fails, and the server stops ("Ticking entity", a null tag in the tile's description
     * packet). Each one is tried as it is placed, when its chunk is loaded, and then again in turns while the world
     * runs; one that fails is taken out with its block, and the log says which.
     */
    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        World w = event.world;
        if (w == null || w.isRemote || !isOurs(w)) {
            return;
        }
        for (Object o : new ArrayList<Object>(event.getChunk().chunkTileEntityMap.values())) {
            removeIfBroken(w, (TileEntity) o);
        }
    }

    /** Tiles tried per tick: about 1200 a second, all of them within some seconds. */
    private static final int TILES_PER_TICK = 64;
    private static int nextTile;

    private static void checkSomeTiles(World w) {
        List<?> tiles = w.loadedTileEntityList;
        if (tiles.isEmpty()) {
            return;
        }
        List<TileEntity> some = new ArrayList<>(TILES_PER_TICK);
        for (int i = 0; i < TILES_PER_TICK && i < tiles.size(); i++) {
            if (nextTile >= tiles.size()) {
                nextTile = 0;
            }
            some.add((TileEntity) tiles.get(nextTile++));
        }
        for (TileEntity te : some) {
            removeIfBroken(w, te);
        }
    }

    /** The tiles a just placed block made: its own, and those of its other parts (doors, beds, small multiblocks). */
    private static void checkPlaced(World w, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    TileEntity te = w.getTileEntity(x + dx, y + dy, z + dz);
                    if (te != null) {
                        removeIfBroken(w, te);
                    }
                }
            }
        }
    }

    private static final OutputStream NOWHERE = new OutputStream() {

        @Override
        public void write(int b) {}

        @Override
        public void write(byte[] b, int off, int len) {}
    };

    private static void removeIfBroken(World w, TileEntity te) {
        if (te == null || te.isInvalid() || te.getWorldObj() != w) {
            return;
        }
        String broken = null;
        try {
            Packet p = te.getDescriptionPacket();
            if (p != null) {
                p.writePacketData(new PacketBuffer(Unpooled.buffer()));
            }
        } catch (Throwable t) {
            broken = "its packet to the players: " + t;
        }
        if (broken == null) {
            try {
                NBTTagCompound tag = new NBTTagCompound();
                te.writeToNBT(tag);
                CompressedStreamTools.write(tag, new DataOutputStream(NOWHERE));
            } catch (Throwable t) {
                broken = "saving it: " + t;
            }
        }
        if (broken == null) {
            return;
        }
        int x = te.xCoord, y = te.yCoord, z = te.zCoord;
        Block b = w.getBlock(x, y, z);
        GameRegistry.UniqueIdentifier u = GameRegistry.findUniqueIdentifierFor(b);
        WayFarMap.LOG.warn(
            "All blocks world: removed {}@{} ({}) at {} {} {}, writing failed in {}",
            u,
            w.getBlockMetadata(x, y, z),
            te.getClass()
                .getName(),
            x,
            y,
            z,
            broken);
        try {
            // The tile first: so the block's breaking doesn't use it.
            w.removeTileEntity(x, y, z);
        } catch (Throwable ignored) {}
        try {
            w.setBlock(x, y, z, Blocks.air, 0, 2);
        } catch (Throwable ignored) {}
        try {
            // Should the block's breaking have left it.
            w.removeTileEntity(x, y, z);
        } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------- the floor

    /** Bedrock at {@link #FLOOR}, nothing else; plains everywhere. */
    private static final class Provider implements IChunkProvider {

        private final World world;

        Provider(World world) {
            this.world = world;
        }

        @Override
        public Chunk provideChunk(int cx, int cz) {
            Chunk chunk = new Chunk(world, cx, cz);
            ExtendedBlockStorage storage = new ExtendedBlockStorage(FLOOR & ~15, !world.provider.hasNoSky);
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    storage.func_150818_a(x, FLOOR & 15, z, Blocks.bedrock);
                }
            }
            chunk.getBlockStorageArray()[FLOOR >> 4] = storage;
            // The biomes are left unset: the chunk asks the chunk manager (plains) for them. EndlessIDs forbids the
            // array.
            chunk.generateSkylightMap();
            return chunk;
        }

        @Override
        public Chunk loadChunk(int cx, int cz) {
            return provideChunk(cx, cz);
        }

        @Override
        public boolean chunkExists(int cx, int cz) {
            return true;
        }

        @Override
        public void populate(IChunkProvider provider, int cx, int cz) {
            // The blocks come last of all generation (Placer).
        }

        @Override
        public boolean saveChunks(boolean all, IProgressUpdate progress) {
            return true;
        }

        @Override
        public boolean unloadQueuedChunks() {
            return false;
        }

        @Override
        public boolean canSave() {
            return true;
        }

        @Override
        public String makeString() {
            return "WayFarMapAllBlocks";
        }

        @Override
        public List<BiomeGenBase.SpawnListEntry> getPossibleCreatures(EnumCreatureType type, int x, int y, int z) {
            return world.getBiomeGenForCoords(x, z)
                .getSpawnableList(type);
        }

        @Override
        public ChunkPosition func_147416_a(World w, String structure, int x, int y, int z) {
            return null;
        }

        @Override
        public int getLoadedChunkCount() {
            return 0;
        }

        @Override
        public void recreateStructures(int cx, int cz) {}

        @Override
        public void saveExtraData() {}
    }

    // ---------------------------------------------------------------- the blocks

    /** One thing to place: a block item's kind, another item that places a block, or a fluid. */
    private static final class Entry {

        final String label;
        final ItemStack stack;
        final Block fluid;

        Entry(String label, ItemStack stack, Block fluid) {
            this.label = label;
            this.stack = stack;
            this.fluid = fluid;
        }
    }

    /** Everything to place, in order; made once, when the first chunk wants it (all mods are loaded by then). */
    private static List<Entry> entries;

    private static synchronized List<Entry> entries() {
        if (entries == null) {
            entries = collect();
            WayFarMap.LOG.info(
                "All blocks world: {} blocks, {} rows of {} from 0, {}, 0",
                entries.size(),
                (entries.size() + ROW - 1) / ROW,
                ROW,
                FLOOR + 1);
        }
        return entries;
    }

    /**
     * Places each chunk's share of the blocks, after every other generator has run for the chunk. As the game's own
     * decoration, it works on the 16 x 16 blocks from the chunk's middle on (8 to 23): the four chunks they lie in are
     * all there while it runs, so placing a block next to a chunk's edge loads no other chunk.
     */
    private static final class Placer implements IWorldGenerator {

        @Override
        public void generate(Random random, int cx, int cz, World world, IChunkProvider generator,
            IChunkProvider provider) {
            if (!(generator instanceof Provider) || !(world instanceof WorldServer)) {
                return;
            }
            int x0 = (cx << 4) + 8, z0 = (cz << 4) + 8;
            clear(world, x0, z0);
            List<Entry> all = entries();
            FakePlayer fake = null;
            for (int z = z0; z < z0 + 16; z += SPACING) {
                for (int x = x0; x < x0 + 16; x += SPACING) {
                    int index = (z / SPACING) * ROW + x / SPACING;
                    if (x < 0 || z < 0 || x / SPACING >= ROW || index >= all.size()) {
                        continue;
                    }
                    if (fake == null) {
                        fake = FakePlayerFactory.getMinecraft((WorldServer) world);
                    }
                    place((WorldServer) world, fake, all.get(index), x, FLOOR + 1, z);
                }
            }
        }

        /** What other generation put there goes: only the floor stays. */
        private static void clear(World world, int x0, int z0) {
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    for (int y = 0; y < 256; y++) {
                        if (y != FLOOR && world.getBlock(x, y, z) != Blocks.air) {
                            world.setBlock(x, y, z, Blocks.air, 0, 2);
                        }
                    }
                }
            }
        }
    }

    private static void place(WorldServer w, FakePlayer fake, Entry e, int x, int y, int z) {
        try {
            if (e.fluid != null) {
                // Shut in: glass on its four sides and over it, so it neither flows nor rises.
                Block glass = Blocks.glass;
                w.setBlock(x - 1, y, z, glass, 0, 2);
                w.setBlock(x + 1, y, z, glass, 0, 2);
                w.setBlock(x, y, z - 1, glass, 0, 2);
                w.setBlock(x, y, z + 1, glass, 0, 2);
                w.setBlock(x, y + 1, z, glass, 0, 2);
                w.setBlock(x, y, z, e.fluid, 0, 2);
                return;
            }
            ItemStack copy = e.stack.copy();
            // Standing south of it, looking north and a little down, as a player placing it on the floor.
            fake.setLocationAndAngles(x + 0.5, y, z + 2.5, 180F, 30F);
            fake.rotationYawHead = 180F;
            fake.setCurrentItemOrArmor(0, copy);
            Item item = copy.getItem();
            if (item instanceof ItemBlock) {
                ItemBlock ib = (ItemBlock) item;
                Block b = Block.getBlockFromItem(ib);
                int meta = b.onBlockPlaced(w, x, y, z, 1, 0.5F, 1F, 0.5F, ib.getMetadata(copy.getItemDamage()));
                ib.placeBlockAt(copy, fake, w, x, y, z, 1, 0.5F, 1F, 0.5F, meta);
            } else {
                // Doors, beds, heads, cakes and the like: used on the top of the floor, as a player would.
                item.onItemUse(copy, fake, w, x, y - 1, z, 1, 0.5F, 1F, 0.5F);
            }
            checkPlaced(w, x, y, z);
        } catch (Throwable t) {
            WayFarMap.LOG.warn("All blocks world: could not place {} at {} {} {}: {}", e.label, x, y, z, t.toString());
            try {
                w.setBlock(x, y, z, Blocks.air, 0, 2);
            } catch (Throwable ignored) {}
        } finally {
            fake.setCurrentItemOrArmor(0, null);
        }
    }

    /**
     * Every block item's kinds, the items that place a block without being block items (doors, beds, heads, sugar
     * cane, cakes, repeaters, wire: the ones whose block can't stand on bedrock aren't placed), and every fluid with a
     * block; by mod, then by name and kind, so the order is the same each time with the same mods.
     */
    private static List<Entry> collect() {
        List<Entry> found = new ArrayList<>();
        for (Object o : Item.itemRegistry) {
            Item item = (Item) o;
            boolean placesBlock = item instanceof ItemBlock || item instanceof ItemDoor
                || item instanceof ItemBed
                || item instanceof ItemSkull
                || item instanceof ItemReed;
            if (!placesBlock) {
                continue;
            }
            if (item instanceof ItemBlock) {
                Block block = Block.getBlockFromItem(item);
                if (block == null || block == Blocks.air || block instanceof BlockLiquid) {
                    continue;
                }
            }
            String id = Item.itemRegistry.getNameForObject(item);
            if (id == null || UNSAFE.matcher(id + " " + safeName(item))
                .find()) {
                WayFarMap.LOG.info("All blocks world: left out (acts on the world by itself): {}", id);
                continue;
            }
            for (ItemStack s : kinds(item)) {
                if (s != null && s.getItem() == item && !isDebug(s)) {
                    found.add(new Entry(id + "@" + s.getItemDamage(), s, null));
                }
            }
        }
        for (Fluid f : FluidRegistry.getRegisteredFluids()
            .values()) {
            Block b = f.getBlock();
            if (b != null && !UNSAFE.matcher(f.getName())
                .find()) {
                GameRegistry.UniqueIdentifier u = GameRegistry.findUniqueIdentifierFor(b);
                found.add(new Entry((u == null ? "minecraft" : u.modId) + ":~fluid:" + f.getName(), null, b));
            }
        }
        found.sort(
            Comparator.comparing((Entry e) -> mod(e.label))
                .thenComparing(e -> e.label, AllBlocksWorld::natural));
        return found;
    }

    /** The kinds of an item as the creative menu lists them; on a dedicated server (no menu) its first 16 kinds. */
    private static List<ItemStack> kinds(Item item) {
        List<ItemStack> subs = new ArrayList<>();
        try {
            item.getSubItems(item, item.getCreativeTab(), subs);
        } catch (Throwable t) {
            subs.clear();
            int n = item.getHasSubtypes() ? 16 : 1;
            for (int meta = 0; meta < n; meta++) {
                subs.add(new ItemStack(item, 1, meta));
            }
        }
        if (subs.isEmpty()) {
            subs.add(new ItemStack(item));
        }
        return subs;
    }

    private static String mod(String label) {
        int colon = label.indexOf(':');
        return colon < 0 ? "minecraft" : label.substring(0, colon);
    }

    /** Names in order, the kind's number as a number ({@code @2} before {@code @10}). */
    private static int natural(String a, String b) {
        int at = a.lastIndexOf('@'), bt = b.lastIndexOf('@');
        if (at > 0 && bt > 0) {
            int c = a.substring(0, at)
                .compareTo(b.substring(0, bt));
            if (c != 0) {
                return c;
            }
            try {
                return Integer.compare(Integer.parseInt(a.substring(at + 1)), Integer.parseInt(b.substring(bt + 1)));
            } catch (NumberFormatException ignored) {}
        }
        return a.compareTo(b);
    }

    private static String safeName(Item item) {
        try {
            return item.getUnlocalizedName();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Debug tools, by their own name: GregTech's structure writer crashed the game when placed. */
    private static boolean isDebug(ItemStack s) {
        try {
            return s.getUnlocalizedName()
                .toLowerCase()
                .contains("debug");
        } catch (Throwable t) {
            return false;
        }
    }
}
