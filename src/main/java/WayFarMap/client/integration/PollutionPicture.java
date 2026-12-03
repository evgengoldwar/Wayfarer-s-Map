package WayFarMap.client.integration;

/**
 * The colors of the pollution layer, apart from Minecraft so they can be tried on their own: how polluted a chunk
 * looks (a share of the scale, by the square root), its color from yellow
 * through amber and orange to red, and the smooth look, made from the chunks' values blurred before they get a color
 * (blurring colors would turn the edges muddy).
 */
public final class PollutionPicture {

    /** Pollution kept at all (below it a chunk counts as clean), and the top of the scale. */
    public static final int MIN = 1_000, MAX = 1_500_000;
    /**
     * Pollution from which a chunk is drawn: the background a base spreads around (tens of thousands) is left clear,
     * so the layer shows where it is really polluted, not the whole loaded area.
     */
    public static final int SHOWN_FROM = 50_000;
    private static final double SHOWN_SHARE = Math.sqrt(SHOWN_FROM / (double) MAX);
    /** Points of the scale and their colors: warm and bright, nothing dark that would muddy what is under it. */
    private static final double[] STOPS = { 0.0, 0.35, 0.65, 1.0 };
    private static final int[] COLORS = { 0xFFEB3B, 0xFFA000, 0xFF5722, 0xE0201B };
    /** Texels a chunk side in the smooth look, and the chunks of fading out around the polluted ones. */
    public static final int FACTOR = 4, PAD = 2;

    private PollutionPicture() {}

    /** How far along the scale: the square root of the share of {@link #MAX}, 1 at it and over. */
    public static double share(int pollution) {
        if (pollution <= MIN) {
            return 0;
        }
        return Math.sqrt(Math.min(1, pollution / (double) MAX));
    }

    /** The color along the scale (RGB). */
    public static int color(double share) {
        double t = Math.max(0, Math.min(1, share));
        int i = 0;
        while (i + 2 < STOPS.length && t > STOPS[i + 1]) {
            i++;
        }
        double f = (t - STOPS[i]) / (STOPS[i + 1] - STOPS[i]);
        return mix(COLORS[i], COLORS[i + 1], Math.max(0, Math.min(1, f)));
    }

    /** How far along what is drawn: 0 at {@link #SHOWN_FROM} and below, 1 at the top. */
    private static double shown(double share) {
        return Math.max(0, Math.min(1, (share - SHOWN_SHARE) / (1 - SHOWN_SHARE)));
    }

    /** A chunk's square, clear below {@link #SHOWN_FROM}; a little see-through even at the top. */
    public static int chunkArgb(int pollution) {
        double t = share(pollution);
        if (t <= SHOWN_SHARE) {
            return 0;
        }
        double s = shown(t);
        int alpha = (int) Math.round(70 + 120 * s);
        return alpha << 24 | color(s);
    }

    /** The smooth look's color and opacity: from nothing at the edge, so the cloud fades out without a step. */
    private static int smoothArgb(double share) {
        double s = shown(share);
        double edge = Math.min(1, s / 0.25);
        edge = edge * edge * (3 - 2 * edge);
        int alpha = (int) Math.round(edge * (105 + 95 * s));
        // See-through texels in the palest color: black there would darken the fading edge.
        return alpha <= 0 ? COLORS[0] : alpha << 24 | color(s);
    }

    /**
     * The smooth look of a block of chunks: {@code pollution} has {@code w x h} chunks, row by row (0 where none is
     * known); the answer has {@link #FACTOR} texels a chunk side, ARGB, row by row. The shares are spread between the
     * chunk centers, blurred, and only then colored.
     */
    public static int[] smooth(int[] pollution, int w, int h) {
        double[] shares = new double[w * h];
        for (int i = 0; i < shares.length; i++) {
            shares[i] = share(pollution[i]);
        }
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
                double a = at(shares, w, h, x0, y0), b = at(shares, w, h, x0 + 1, y0);
                double c = at(shares, w, h, x0, y0 + 1), d = at(shares, w, h, x0 + 1, y0 + 1);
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

    private static double at(double[] grid, int w, int h, int x, int y) {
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
