package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DioramaBoundsTest {

    private static final double EPS = 1e-8;
    private static final double SIN = Math.sin(Math.toRadians(34));
    private static final double COS = Math.cos(Math.toRadians(34));

    private final DioramaBounds bounds = new DioramaBounds();

    private void terrain(int side) {
        bounds.clear(side);
        for (int x : new int[] { 0, side }) {
            for (int z : new int[] { 0, side }) {
                bounds.vertex(x, 0, z);
                bounds.vertex(x, 1, z);
            }
        }
    }

    @Test
    void visibleTerrainKeepsItsAnchorForEverySizeIncludingOddConfigValues() {
        terrain(49);
        double angle = Math.toRadians(24);
        bounds.project(Math.cos(angle), Math.sin(angle));
        double span = 49 * (Math.cos(angle) + Math.sin(angle));
        for (int size = 48; size <= 256; size++) {
            double scale = (size - 2) / (50 * Math.sqrt(2));
            double half = size / 2.0;
            double feet = half + 0.075 * size;
            double minX = half - span * scale / 2;
            double minY = feet - (span * SIN / 2 + COS) * scale;
            double width = span * scale;
            double height = (span * SIN + COS) * scale;
            double guardX = Math.max(1, width / 98);
            double guardY = Math.max(1, width / 98 * SIN);
            for (double x : new double[] { 0, 0.18, 0.5, 1 }) {
                for (double y : new double[] { 0, 0.5, 0.73, 1 }) {
                    DioramaBounds.Layout layout = new DioramaBounds.Layout(size);
                    bounds.place(layout, size, feet, scale, 4, x, y);
                    assertEquals(guardX + x * (size - 2 * guardX - width), minX + layout.dx, EPS);
                    assertEquals(guardY + y * (size - 2 * guardY - height), minY + layout.dy, EPS);
                    assertEquals(minX + layout.dx + width / 2, layout.centerX, EPS);
                    assertEquals(minY + layout.dy + height / 2, layout.centerY, EPS);
                }
            }
        }
    }

    @Test
    void usesTheProjectedSummitNotTheTallestBlockAtEveryCorner() {
        terrain(10);
        bounds.vertex(5, 6, 9);
        bounds.vertex(5, 2, 9);
        for (int sign : new int[] { 1, -1, 1 }) {
            bounds.project(sign, 0);
            DioramaBounds.Layout layout = new DioramaBounds.Layout(100);
            bounds.place(layout, 100, 54, 2, 3, 0.5, 0);
            double high = Math.min(-5 * SIN - COS, sign * 4 * SIN - 6 * COS);
            assertEquals(1, 54 + high * 2 + layout.dy, EPS);
        }
    }

    @Test
    void noClippingDuringSubBlockMovementAtEveryZoomAndAcrossQuadrants() {
        for (int side : DioramaRenderer.WIDTHS) {
            terrain(side);
            double scale = 254 / ((side + 1) * Math.sqrt(2));
            for (int degrees = -180; degrees <= 180; degrees += 5) {
                double c = Math.cos(Math.toRadians(degrees)), s = Math.sin(Math.toRadians(degrees));
                bounds.project(c, s);
                double outer = (side + 1) * 0.5 * (Math.abs(c) + Math.abs(s)) * scale;
                for (int corner = 0; corner < 4; corner++) {
                    DioramaBounds.Layout layout = new DioramaBounds.Layout(256);
                    bounds.place(layout, 256, 135, scale, 16, corner % 2, corner / 2);
                    assertTrue(128 + layout.dx - outer >= -EPS);
                    assertTrue(128 + layout.dx + outer <= 256 + EPS);
                    assertTrue(135 + layout.dy - outer * SIN - scale * COS >= -EPS);
                    assertTrue(135 + layout.dy + outer * SIN <= 256 + EPS);
                }
            }
        }
    }

    @Test
    void rebuildingAtTheSameAngleDiscardsTheOldTerrainAndKeepsThePlayerVisible() {
        terrain(97);
        bounds.project(1, 0);
        bounds.clear(17);
        bounds.project(1, 0);
        DioramaBounds.Layout layout = new DioramaBounds.Layout(100);
        bounds.place(layout, 100, 80, 2, 10, 1, 0);
        assertEquals(0, layout.dx, EPS);
        assertEquals(0, layout.dy, EPS);
        bounds.clear(17);
        bounds.vertex(16, 0, 16);
        bounds.project(1, 0);
        bounds.place(layout, 100, 80, 2, 10, 1, 0);
        assertEquals(99, 65 + layout.dx, EPS);
        assertEquals(1, 40 + layout.dy, EPS);
        assertTrue(layout.compassRadius() > 0);
    }

    @Test
    void adjacentCompassLettersStaySeparateEvenOnASmallRotatingCutout() {
        DioramaBounds.Layout layout = new DioramaBounds.Layout(48);
        layout.width = 40;
        layout.height = 18;
        double scale = layout.compassScale(3);
        double radius = layout.compassRadius() - 5 * scale / SIN;
        for (int angle = 0; angle < 360; angle++) {
            double c = Math.cos(Math.toRadians(angle)), s = Math.sin(Math.toRadians(angle));
            double dx = Math.abs(c + s) * radius;
            double dy = Math.abs(s - c) * radius * SIN;
            assertTrue(dx >= 6 * scale || dy >= 8 * scale);
        }
        assertEquals(0.5, layout.compassScale(0.5), EPS);
    }

    @Test
    void waypointOutlineFitsAfterTheSameTranslationAsTheTerrain() {
        for (int shift : new int[] { -24, 0, 24 }) {
            for (int x : new int[] { 0, 17, 53, 89, 100 }) {
                double drawn = DioramaBounds.Layout.marker(x, shift, 100, 6) + shift;
                assertEquals(Math.max(6, Math.min(94, x + shift)), drawn, EPS);
            }
        }
    }
}
