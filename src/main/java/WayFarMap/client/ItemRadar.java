package WayFarMap.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import WayFarMap.Config;
import WayFarMap.client.map.ChunkScanner;
import cpw.mods.fml.common.registry.GameData;

/**
 * The item radar: the items lying on the ground (and experience orbs) near the player, for the maps. Gathered from the
 * entities the client knows every few ticks, not every frame, and those of the same kind lying together put in one
 * pile with their count. The client only knows the entities near it, so it is a radar around the player, not a search
 * of the whole map.
 */
public final class ItemRadar {

    /** Ticks between two looks at the entities. */
    private static final int SCAN_TICKS = 5;
    /** Items this close to each other (in blocks, each way) are one pile. */
    private static final double PILE_DISTANCE = 1.5;
    /** At most this many entities are looked at (a huge farm of dropped items). */
    private static final int MAX_ENTITIES = 2048;
    /** Data watcher slot of an item entity's stack. */
    private static final int ITEM_SLOT = 10;
    /** Ticks an experience orb lies before it vanishes. */
    private static final int XP_LIFESPAN = 6000;
    /** Ticks left before an item vanishes below which its icon blinks (50 seconds). */
    public static final int BLINK_TICKS = 1000;

    /** One icon on the map: an item (or a pile of the same item), or experience orbs. */
    public static final class Drop {

        /** The item; null for experience orbs. */
        public final ItemStack stack;
        /** Items in the pile, or the experience of the orbs. */
        public int count;
        /** Where it lies: the middle of the pile. */
        public double x, y, z;
        /** Ticks until the first of the pile vanishes, as far as the client knows (it counts from when it saw it). */
        public int ticksLeft = Integer.MAX_VALUE;
        private int members;

        Drop(ItemStack stack) {
            this.stack = stack;
        }

        public boolean isXp() {
            return stack == null;
        }

        void add(double ex, double ey, double ez, int amount, int left) {
            members++;
            x += (ex - x) / members;
            y += (ey - y) / members;
            z += (ez - z) / members;
            count += amount;
            ticksLeft = Math.min(ticksLeft, left);
        }

        boolean sameKind(ItemStack other) {
            if (stack == null || other == null) {
                return stack == other;
            }
            return stack.getItem() == other.getItem() && stack.getItemDamage() == other.getItemDamage()
                && ItemStack.areItemStackTagsEqual(stack, other);
        }

        boolean near(double ex, double ey, double ez) {
            return Math.abs(ex - x) <= PILE_DISTANCE && Math.abs(ey - y) <= PILE_DISTANCE
                && Math.abs(ez - z) <= PILE_DISTANCE;
        }
    }

    private static List<Drop> drops = Collections.emptyList();
    private static long scannedAt;
    private static World scannedWorld;
    /** The settings the last look was made with: looked at again at once when they change. */
    private static String scannedWith = "";

    /** The junk list as last read from {@link Config#itemJunk}, and what it was read from. */
    private static Set<String> junk = Collections.emptySet();
    private static String junkSource;

    private ItemRadar() {}

    /** The items near the player, looked at again every few ticks. Empty while there is no world. */
    public static List<Drop> drops(Minecraft mc) {
        World world = mc.theWorld;
        if (world == null || mc.thePlayer == null) {
            drops = Collections.emptyList();
            scannedWorld = null;
            return drops;
        }
        long now = world.getTotalWorldTime();
        String with = Config.itemRange + ":"
            + Config.itemMinAge
            + ":"
            + Config.itemGroup
            + ":"
            + Config.itemXpOrbs
            + ":"
            + Config.itemHideJunk
            + ":"
            + Config.itemJunk
            + ":"
            + Config.entityVerticalRange;
        if (world != scannedWorld || now - scannedAt >= SCAN_TICKS || now < scannedAt || !with.equals(scannedWith)) {
            scannedWorld = world;
            scannedAt = now;
            scannedWith = with;
            drops = scan(mc, world);
        }
        return drops;
    }

    /** Forgets the items of the world left. */
    public static void reset() {
        drops = Collections.emptyList();
        scannedWorld = null;
    }

    private static List<Drop> scan(Minecraft mc, World world) {
        double px = mc.thePlayer.posX, py = mc.thePlayer.posY, pz = mc.thePlayer.posZ;
        double range = Config.itemRange, rangeSq = range * range;
        Set<String> hidden = Config.itemHideJunk ? junk() : Collections.<String>emptySet();
        List<Drop> found = new ArrayList<>();
        List<?> entities = world.loadedEntityList;
        int looked = 0;
        for (int i = 0; i < entities.size() && looked < MAX_ENTITIES; i++) {
            Object o = entities.get(i);
            ItemStack stack;
            int amount, age, left;
            if (o instanceof EntityItem) {
                EntityItem entity = (EntityItem) o;
                if (entity.isDead) {
                    continue;
                }
                // Read straight from the entity's data: getEntityItem() logs an error for each one whose stack the
                // server hasn't sent yet.
                stack = entity.getDataWatcher()
                    .getWatchableObjectItemStack(ITEM_SLOT);
                if (stack == null || stack.getItem() == null) {
                    continue;
                }
                amount = Math.max(1, stack.stackSize);
                age = entity.age;
                left = entity.lifespan - entity.age;
            } else if (o instanceof EntityXPOrb && Config.itemXpOrbs) {
                EntityXPOrb orb = (EntityXPOrb) o;
                if (orb.isDead) {
                    continue;
                }
                stack = null;
                amount = Math.max(1, orb.getXpValue());
                age = orb.xpOrbAge;
                left = XP_LIFESPAN - orb.xpOrbAge;
            } else {
                continue;
            }
            looked++;
            net.minecraft.entity.Entity entity = (net.minecraft.entity.Entity) o;
            double dx = entity.posX - px, dz = entity.posZ - pz;
            if (dx * dx + dz * dz > rangeSq || Math.abs(entity.posY - py) > Config.entityVerticalRange
                || age < Config.itemMinAge) {
                continue;
            }
            // A leftover whose chunk the client no longer has (the server never said it was picked up).
            if (!ChunkScanner.isChunkReady(
                world,
                MathHelper.floor_double(entity.posX) >> 4,
                MathHelper.floor_double(entity.posZ) >> 4)) {
                continue;
            }
            if (stack != null && !hidden.isEmpty() && isJunk(stack, hidden)) {
                continue;
            }
            Drop pile = null;
            if (Config.itemGroup) {
                for (Drop drop : found) {
                    if (drop.sameKind(stack) && drop.near(entity.posX, entity.posY, entity.posZ)) {
                        pile = drop;
                        break;
                    }
                }
            }
            if (pile == null) {
                pile = new Drop(stack == null ? null : stack.copy());
                found.add(pile);
            }
            pile.add(entity.posX, entity.posY, entity.posZ, amount, Math.max(0, left));
        }
        return found;
    }

    /** The junk list, read again when the setting changes. */
    private static Set<String> junk() {
        String source = Config.itemJunk == null ? "" : Config.itemJunk;
        if (!source.equals(junkSource)) {
            Set<String> names = new HashSet<>();
            for (String part : source.split("[,;\\s]+")) {
                String name = part.trim()
                    .toLowerCase(Locale.ROOT);
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            junk = names;
            junkSource = source;
        }
        return junk;
    }

    /** Whether the item is on the junk list: by its registry name, or its name and meta. */
    private static boolean isJunk(ItemStack stack, Set<String> hidden) {
        String name = registryName(stack.getItem());
        if (name == null) {
            return false;
        }
        name = name.toLowerCase(Locale.ROOT);
        return hidden.contains(name) || hidden.contains(name + ":" + stack.getItemDamage());
    }

    private static String registryName(Item item) {
        Object name = GameData.getItemRegistry()
            .getNameForObject(item);
        return name == null ? null : name.toString();
    }
}
