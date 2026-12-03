package WayFarMap.client.integration;

/**
 * The colors of the pollution layer, apart from Minecraft so they can be tried on their own. They follow what
 * GregTech (GTNH) does at each amount ({@code gregtech.common.pollution.Pollution}, {@code PollutionConfig}):
 * <ul>
 * <li>below {@link #SPREAD}: nothing but tinted water and leaves from 300 000; drawn faint from {@link #SHOWN_FROM}
 * <li>{@link #SPREAD} (400 000): it spreads to the chunks around, fog and smoke particles begin: yellow
 * <li>smog (550 000): weakness, slowness, mining fatigue: orange
 * <li>poison (750 000): nausea, poison, blindness, hunger: red-orange
 * <li>vegetation (1 000 000): plants die, blocks are damaged: red
 * <li>sour rain (2 000 000): rain turns cobblestone to gravel and gravel to sand: dark red
 * </ul>
 * The limits are GregTech's config ({@link #setLimits}); squares take the color of their step, the smooth look blends
 * between the steps, from the chunks' values blurred before they get a color (blurring colors would muddy the edges).
 */
public final class PollutionPicture {

    /** Pollution kept at all (below it a chunk counts as clean). */
    public static final int MIN = 1_000;
    /** Drawn from here, faint: tens of thousands are only the background a base leaves around it. */
    public static final int SHOWN_FROM = 100_000;
    /** GregTech spreads a chunk's pollution to its neighbours above this, and fog and smoke begin. */
    public static final int SPREAD = 400_000;
    /** The steps of what pollution does: none, spreading, smog, poison, vegetation dies, sour rain. */
    public static final int CLEAN = 0, SPREADING = 1, SMOG = 2, POISON = 3, VEGETATION = 4, SOUR_RAIN = 5;

    private static int smog = 550_000, poison = 750_000, vegetation = 1_000_000, sourRain = 2_000_000;
    /** Each step's color and opacity, from {@link #SHOWN_FROM} (faint yellow) up. */
    private static final int[] COLORS = { 0xFFF59D, 0xFFE600, 0xFF9100, 0xFF3D00, 0xE01010, 0x9A0000 };
    private static final int[] ALPHAS = { 55, 100, 130, 155, 175, 200 };
    /** Texels a chunk side in the smooth look, and the chunks of fading out around the polluted ones. */
    public static final int FACTOR = 4, PAD = 2;

    private PollutionPicture() {}

    /** GregTech's limits from its config, if they could be read; non-positive values keep the defaults. */
    public static void setLimits(int smogLimit, int poisonLimit, int vegetationLimit, int sourRainLimit) {
        if (smogLimit > 0) {
            smog = smogLimit;
        }
        if (poisonLimit > 0) {
            poison = poisonLimit;
        }
        if (vegetationLimit > 0) {
            vegetation = vegetationLimit;
        }
        if (sourRainLimit > 0) {
            sourRain = sourRainLimit;
        }
    }

    /** The amounts the steps start at: index {@link #SPREADING} to {@link #SOUR_RAIN}; {@link #CLEAN} at 0. */
    public static int limit(int step) {
        switch (step) {
            case SPREADING:
                return SPREAD;
            case SMOG:
                return smog;
            case POISON:
                return poison;
            case VEGETATION:
                return vegetation;
            case SOUR_RAIN:
                return sourRain;
            default:
                return 0;
        }
    }

    /** What the pollution does there, {@link #CLEAN} to {@link #SOUR_RAIN}. */
    public static int step(int pollution) {
        int step = CLEAN;
        for (int s = SPREADING; s <= SOUR_RAIN; s++) {
            if (pollution > limit(s)) {
                step = s;
            }
        }
        return step;
    }

    /** The anchors of the scale: {@link #SHOWN_FROM}, then each step's start. */
    private static double anchor(int i) {
        return i == 0 ? SHOWN_FROM : limit(i);
    }

    /**
     * Where the pollution is along the scale: 0 at {@link #SHOWN_FROM} and below, i + f between anchor i and i + 1,
     * {@code COLORS.length - 1} at sour rain and above.
     */
    private static double position(double pollution) {
        if (pollution <= SHOWN_FROM) {
            return 0;
        }
        int last = COLORS.length - 1;
        for (int i = 0; i < last; i++) {
            double from = anchor(i), to = anchor(i + 1);
            if (pollution < to) {
                return i + Math.max(0, (pollution - from) / (to - from));
            }
        }
        return last;
    }

    /** A chunk's square: the color and opacity of its step; clear below {@link #SHOWN_FROM}. */
    public static int chunkArgb(int pollution) {
        if (pollution <= SHOWN_FROM) {
            return 0;
        }
        int i = (int) Math.floor(position(pollution));
        return ALPHAS[i] << 24 | COLORS[i];
    }

    /** The smooth look at a value: blended between the steps, fading in from nothing at {@link #SHOWN_FROM}. */
    private static int smoothArgb(double pollution) {
        double p = position(pollution);
        int i = Math.min(COLORS.length - 2, (int) Math.floor(p));
        double f = Math.max(0, Math.min(1, p - i));
        int color = mix(COLORS[i], COLORS[i + 1], f);
        double alpha = ALPHAS[i] + (ALPHAS[i + 1] - ALPHAS[i]) * f;
        if (p < 1) {
            // From nothing at the edge to the first step's opacity, smoothly.
            double edge = p * p * (3 - 2 * p);
            alpha = edge * ALPHAS[1];
        }
        int a = (int) Math.round(alpha);
        // See-through texels in the palest color: black there would darken the fading edge.
        return a <= 0 ? COLORS[0] : a << 24 | color;
    }

    /**
     * The smooth look of a block of chunks: {@code pollution} has {@code w x h} chunks, row by row (0 where none is
     * known); the answer has {@link #FACTOR} texels a chunk side, ARGB, row by row. The values are spread between the
     * chunk centers, blurred, and only then colored.
     */
    public static int[] smooth(int[] pollution, int w, int h) {
        int tw = w * FACTOR, th = h * FACTOR;
        double[] fine = new double[tw * th];
        for (int ty = 0; ty < th; ty++) {
            // The texel's center in chunk units, chunk centers at whole numbers.
            double cy = (ty + 0.5) / FACTOR - 0.5;
            int y0 = (int) Math.floor(cy);
            double fy = cy - y0;
            for (int tx = 0; tx < tw; tx++) {
                double cx = (tx + 0.5) / FACTOR - 0.5;
                int x0 = (int) Math.floor(cx);
                double fx = cx - x0;
                double a = at(pollution, w, h, x0, y0), b = at(pollution, w, h, x0 + 1, y0);
                double c = at(pollution, w, h, x0, y0 + 1), d = at(pollution, w, h, x0 + 1, y0 + 1);
                fine[ty * tw + tx] = (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
            }
        }
        blur(fine, tw, th, FACTOR * 0.6);
        int[] argb = new int[tw * th];
        for (int i = 0; i < argb.length; i++) {
            argb[i] = smoothArgb(fine[i]);
        }
        return argb;
    }

    private static double at(int[] grid, int w, int h, int x, int y) {
        return x < 0 || y < 0 || x >= w || y >= h ? 0 : grid[y * w + x];
    }

    /** Gaussian blur, rows then columns, the edges taken as clear. */
    private static void blur(double[] grid, int w, int h, double sigma) {
        int radius = (int) Math.ceil(sigma * 2.5);
        double[] kernel = new double[2 * radius + 1];
        double sum = 0;
        for (int i = -radius; i <= radius; i++) {
            kernel[i + radius] = Math.exp(-i * i / (2 * sigma * sigma));
            sum += kernel[i + radius];
        }
        for (int i = 0; i < kernel.length; i++) {
            kernel[i] /= sum;
        }
        double[] tmp = new double[grid.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double v = 0;
                for (int k = -radius; k <= radius; k++) {
                    int xx = x + k;
                    if (xx >= 0 && xx < w) {
                        v += grid[y * w + xx] * kernel[k + radius];
                    }
                }
                tmp[y * w + x] = v;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double v = 0;
                for (int k = -radius; k <= radius; k++) {
                    int yy = y + k;
                    if (yy >= 0 && yy < h) {
                        v += tmp[yy * w + x] * kernel[k + radius];
                    }
                }
                grid[y * w + x] = v;
            }
        }
    }

    private static int mix(int from, int to, double t) {
        int color = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = from >> shift & 0xFF, b = to >> shift & 0xFF;
            color |= (int) Math.round(a + (b - a) * t) << shift;
        }
        return color;
    }
}
