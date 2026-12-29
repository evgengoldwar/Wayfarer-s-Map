package WayFarMap.client.map.iso;

import static WayFarMap.client.map.iso.BlockModels.QUAD;

import static WayFarMap.client.map.iso.ModelQuads.TEXTURE;
import static WayFarMap.client.map.iso.ModelQuads.unpos;
import static WayFarMap.client.map.iso.ModelQuads.icons;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.util.IIcon;

/** Derive and intern representative model colors for the distant view. */
final class ModelLod {

    private ModelLod() {}

    /** Average colors (ARGB) of textures of their own, by resource name; read once. */
    private static final ConcurrentHashMap<String, Integer> TEXTURE_COLORS = new ConcurrentHashMap<>();

    private static int textureColor(String name) {
        Integer known = TEXTURE_COLORS.get(name);
        if (known != null) {
            return known;
        }
        int value = 0xFF808080;
        try (java.io.InputStream in = Minecraft.getMinecraft()
            .getResourceManager()
            .getResource(new net.minecraft.util.ResourceLocation(name.substring(TEXTURE.length())))
            .getInputStream()) {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(in);
            if (image != null) {
                long r = 0, g = 0, b = 0, n = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int p = image.getRGB(x, y);
                        if (p >>> 24 < 128) {
                            continue;
                        }
                        r += p >> 16 & 255;
                        g += p >> 8 & 255;
                        b += p & 255;
                        n++;
                    }
                }
                if (n > 0) {
                    value = 0xFF000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
                }
            }
        } catch (Throwable t) {
            // Grey.
        }
        TEXTURE_COLORS.put(name, value);
        return value;
    }

    /** Colors from afar of models, by id: {top, side} ARGB; the id is kept in a palette key's high bits. */
    private static final ConcurrentHashMap<Long, Integer> LOD_IDS = new ConcurrentHashMap<>();
    private static volatile int[][] lodColors = new int[1][];
    private static final int MAX_LOD_IDS = 2047;

    /** A key from afar's colors, if it is a model's ({@link #lodKey}): {top, side}, else null. */
    static int[] lodColors(int key) {
        int id = key >>> 20;
        int[][] colors = lodColors;
        return id == 0 || id >= colors.length ? null : colors[id];
    }

    /**
     * The key a block drawn from its model has from afar: the block's key with its model's colors (top, sides, as
     * the model's textures and shades average) in the high bits; 0 if the model is small and thin (a rod, a lamp):
     * left out from afar rather than shown as a whole cube. -1 if not known yet (the atlas isn't read). Any thread.
     */
    static int lodKey(ChunkBlocks blocks, int model, int key) {
        int[] cache = blocks.modelLod;
        if (cache == null || cache.length != blocks.shapes()) {
            cache = new int[blocks.shapes()];
            blocks.modelLod = cache;
        }
        int shape = blocks.shape(model);
        int cached = cache[shape];
        if (cached != 0) {
            // Kept per shape: another block of the same shape has its own key, the same colors.
            return cached == Integer.MIN_VALUE ? 0 : cached >>> 20 == 0 ? key : (key & 0xFFFFF) | cached & ~0xFFFFF;
        }
        IIcon[] icons = icons(blocks);
        if (icons == null || !FreeBlocks.colorsReady()) {
            return -1;
        }
        int[] data = blocks.modelData;
        String[] names = blocks.modelSprites;
        float minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        float[] p = new float[12];
        for (int q = blocks.quadsFrom(model); q + QUAD <= blocks.quadsTo(model); q += QUAD) {
            int index = data[q] & 0xFFFFFF;
            if (index >= names.length || TessGuard.wild(data, q)) {
                continue;
            }
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c * 3] = unpos(data[b] >> 16);
                p[c * 3 + 1] = unpos(data[b]);
                p[c * 3 + 2] = unpos(data[b + 1] >> 16);
                minX = Math.min(minX, p[c * 3]);
                maxX = Math.max(maxX, p[c * 3]);
                minY = Math.min(minY, p[c * 3 + 1]);
                maxY = Math.max(maxY, p[c * 3 + 1]);
                minZ = Math.min(minZ, p[c * 3 + 2]);
                maxZ = Math.max(maxZ, p[c * 3 + 2]);
            }
        }
        // The colors as seen from outside, as up close: the quads on the outside of the model first (a tower of
        // hoppers shows their outer walls, not the dark insides). From afar the sides are shaded 0.6 and 0.8: the
        // sides' color is as bright as they are up close on average (as the game shades them, or as the model did).
        double[] top = new double[4], topIn = new double[4], sideIn = new double[4];
        // Per side (-x, +x, -z, +z): its outer quads.
        double[][] sides = new double[4][4];
        for (int q = blocks.quadsFrom(model); q + QUAD <= blocks.quadsTo(model); q += QUAD) {
            int index = data[q] & 0xFFFFFF;
            if (index >= names.length || TessGuard.wild(data, q)) {
                continue;
            }
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                p[c * 3] = unpos(data[b] >> 16);
                p[c * 3 + 1] = unpos(data[b]);
                p[c * 3 + 2] = unpos(data[b + 1] >> 16);
            }
            float ax = p[6] - p[0], ay = p[7] - p[1], az = p[8] - p[2];
            float bx = p[9] - p[3], by = p[10] - p[4], bz = p[11] - p[5];
            float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            double area = Math.sqrt(nx * nx + ny * ny + nz * nz) / 2;
            if (area < 1e-6) {
                continue;
            }
            double up = ny / (area * 2);
            float mx = (p[0] + p[3] + p[6] + p[9]) / 4, my = (p[1] + p[4] + p[7] + p[10]) / 4,
                mz = (p[2] + p[5] + p[8] + p[11]) / 4;
            boolean outer;
            int direction = -1;
            final float edge = 1 / 16f;
            if (Math.abs(nx) >= Math.abs(ny) && Math.abs(nx) >= Math.abs(nz)) {
                outer = nx > 0 ? mx >= maxX - edge : mx <= minX + edge;
                direction = nx > 0 ? 1 : 0;
            } else if (Math.abs(ny) >= Math.abs(nz)) {
                outer = ny > 0 ? my >= maxY - edge : my <= minY + edge;
            } else {
                outer = nz > 0 ? mz >= maxZ - edge : mz <= minZ + edge;
                direction = nz > 0 ? 3 : 2;
            }
            int texture = icons[index] != null ? FreeBlocks.average(icons[index]) : textureColor(names[index]);
            int r = 0, g = 0, bl = 0;
            for (int c = 0; c < 4; c++) {
                int color = data[q + 1 + c * 4 + 3];
                r += color >> 16 & 255;
                g += color >> 8 & 255;
                bl += color & 255;
            }
            if (data[q] >>> 24 == 1 && !(icons[index] != null ? FreeMesher.solid(data, q, icons[index])
                : textureColor(names[index]) >>> 24 == 255)) {
                // See-through (glass over a slope): from afar what is behind shows, as up close.
                continue;
            }
            double[] sum = up > 0.5 ? (outer ? top : topIn)
                : up < -0.5 ? null : outer && direction >= 0 ? sides[direction] : sideIn;
            if (sum == null) {
                continue;
            }
            // The corners' color as a tint only, without its brightness (the light and the shading at the corners,
            // which differ block by block): blocks of one look have one color from afar, which shades it itself.
            int brightest = Math.max(r, Math.max(g, bl));
            double unshade = brightest <= 0 ? 0 : 1.0 / brightest;
            sum[0] += (texture >> 16 & 255) * r * unshade * area;
            sum[1] += (texture >> 8 & 255) * g * unshade * area;
            sum[2] += (texture & 255) * bl * unshade * area;
            sum[3] += area;
        }
        if (top[3] <= 0) {
            top = topIn;
        }
        // The brightest side: the one seen from outside. The game darkens the sides against other blocks (a tower
        // of hoppers has dark sides against each other, hidden), not the ones in the open.
        double[] side = sideIn;
        double brightest = -1;
        for (double[] candidate : sides) {
            if (candidate[3] > 0) {
                double light = (candidate[0] + candidate[1] + candidate[2]) / candidate[3];
                if (light > brightest) {
                    brightest = light;
                    side = candidate;
                }
            }
        }
        int result;
        float ex = Math.max(0, Math.min(1, maxX) - Math.max(0, minX));
        float ey = Math.max(0, Math.min(1, maxY) - Math.max(0, minY));
        float ez = Math.max(0, Math.min(1, maxZ) - Math.max(0, minZ));
        // Long ones (a microblock strip or post, a pipe) are kept: lines of them show from afar, as up close.
        boolean thin = ex * ey * ez < 0.2f && Math.max(ex * ez, Math.max(ex * ey, ey * ez)) < 0.7f
            && (Math.max(ex, Math.max(ey, ez)) < 0.9f || ex * ey * ez < 1 / 80f);
        if (top[3] + side[3] <= 0 || thin) {
            result = Integer.MIN_VALUE;
        } else {
            double[] t = top[3] > 0 ? top : side, sd = side[3] > 0 ? side : top;
            int topColor = 0xFF000000 | (int) Math.min(255, t[0] / t[3]) << 16
                | (int) Math.min(255, t[1] / t[3]) << 8
                | (int) Math.min(255, t[2] / t[3]);
            int sideColor = 0xFF000000 | (int) Math.min(255, sd[0] / sd[3]) << 16
                | (int) Math.min(255, sd[1] / sd[3]) << 8
                | (int) Math.min(255, sd[2] / sd[3]);
            int id = lodId(topColor, sideColor);
            result = id == 0 ? key : (key & 0xFFFFF) | id << 20;
        }
        cache[shape] = result;
        return result == Integer.MIN_VALUE ? 0 : result;
    }

    private static int to444(int argb) {
        return (argb >> 20 & 15) << 8 | (argb >> 12 & 15) << 4 | (argb >> 4 & 15);
    }

    private static int nearestLodId(int top, int side) {
        int[][] colors = lodColors;
        int best = 0;
        long bestDistance = Long.MAX_VALUE;
        for (int id = 1; id < colors.length; id++) {
            long distance = distance(colors[id][0], top) + distance(colors[id][1], side);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = id;
            }
        }
        return best;
    }

    private static long distance(int a, int b) {
        long r = (a >> 16 & 255) - (b >> 16 & 255), g = (a >> 8 & 255) - (b >> 8 & 255), bl = (a & 255) - (b & 255);
        return r * r + g * g + bl * bl;
    }

    /** The id of a model's look from afar by its colors (top, sides). Any thread. */
    static int lodId(int top, int side) {
        // 4 bits a channel: colors only the light or the shading at the corners sets apart are one from afar (else
        // a big base fills the ids within seconds).
        long pair = (long) to444(top) << 12 | to444(side);
        Integer known = LOD_IDS.get(pair);
        if (known != null) {
            return known;
        }
        synchronized (LOD_IDS) {
            known = LOD_IDS.get(pair);
            if (known != null) {
                return known;
            }
            int id = lodColors.length;
            if (id > MAX_LOD_IDS) {
                // No room for more (lit models give many colors): the nearest kept, not the block's icon (a
                // machine's model then turned into its gray hull from afar, like stone).
                id = nearestLodId(top, side);
                LOD_IDS.put(pair, id);
                ViewLog.once("lodFull", "LOD_FULL", "colors from afar full (" + MAX_LOD_IDS + "): nearest ones used");
                return id;
            }
            int[][] grown = Arrays.copyOf(lodColors, id + 1);
            grown[id] = new int[] { top, side };
            lodColors = grown;
            LOD_IDS.put(pair, id);
            return id;
        }
    }
}
