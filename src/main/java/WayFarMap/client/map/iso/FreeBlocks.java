package WayFarMap.client.map.iso;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;

import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.BlockSnow;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraftforge.fluids.IFluidBlock;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import WayFarMap.WayFarMap;

/**
 * What the free 3D view knows of block kinds: how each is drawn up close (by the view's own builders off the render
 * thread, or by the game's block renderers on it), how it shows from afar and in the cut, and the average colors of
 * its textures. Shared by all threads; read-only once worked out.
 */
final class FreeBlocks {

    private FreeBlocks() {}

    // ---------------------------------------------------------------- how a block is drawn up close

    /** Nothing to draw (air, invisible blocks). */
    static final int DRAW_NONE = 0;
    /** A cube, drawn by the view's builders: stone, ores, logs, leaves, glass. */
    static final int DRAW_CUBE = 1;
    /** Water and lava. */
    static final int DRAW_LIQUID = 2;
    /** A snow layer. */
    static final int DRAW_SNOW = 3;
    /** Anything else: drawn by the game's renderer for it, on the render thread. */
    static final int DRAW_SPECIAL = 4;

    // ---------------------------------------------------------------- how a block shows from afar and in the cut

    /** Not seen from afar: plants, torches, rails. */
    static final int LOOK_NONE = 0;
    /** Solid, hides what is behind it and keeps the sky light out. */
    static final int LOOK_OPAQUE = 1;
    /** Solid with holes or see-through: leaves, glass, ice. */
    static final int LOOK_CUTOUT = 2;
    /** Water: see-through, drawn last. */
    static final int LOOK_WATER = 3;

    private static final int IDS = 1 << 16;
    /**
     * Per block key (id | meta << 16), 0 until worked out, else 1 + draw | look << 4 | opaque << 8 | tile entity
     * << 9.
     */
    private static final ConcurrentHashMap<Integer, Integer> KINDS = new ConcurrentHashMap<>();
    /** Fast path for the usual ids: same, by id * 16 + meta. */
    private static final byte[] FAST_DRAW = new byte[4096 * 16];
    private static final byte[] FAST_LOOK = new byte[4096 * 16];
    private static final byte[] FAST_OPAQUE = new byte[4096 * 16];

    /** Key of a cell's block: id | meta << 16. */
    static int key(int cell) {
        return cell & 0xFFFFF;
    }

    static int draw(int key) {
        return kind(key) & 15;
    }

    static int look(int key) {
        // Unlike close-up keys, the column palette reserves bits 20..31 for model colours.
        return kind(key & 0xFFFFF) >> 4 & 15;
    }

    /** Whether the block is a whole opaque cube (hides the sides of those next to it). */
    static boolean opaque(int key) {
        return (kind(key) >> 8 & 1) != 0;
    }

    /**
     * Whether a block of this kind has a tile entity: says so and makes one. Thaumcraft's stone devices say so for
     * every kind, but the top of an infusion pillar gets none: waited for, it held its chunk unfinished, a cube.
     */
    static boolean makesTileEntity(Block block, int meta) {
        try {
            if (!block.hasTileEntity(meta)) {
                return false;
            }
            net.minecraft.world.World world = net.minecraft.client.Minecraft.getMinecraft().theWorld;
            return world == null || block.createTileEntity(world, meta) != null;
        } catch (Throwable t) {
            return true;
        }
    }

    /** Whether the block has a tile entity of this kind: what may be drawn from a recorded model of it. */
    static boolean tileEntity(int key) {
        return (kind(key) >> 9 & 1) != 0;
    }

    private static int kind(int key) {
        int id = key & 0xFFFF, meta = key >>> 16;
        if (id < 4096 && meta < 16) {
            int i = id << 4 | meta;
            int d = FAST_DRAW[i];
            if (d != 0) {
                return (d - 1) | (FAST_LOOK[i] << 4) | (FAST_OPAQUE[i] << 8);
            }
            int k = work(id, meta);
            FAST_LOOK[i] = (byte) (k >> 4 & 15);
            FAST_OPAQUE[i] = (byte) (k >> 8 & 3);
            FAST_DRAW[i] = (byte) ((k & 15) + 1);
            return k;
        }
        Integer known = KINDS.get(key);
        if (known != null) {
            return known;
        }
        int k = work(id, meta);
        KINDS.put(key, k);
        return k;
    }

    /** Works out a block's kinds (any thread: only reads the block's constant properties). */
    private static int work(int id, int meta) {
        Block block = id == 0 ? null : Block.getBlockById(id);
        if (block == null || block == Blocks.air) {
            return DRAW_NONE | LOOK_NONE << 4;
        }
        int draw, look;
        boolean opaque = false;
        boolean tile = false;
        try {
            Material material = block.getMaterial();
            int type = block.getRenderType();
            opaque = block.isOpaqueCube();
            tile = makesTileEntity(block, meta);
            boolean full = block.getBlockBoundsMinX() == 0 && block.getBlockBoundsMinY() == 0
                && block.getBlockBoundsMinZ() == 0
                && block.getBlockBoundsMaxX() == 1
                && block.getBlockBoundsMaxY() == 1
                && block.getBlockBoundsMaxZ() == 1;
            if (block instanceof BlockLiquid) {
                draw = DRAW_LIQUID;
                look = block.getRenderBlockPass() == 1 || material == Material.water ? LOOK_WATER : LOOK_OPAQUE;
            } else if (block instanceof IFluidBlock || material.isLiquid()) {
                draw = DRAW_SPECIAL;
                look = block.getRenderBlockPass() == 1 ? LOOK_WATER : LOOK_OPAQUE;
            } else if (block == Blocks.snow_layer || block instanceof BlockSnow) {
                draw = block == Blocks.snow_layer ? DRAW_SNOW : DRAW_SPECIAL;
                look = LOOK_OPAQUE;
            } else if (!tile && (type == 0 || type == 31 || type == 39)
                && (opaque || full && block.renderAsNormalBlock())) {
                    // Not one with a tile entity: its sides are often its state's (a formed Railcraft oven has one
                    // window,
                    // not one on each block, as the icon of its kind has), made as the game draws it.
                    // Not by its bounds alone: those of the block as made, whatever its state (trapdoors and buttons
                    // are whole blocks until placed, and were drawn as cubes); one that isn't drawn as a normal block
                    // is
                    // made as the game draws it.
                    draw = DRAW_CUBE;
                    // Drawn in the see-through pass (tinted glass): from afar what is behind shows, as up close, not a
                    // cube of its color (dark glass turned into stone).
                    look = opaque ? LOOK_OPAQUE : block.getRenderBlockPass() == 1 ? LOOK_NONE : LOOK_CUTOUT;
                } else if (type < 0 && !tile) {
                    // Drawn by no renderer, its tile entity none (one it says it has, but never makes: the hidden parts
                    // of
                    // Thaumcraft's advanced alchemical furnace): nothing.
                    draw = DRAW_NONE;
                    look = LOOK_NONE;
                } else {
                    draw = DRAW_SPECIAL;
                    if (block instanceof BlockSlab || material == Material.craftedSnow) {
                        look = LOOK_OPAQUE;
                    } else if (!material.isSolid() || type == 1 || type == 6 || type == 8 || type == 9 || type == 20) {
                        look = LOOK_NONE;
                    } else {
                        look = LOOK_OPAQUE;
                    }
                }
        } catch (Throwable t) {
            draw = DRAW_SPECIAL;
            look = LOOK_OPAQUE;
        }
        return draw | look << 4 | (opaque ? 1 : 0) << 8 | (tile ? 1 : 0) << 9;
    }

    /** Forgets what was worked out (blocks may change with resource packs, not usually). */
    static void clear() {
        KINDS.clear();
        Arrays.fill(FAST_DRAW, (byte) 0);
    }

    // ---------------------------------------------------------------- icons

    /** A block's icon for a side by its metadata, null if it has none. Any thread. */
    static IIcon icon(int key, int side) {
        try {
            Block block = Block.getBlockById(key & 0xFFFF);
            return block == null ? null : block.getIcon(side, key >>> 16);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- average colors of icons

    /** One atlas and its derived colors per pipeline. Publish the pixels last. */
    static final class Colors {

        volatile int[] atlas;
        int atlasWidth, atlasHeight, atlasShift;
        TextureMap atlasMap;
        final ConcurrentHashMap<IIcon, Integer> averages = new ConcurrentHashMap<>();
        // Run indices in FreeColumns are unsigned shorts, stable for the life of the game.
        final AtomicIntegerArray tops = new AtomicIntegerArray(1 << 16);
        final AtomicIntegerArray sides = new AtomicIntegerArray(1 << 16);

        boolean cacheable() {
            return atlas != null && atlasShift < 31;
        }
    }

    private static volatile Colors current = new Colors();
    private static final ThreadLocal<Colors> BUILDER = new ThreadLocal<>();

    static Colors colors() {
        Colors builder = BUILDER.get();
        return builder != null ? builder : current;
    }

    /** BlockModels and the mesher also ask for colors indirectly while building a job. */
    static void withColors(Colors colors, Runnable work) {
        BUILDER.set(colors);
        try {
            work.run();
        } finally {
            BUILDER.remove();
        }
    }

    static boolean colorsReady() {
        return colors().atlas != null;
    }

    static void clearColors() {
        current = new Colors();
    }

    static TextureMap atlasMap() {
        Colors colors = colors();
        return colors.atlas == null ? null : colors.atlasMap;
    }

    /** Reads the block atlas for average colors, once. Render thread. */
    static void prepareColors() {
        Colors colors = current;
        if (colors.atlas != null) {
            return;
        }
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            Minecraft.getMinecraft()
                .getTextureManager()
                .bindTexture(TextureMap.locationBlocksTexture);
            int width0 = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int height0 = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (width0 <= 0 || height0 <= 0) {
                return;
            }
            // The level where an icon of 16 pixels is 4 (or the most reduced one there is).
            int level = 0;
            // Some state trackers report calculated widths even for mip levels the game did not allocate.
            int lastLevel = Math.min(2, Minecraft.getMinecraft().gameSettings.mipmapLevels);
            for (int l = 1; l <= lastLevel; l++) {
                if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, l, GL11.GL_TEXTURE_WIDTH) > 0) {
                    level = l;
                }
            }
            int width = Math.max(1, width0 >> level), height = Math.max(1, height0 >> level);
            int[] pixels;
            if ((long) width * height <= 16L << 20) {
                ByteBuffer buffer = BufferUtils.createByteBuffer(width * height * 4);
                readColors(level, width, height, buffer);
                IntBuffer ints = buffer.order(ByteOrder.nativeOrder())
                    .asIntBuffer();
                pixels = new int[width * height];
                ints.get(pixels);
            } else {
                // Far too big to read whole: grey, the view still works.
                width = 1;
                height = 1;
                level = 31;
                pixels = new int[] { 0xFF808080 };
            }
            colors.atlasWidth = width;
            colors.atlasHeight = height;
            colors.atlasShift = level;
            Object map = Minecraft.getMinecraft()
                .getTextureManager()
                .getTexture(TextureMap.locationBlocksTexture);
            colors.atlasMap = map instanceof TextureMap ? (TextureMap) map : null;
            colors.atlas = pixels;
            WayFarMap.LOG
                .info("Free 3D view: block atlas {}x{} read at level {} for colors from afar", width0, height0, level);
        } catch (Throwable t) {
            WayFarMap.LOG.warn("Free 3D view: could not read the block atlas", t);
            colors.atlasWidth = 1;
            colors.atlasHeight = 1;
            colors.atlasShift = 31;
            colors.atlas = new int[] { 0xFF808080 };
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
        }
    }

    /**
     * Read only the chosen mip through a temporary read framebuffer. Getting the texture directly can
     * stall the next animation updates of the main atlas. No draw target or atlas contents are changed.
     */
    private static void readColors(int level, int width, int height, ByteBuffer buffer) {
        int target = GL11.GL_TEXTURE_2D;
        int format = GL11.glGetTexLevelParameteri(target, level, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        try {
            if (GLContext.getCapabilities().OpenGL30
                && (format == GL11.GL_RGBA8 || format == GL11.GL_RGBA || format == 4)
                && readFramebuffer(level, width, height, buffer)) {
                return;
            }
        } catch (RuntimeException | LinkageError e) {
            WayFarMap.LOG.warn("Free 3D view: cannot read atlas framebuffer, reading directly", e);
        }
        GL11.glGetTexImage(target, level, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
    }

    private static boolean readFramebuffer(int level, int width, int height, ByteBuffer buffer) {
        int atlas = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int framebuffer = GL30.glGenFramebuffers();
        if (framebuffer == 0) return false;
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(
                GL30.GL_READ_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D,
                atlas,
                level);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                WayFarMap.LOG
                    .debug("Free 3D view: atlas level {} framebuffer status {}, reading directly", level, status);
                return false;
            }
            GL11.glReadPixels(0, 0, width, height, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                WayFarMap.LOG.warn("Free 3D view: GL error {} reading atlas framebuffer, reading directly", error);
                return false;
            }
            WayFarMap.LOG.debug("Free 3D view: read atlas level {} through framebuffer", level);
            return true;
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
            GL30.glDeleteFramebuffers(framebuffer);
        }
    }

    /** Average color (ARGB, alpha the share of pixels that show) of an icon; grey if not known. Any thread. */
    static int average(IIcon icon) {
        if (icon == null) {
            return 0;
        }
        Colors colors = colors();
        if (!colors.cacheable()) {
            return 0xFF808080;
        }
        Integer known = colors.averages.get(icon);
        if (known != null) {
            return known;
        }
        int value = 0xFF808080;
        int[] pixels = colors.atlas;
        if (icon instanceof TextureAtlasSprite) {
            TextureAtlasSprite sprite = (TextureAtlasSprite) icon;
            int x0 = sprite.getOriginX() >> colors.atlasShift, y0 = sprite.getOriginY() >> colors.atlasShift;
            int x1 = Math.max(x0 + 1, (sprite.getOriginX() + sprite.getIconWidth()) >> colors.atlasShift);
            int y1 = Math.max(y0 + 1, (sprite.getOriginY() + sprite.getIconHeight()) >> colors.atlasShift);
            long r = 0, g = 0, b = 0, a = 0;
            int n = 0;
            for (int y = Math.max(0, y0); y < Math.min(colors.atlasHeight, y1); y++) {
                for (int x = Math.max(0, x0); x < Math.min(colors.atlasWidth, x1); x++) {
                    int p = pixels[y * colors.atlasWidth + x];
                    int alpha = p >>> 24;
                    r += (p >> 16 & 255) * alpha;
                    g += (p >> 8 & 255) * alpha;
                    b += (p & 255) * alpha;
                    a += alpha;
                    n++;
                }
            }
            if (a > 0) {
                value = (int) Math.min(255, a / Math.max(1, n)) << 24 | (int) (r / a) << 16
                    | (int) (g / a) << 8
                    | (int) (b / a);
            }
        } else {
            value = pixels[0];
        }
        colors.averages.put(icon, value);
        return value;
    }

    /** {@code color} (RGB) tinted by {@code tint} (RGB). */
    static int tint(int color, int tint) {
        int r = (color >> 16 & 255) * (tint >> 16 & 255) / 255;
        int g = (color >> 8 & 255) * (tint >> 8 & 255) / 255;
        int b = (color & 255) * (tint & 255) / 255;
        return r << 16 | g << 8 | b;
    }

    static short to565(int rgb) {
        return (short) ((rgb >> 19 & 31) << 11 | (rgb >> 10 & 63) << 5 | (rgb >> 3 & 31));
    }

    static int from565(short v) {
        int r = v >> 11 & 31, g = v >> 5 & 63, b = v & 31;
        return (r << 3 | r >> 2) << 16 | (g << 2 | g >> 4) << 8 | (b << 3 | b >> 2);
    }

    static int ids() {
        return IDS;
    }
}
