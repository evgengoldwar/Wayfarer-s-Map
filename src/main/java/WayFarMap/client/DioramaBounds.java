package WayFarMap.client;

import java.util.Arrays;

/** The projected terrain outline, independent of the player's position, zoom scale and HUD size. */
final class DioramaBounds {

    private int stride;
    private float[] low = new float[0], high = new float[0];
    private double lastCos = Double.NaN, lastSin;
    private double left, right, top, bottom;

    void clear(int side) {
        stride = side + 1;
        int n = stride * stride;
        if (low.length < n) {
            low = new float[n];
            high = new float[n];
        }
        Arrays.fill(low, 0, n, Float.POSITIVE_INFINITY);
        Arrays.fill(high, 0, n, Float.NEGATIVE_INFINITY);
        lastCos = Double.NaN;
    }

    // Only the highest and lowest vertices at a grid corner can set a projected edge. Round the small insets
    // of crossed plants and cave bevels to the block grid. Never walk the full vertex buffers or read the GPU.
    void vertex(float x, float y, float z) {
        int i = Math.round(z) * stride + Math.round(x);
        low[i] = Math.min(low[i], y);
        high[i] = Math.max(high[i], y);
    }

    void project(double cos, double sin) {
        if (lastCos == cos && lastSin == sin) return;
        lastCos = cos;
        lastSin = sin;
        left = top = Double.POSITIVE_INFINITY;
        right = bottom = Double.NEGATIVE_INFINITY;
        double middle = (stride - 1) / 2.0;
        for (int z = 0, i = 0; z < stride; z++) {
            for (int x = 0; x < stride; x++, i++) {
                if (low[i] > high[i]) continue;
                double u = (x - middle) * cos - (z - middle) * sin;
                double v = ((x - middle) * sin + (z - middle) * cos) * DioramaRenderer.SIN;
                left = Math.min(left, u);
                right = Math.max(right, u);
                top = Math.min(top, v - high[i] * DioramaRenderer.COS);
                bottom = Math.max(bottom, v - low[i] * DioramaRenderer.COS);
            }
        }
    }

    /** Local coordinates inside the original square. The preview and flat maps keep their original layout. */
    static final class Layout {

        double dx, dy, centerX, centerY, width, height;

        Layout(int size) {
            centerX = centerY = size / 2.0;
            width = height = size;
        }

        double compassRadius() {
            return Math.min(width, height / DioramaRenderer.SIN) / 2;
        }

        double compassScale(double requested) {
            // Reserve five font pixels to the rim and seven to the center on the shorter axis.
            // At 45 degrees adjacent letters can align vertically, including their shadows.
            return Math.min(requested, compassRadius() * DioramaRenderer.SIN / 12);
        }

        static double marker(double coordinate, double shift, int size, int padding) {
            return Math.max(padding - shift, Math.min(size - padding - shift, coordinate));
        }
    }

    void place(Layout layout, int size, double originY, double scale, double playerRadius, double anchorX,
        double anchorY) {
        if (left > right) return;
        // An airborne player or a partly loaded landscape can leave the marker outside the terrain's bounds.
        double half = size / 2.0;
        // Use the center of the sampled block, not the fractional player coordinates. Otherwise the HUD
        // translation cancels smooth walking and the whole scene jumps when the next column enters the cutout.
        double step = 0.5 * (Math.abs(lastCos) + Math.abs(lastSin)) * scale;
        double roomX = Math.max(0, step - 1);
        double roomY = Math.max(0, step * DioramaRenderer.SIN - 1);
        double x0 = Math.min(half - playerRadius, half + left * scale - roomX);
        double x1 = Math.max(half + playerRadius, half + right * scale + roomX);
        double y0 = Math.min(half - playerRadius, originY + top * scale - roomY);
        double y1 = Math.max(half + playerRadius, originY + bottom * scale + roomY);
        layout.width = x1 - x0;
        layout.height = y1 - y0;
        // Align the same fractional point on the visible cutout and the HUD square. Retain the renderer's
        // one-pixel guard on each side so filtering doesn't clip the outside faces.
        layout.dx = 1 + anchorX * (size - 2 - layout.width) - x0;
        layout.dy = 1 + anchorY * (size - 2 - layout.height) - y0;
        layout.centerX = x0 + layout.dx + layout.width / 2;
        layout.centerY = y0 + layout.dy + layout.height / 2;
    }
}
