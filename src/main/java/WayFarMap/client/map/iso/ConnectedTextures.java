package WayFarMap.client.map.iso;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;
import net.minecraft.world.IBlockAccess;

import WayFarMap.WayFarMap;

/**
 * Connected textures as the game draws them, where Angelica (MCPatcher's connected textures module) is installed:
 * glass without a frame between panes of the same glass, bookshelves, sandstone and whatever resource packs add. The
 * game swaps a block side's icon for its neighbours' while it draws blocks; the map asks for the block's icon itself,
 * and so drew every glass block of a window framed on its own (a grid where the game shows clear glass). Without
 * Angelica, or with the module off, the icon is the block's own.
 * <p>
 * The compact method (bartworks' glass, for one) swaps no icon: the game draws the side in four quarters, each a
 * quarter of one of five tiles chosen by the neighbours at that corner. For it {@link #icon} hands back the five
 * tiles, and the map draws the quarters itself ({@link FreeMesher}).
 */
final class ConnectedTextures {

    /** MCPatcher's {@code CTMUtils.getBlockIcon(icon, block, world, x, y, z, side)}; null without it. */
    private static final MethodHandle GET_ICON;
    /** The compact rule the last lookup on this thread found, its processor and that processor's five tiles. */
    private static final MethodHandle CURRENT_COMPACT, CLEAR_COMPACT, CONTEXT_COMPACT, PROCESSOR, SPRITES;
    private static volatile boolean failed, compactFailed;

    static {
        MethodHandle get = null, current = null, clear = null, compact = null, processor = null, sprites = null;
        try {
            Class<?> utils = Class.forName("com.prupe.mcpatcher.ctm.CTMUtils");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            get = lookup.findStatic(
                utils,
                "getBlockIcon",
                MethodType.methodType(
                    IIcon.class,
                    IIcon.class,
                    Block.class,
                    IBlockAccess.class,
                    int.class,
                    int.class,
                    int.class,
                    int.class));
            try {
                Class<?> context = Class.forName("com.prupe.mcpatcher.ctm.CTMUtils$CTMCompactContext");
                Class<?> rule = Class.forName("com.prupe.mcpatcher.ctm.TileOverrideImpl$CTMCompact");
                Class<?> quads = Class.forName("com.prupe.mcpatcher.ctm.CompactCtmQuadProcessor");
                current = lookup.findStatic(utils, "getCurrentCompact", MethodType.methodType(context));
                clear = lookup.findStatic(utils, "clearCurrentCompact", MethodType.methodType(void.class));
                compact = lookup.findVirtual(context, "compact", MethodType.methodType(rule));
                processor = lookup.findVirtual(rule, "getProcessor", MethodType.methodType(quads));
                Field f = quads.getDeclaredField("sprites");
                f.setAccessible(true);
                sprites = MethodHandles.lookup()
                    .unreflectGetter(f);
            } catch (Throwable t) {
                current = null;
                WayFarMap.LOG.info("3D map: MCPatcher's compact connected textures not found, drawn framed", t);
            }
        } catch (Throwable t) {
            get = null;
        }
        GET_ICON = get;
        CURRENT_COMPACT = current;
        CLEAR_COMPACT = clear;
        CONTEXT_COMPACT = compact;
        PROCESSOR = processor;
        SPRITES = sprites;
    }

    private ConnectedTextures() {}

    /** Whether connected textures can be asked for at all. */
    static boolean available() {
        return GET_ICON != null && !failed;
    }

    /**
     * Whether an atlas icon is one of the connected-texture tiles (MCPatcher loads them from {@code mcpatcher/ctm}).
     */
    static boolean isTile(IIcon icon) {
        String name = icon.getIconName();
        return name != null && name.contains("/ctm/");
    }

    /**
     * The icon the game draws on a side of the block at x y z of {@code world}, given the block's own. If the side is
     * drawn by the compact method, {@code compact[0]} is set to its five tiles (default, all joined, joined above and
     * below, joined left and right, inner corners) and the block's own icon is returned; else to null.
     */
    static IIcon icon(IIcon icon, Block block, IBlockAccess world, int x, int y, int z, int side, IIcon[][] compact) {
        if (compact != null) {
            compact[0] = null;
        }
        if (GET_ICON == null || failed || icon == null) {
            return icon;
        }
        boolean askCompact = compact != null && CURRENT_COMPACT != null && !compactFailed;
        try {
            if (askCompact) {
                CLEAR_COMPACT.invoke();
            }
            IIcon connected = (IIcon) GET_ICON.invoke(icon, block, world, x, y, z, side);
            if (askCompact) {
                compact[0] = compactTiles();
            }
            return connected == null ? icon : connected;
        } catch (Throwable t) {
            failed = true;
            WayFarMap.LOG.warn("Connected textures unavailable to the 3D map, blocks drawn with their own icons", t);
            return icon;
        }
    }

    /** The five tiles of the compact rule the lookup just found on this thread, null if none. */
    private static IIcon[] compactTiles() {
        try {
            Object context = CURRENT_COMPACT.invoke();
            if (context == null) {
                return null;
            }
            CLEAR_COMPACT.invoke();
            Object processor = PROCESSOR.invoke(CONTEXT_COMPACT.invoke(context));
            IIcon[] tiles = processor == null ? null : (IIcon[]) SPRITES.invoke(processor);
            return tiles != null && tiles.length >= 5 ? tiles : null;
        } catch (Throwable t) {
            compactFailed = true;
            WayFarMap.LOG.warn("3D map: compact connected textures unavailable, drawn framed", t);
            return null;
        }
    }
}
