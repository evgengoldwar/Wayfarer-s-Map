package WayFarMap.client.map.iso;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;

/** Drawing checks, inspection, debug layers and throughput measurements for the free 3D view. */
final class FreeViewDiagnostics {

    private final FreeView owner;

    FreeViewDiagnostics(FreeView owner) {
        this.owner = owner;
    }

    // ---------------------------------------------------------------- checking the drawing

    boolean checkAsked, checking;
    final FloatBuffer guiMatrix = BufferUtils.createFloatBuffer(16);

    /**
     * Checks the next frame's drawing against the recorded blocks (key 8, the log on): each few pixels of the map where
     * nothing is drawn, no whole block may be in the way of the look (a hole, a block seen through). Written to the 3D
     * view log as CHECK. Points drawn where no block is near are not counted: models reach out of their blocks (an
     * enchanting table's book), so they were mostly false alarms.
     */
    void askCheck() {
        checkAsked = true;
    }

    void check(FreeView.Frame f, int level, double centerX, double centerZ, int width, int height) {
        long t0 = System.nanoTime();
        FloatBuffer projection = BufferUtils.createFloatBuffer(16), view = BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection);
        owner.viewMatrix.rewind();
        view.put(owner.viewMatrix);
        view.flip();
        owner.viewMatrix.rewind();
        IntBuffer viewport = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport);
        // The map's rectangle on the window.
        FloatBuffer a = BufferUtils.createFloatBuffer(3), b = BufferUtils.createFloatBuffer(3);
        guiMatrix.rewind();
        org.lwjgl.util.glu.GLU.gluProject(0, 0, 0, guiMatrix, projection, viewport, a);
        guiMatrix.rewind();
        projection.rewind();
        viewport.rewind();
        org.lwjgl.util.glu.GLU.gluProject(width, height, 0, guiMatrix, projection, viewport, b);
        projection.rewind();
        viewport.rewind();
        int x0 = (int) Math.ceil(Math.min(a.get(0), b.get(0))) + 2, x1 = (int) Math.max(a.get(0), b.get(0)) - 2;
        int y0 = (int) Math.ceil(Math.min(a.get(1), b.get(1))) + 2, y1 = (int) Math.max(a.get(1), b.get(1)) - 2;
        if (x1 <= x0 || y1 <= y0) {
            return;
        }
        int w = x1 - x0, h = y1 - y0;
        FloatBuffer depth = BufferUtils.createFloatBuffer(w * h);
        GL11.glReadPixels(x0, y0, w, h, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depth);
        // The chunks drawn now (a hole only counts where the map draws the chunk).
        java.util.Set<Long> drawn = new java.util.HashSet<>();
        for (FreeView.Near near : f.near) {
            if (near.ready) {
                drawn.add(FreeView.key(near.cx, near.cz));
            }
        }
        for (FreeView.Tile tile : f.tiles) {
            int chunks = FreeLod.tileChunks(tile.level);
            for (int i = 0; i < chunks * chunks; i++) {
                drawn.add(FreeView.key(tile.tx * chunks + i % chunks, tile.tz * chunks + i / chunks));
            }
        }
        // The heights the drawn chunks have blocks between: a look through the empty sky (most of the points that
        // draw nothing) is followed only there, not through the whole height of the world.
        drawnBottom = 256;
        drawnTop = -1;
        for (long k : drawn) {
            int cx = (int) (k >> 32), cz = (int) k;
            int top = owner.session.access.store.top(cx, cz);
            if (top >= 0) {
                drawnTop = Math.max(drawnTop, top);
                drawnBottom = Math.min(drawnBottom, owner.session.access.store.bottom(cx, cz));
            }
        }
        int step = Math.max(2, (int) Math.sqrt((double) w * h / 40000));
        int samples = 0, holes = 0;
        StringBuilder holeList = new StringBuilder();
        Map<Long, Integer> holeChunks = new HashMap<>();
        FloatBuffer near = BufferUtils.createFloatBuffer(3), far = BufferUtils.createFloatBuffer(3);
        // One inversion for all the points (the library's unproject inverted the matrices again for each of them,
        // three times a point: most of the check's time).
        double[] inverse = inverse(projection, view);
        int[] vp = { viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3) };
        for (int py = 0; py < h; py += step) {
            for (int px = 0; px < w; px += step) {
                samples++;
                float d = depth.get(py * w + px);
                double wx = x0 + px + 0.5, wy = y0 + py + 0.5;
                unproject(inverse, vp, wx, wy, 0, near);
                unproject(inverse, vp, wx, wy, 1, far);
                double ax = near.get(0) + centerX, ay = near.get(1) + IsoProjection.REFERENCE_Y,
                    az = near.get(2) + centerZ;
                double bx = far.get(0) + centerX, by = far.get(1) + IsoProjection.REFERENCE_Y,
                    bz = far.get(2) + centerZ;
                double dx = bx - ax, dy = by - ay, dz = bz - az;
                double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (length <= 0) {
                    continue;
                }
                dx /= length;
                dy /= length;
                dz /= length;
                if (d >= 0.99999f) {
                    // Nothing drawn: the look must pass no whole block of a chunk drawn now.
                    int[] hit = firstCube(ax, ay, az, dx, dy, dz, length, drawn);
                    if (hit != null) {
                        holes++;
                        holeChunks.merge(FreeView.key(hit[0] >> 4, hit[2] >> 4), 1, Integer::sum);
                        if (holes <= 12) {
                            holeList.append(' ')
                                .append(hit[0])
                                .append(' ')
                                .append(hit[1])
                                .append(' ')
                                .append(hit[2])
                                .append(' ')
                                .append(ViewLog.block(hit[3]))
                                .append(FreeBlocks.draw(hit[3]) == FreeBlocks.DRAW_CUBE ? " cube" : " its own way")
                                .append(faces(hit[0], hit[1], hit[2]))
                                .append(" (screen ")
                                .append(x0 + px)
                                .append(' ')
                                .append(viewport.get(3) - (y0 + py))
                                .append(");");
                        }
                    }
                }
            }
        }
        ViewLog.log(
            "CHECK",
            "level " + level
                + (owner.cut() != FreeView.NO_CUT ? " cut " + owner.cut() : "")
                + " layers hidden "
                + hiddenLayers
                + ": "
                + samples
                + " points, "
                + holes
                + " holes (a whole block seen through) in "
                + (System.nanoTime() - t0) / 1_000_000
                + " ms");
        if (holes > 0) {
            ViewLog.log("CHECK", "  holes, the block seen through:" + holeList + " by chunk " + chunks(holeChunks));
        }
        owner.lastCheck = new int[] { samples, holes };
    }

    /** For a hole: each side's neighbor (o = opaque: the side left out) and the side's icon (- = none). */
    private String faces(int x, int y, int z) {
        StringBuilder r = new StringBuilder(" sides");
        Block block = owner.session.access.getBlock(x, y, z);
        for (int side = 0; side < 6; side++) {
            int[] n = FreeMesher.NEXT[side];
            int next = owner.session.access.cell(x + n[0], y + n[1], z + n[2]);
            boolean opaque = next == FreeAccess.BELOW || FreeBlocks.opaque(FreeBlocks.key(next));
            IIcon icon;
            try {
                icon = block.getIcon(owner.session.access, x, y, z, side);
            } catch (Throwable t) {
                icon = null;
            }
            r.append(' ')
                .append(side)
                .append(opaque ? "o" : "")
                .append(icon == null ? "-" : "")
                .append(opaque ? "(" + ViewLog.block(FreeBlocks.key(next)) + ")" : "");
        }
        return r.toString();
    }

    private static String chunks(Map<Long, Integer> counts) {
        StringBuilder r = new StringBuilder();
        counts.entrySet()
            .stream()
            .sorted((x, y) -> y.getValue() - x.getValue())
            .limit(8)
            .forEach(
                e -> r.append(' ')
                    .append(e.getKey() >> 32)
                    .append(',')
                    .append((int) (long) e.getKey())
                    .append('=')
                    .append(e.getValue()));
        return r.toString();
    }

    /** The inverse of projection times view (both column-major, as GL keeps them), column-major. */
    private static double[] inverse(FloatBuffer projection, FloatBuffer view) {
        double[] p = new double[16], v = new double[16], m = new double[16];
        for (int i = 0; i < 16; i++) {
            p[i] = projection.get(i);
            v[i] = view.get(i);
        }
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                double s = 0;
                for (int k = 0; k < 4; k++) {
                    s += p[k * 4 + r] * v[c * 4 + k];
                }
                m[c * 4 + r] = s;
            }
        }
        double[] inv = new double[16];
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14]
            - m[9] * m[6] * m[15]
            + m[9] * m[7] * m[14]
            + m[13] * m[6] * m[11]
            - m[13] * m[7] * m[10];
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14]
            + m[8] * m[6] * m[15]
            - m[8] * m[7] * m[14]
            - m[12] * m[6] * m[11]
            + m[12] * m[7] * m[10];
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13]
            - m[8] * m[5] * m[15]
            + m[8] * m[7] * m[13]
            + m[12] * m[5] * m[11]
            - m[12] * m[7] * m[9];
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13]
            + m[8] * m[5] * m[14]
            - m[8] * m[6] * m[13]
            - m[12] * m[5] * m[10]
            + m[12] * m[6] * m[9];
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14]
            + m[9] * m[2] * m[15]
            - m[9] * m[3] * m[14]
            - m[13] * m[2] * m[11]
            + m[13] * m[3] * m[10];
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14]
            - m[8] * m[2] * m[15]
            + m[8] * m[3] * m[14]
            + m[12] * m[2] * m[11]
            - m[12] * m[3] * m[10];
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13]
            + m[8] * m[1] * m[15]
            - m[8] * m[3] * m[13]
            - m[12] * m[1] * m[11]
            + m[12] * m[3] * m[9];
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13]
            - m[8] * m[1] * m[14]
            + m[8] * m[2] * m[13]
            + m[12] * m[1] * m[10]
            - m[12] * m[2] * m[9];
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14]
            - m[5] * m[2] * m[15]
            + m[5] * m[3] * m[14]
            + m[13] * m[2] * m[7]
            - m[13] * m[3] * m[6];
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14]
            + m[4] * m[2] * m[15]
            - m[4] * m[3] * m[14]
            - m[12] * m[2] * m[7]
            + m[12] * m[3] * m[6];
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13]
            - m[4] * m[1] * m[15]
            + m[4] * m[3] * m[13]
            + m[12] * m[1] * m[7]
            - m[12] * m[3] * m[5];
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13]
            + m[4] * m[1] * m[14]
            - m[4] * m[2] * m[13]
            - m[12] * m[1] * m[6]
            + m[12] * m[2] * m[5];
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10]
            + m[5] * m[2] * m[11]
            - m[5] * m[3] * m[10]
            - m[9] * m[2] * m[7]
            + m[9] * m[3] * m[6];
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10]
            - m[4] * m[2] * m[11]
            + m[4] * m[3] * m[10]
            + m[8] * m[2] * m[7]
            - m[8] * m[3] * m[6];
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9]
            + m[4] * m[1] * m[11]
            - m[4] * m[3] * m[9]
            - m[8] * m[1] * m[7]
            + m[8] * m[3] * m[5];
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9]
            - m[4] * m[1] * m[10]
            + m[4] * m[2] * m[9]
            + m[8] * m[1] * m[6]
            - m[8] * m[2] * m[5];
        double det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
        double d = det == 0 ? 0 : 1 / det;
        for (int i = 0; i < 16; i++) {
            inv[i] *= d;
        }
        return inv;
    }

    /** Window x y and depth z back to the view's space, as gluUnProject does, with the inverse made once. */
    private static void unproject(double[] inv, int[] vp, double x, double y, double z, FloatBuffer out) {
        double nx = (x - vp[0]) / vp[2] * 2 - 1, ny = (y - vp[1]) / vp[3] * 2 - 1, nz = z * 2 - 1;
        double ox = inv[0] * nx + inv[4] * ny + inv[8] * nz + inv[12];
        double oy = inv[1] * nx + inv[5] * ny + inv[9] * nz + inv[13];
        double oz = inv[2] * nx + inv[6] * ny + inv[10] * nz + inv[14];
        double ow = inv[3] * nx + inv[7] * ny + inv[11] * nz + inv[15];
        out.clear();
        out.put(0, (float) (ox / ow));
        out.put(1, (float) (oy / ow));
        out.put(2, (float) (oz / ow));
    }

    /**
     * The first whole opaque block (drawn as a cube, below the cut) the look passes, in a chunk drawn now: {x, y, z,
     * key}, or null.
     */
    /** The lowest and highest block of the chunks drawn, for {@link #firstCube} (set by the check). */
    private int drawnBottom, drawnTop = 255;

    private int[] firstCube(double ax, double ay, double az, double dx, double dy, double dz, double length,
        java.util.Set<Long> drawn) {
        // Only where the look is between the lowest and the highest block of the chunks drawn.
        if (drawnTop < 0) {
            return null;
        }
        double t0 = 0, t1 = length;
        if (Math.abs(dy) > 1e-9) {
            double ta = (drawnTop + 1 - ay) / dy, tb = (drawnBottom - ay) / dy;
            t0 = Math.max(t0, Math.min(ta, tb));
            t1 = Math.min(t1, Math.max(ta, tb));
        }
        double top = owner.cut() != FreeView.NO_CUT ? owner.cut() : 256;
        for (double t = t0; t <= t1; t += 0.25) {
            double x = ax + dx * t, y = ay + dy * t, z = az + dz * t;
            if (y >= top || y < 0) {
                continue;
            }
            int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
            if (!drawn.contains(FreeView.key(bx >> 4, bz >> 4))) {
                continue;
            }
            Block block = owner.session.access.getBlock(bx, by, bz);
            if (block == Blocks.air) {
                continue;
            }
            int key = Block.getIdFromBlock(block) | owner.session.access.getBlockMetadata(bx, by, bz) << 16;
            int draw = FreeBlocks.draw(key);
            if ((draw == FreeBlocks.DRAW_CUBE || draw == FreeBlocks.DRAW_SPECIAL) && FreeBlocks.opaque(key)) {
                // Not at the edge of the block (the look may graze it between the samples).
                double fx = x - bx, fy = y - by, fz = z - bz;
                if (fx > 0.1 && fx < 0.9 && fy > 0.1 && fy < 0.9 && fz > 0.1 && fz < 0.9) {
                    return new int[] { bx, by, bz, key };
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- the view's log

    private String loggedView = "";
    private long loggedViewAt, lastFrameAt, secondStart;
    private int secondFrames, secondHolesMax, secondClipsMax;
    private long secondNanos, secondMaxNanos;
    /** Holes in sight: since when, and whether logged. */
    private final Map<Long, long[]> holeSince = new HashMap<>();

    void viewLog(int dimensionId, IsoProjection p, double centerX, double centerZ, double pixelsPerBlock, int level,
        int width, int height, FreeView.Frame f, long frameNanos) {
        long now = System.nanoTime();
        if (now - lastFrameAt > 5_000_000_000L) {
            ViewLog.log(
                "OPEN",
                "dimension=" + dimensionId
                    + " gl="
                    + GL11.glGetString(GL11.GL_VERSION)
                    + " | "
                    + GL11.glGetString(GL11.GL_RENDERER)
                    + " angelica="
                    + angelica()
                    + " shaders="
                    + FreeShaders.ready()
                    + " cullBacks="
                    + FreeView.CULL_BACKS
                    + " near="
                    + owner.session.nears.size()
                    + " java="
                    + System.getProperty("java.version"));
            secondStart = now;
            loggedView = "";
        }
        lastFrameAt = now;
        double turn = Math.toDegrees(Math.atan2(p.rightZ, p.rightX)), tilt = Math.toDegrees(Math.atan2(p.sinE, p.cosE));
        String view = String.format(
            java.util.Locale.ROOT,
            "level=%d pixelsPerBlock=%.2f turn=%.0f tilt=%.0f middle=%.0f,%.0f cut=%s screen=%dx%d",
            level,
            pixelsPerBlock,
            turn,
            tilt,
            centerX,
            centerZ,
            owner.cut() == FreeView.NO_CUT ? "none" : String.valueOf(owner.cut()),
            width,
            height);
        if (!view.equals(loggedView) && now - loggedViewAt > 250_000_000L) {
            loggedView = view;
            loggedViewAt = now;
            ViewLog.log("VIEW", view);
        }
        secondFrames++;
        secondNanos += frameNanos;
        secondMaxNanos = Math.max(secondMaxNanos, frameNanos);
        secondHolesMax = Math.max(secondHolesMax, f.holes.size());
        secondClipsMax = Math.max(secondClipsMax, f.clips.size());
        // Holes kept for long: logged once each.
        Set<Long> seen = new HashSet<>(f.holes);
        holeSince.keySet()
            .retainAll(seen);
        for (long k : f.holes) {
            long[] since = holeSince.computeIfAbsent(k, x -> new long[] { now, 0 });
            if (since[1] == 0 && now - since[0] > 5_000_000_000L) {
                since[1] = 1;
                FreeView.Near near = owner.session.nears.get(k);
                ViewLog.log(
                    "HOLE",
                    "chunk " + (int) (k >> 32)
                        + " "
                        + (int) k
                        + " in sight drawn by nothing for 5 s: "
                        + (near == null ? "not built" : near.pending != null ? "being built" : "built, not ready")
                        + ", tile "
                        + (owner.session.tiles[1].get(FreeView.key((int) (k >> 32) >> 2, (int) k >> 2)) == null ? "none"
                            : "there")
                        + ", recorded at "
                        + owner.time((int) (k >> 32), (int) k));
            }
        }
        if (now - secondStart >= 1_000_000_000L) {
            ViewLog.log(
                "SECOND",
                String.format(
                    java.util.Locale.ROOT,
                    "frames=%d avgMs=%.1f maxMs=%.1f near=%d tiles=%d clips=%d holes=%d planned=%d compiling=%d "
                        + "specialsWaiting=%d results=%d nearMB=%d tileMB=%d pending=%s uploadMaxMs=%.1f slowestStep=%s:%.1fms",
                    secondFrames,
                    secondNanos / 1e6 / Math.max(1, secondFrames),
                    secondMaxNanos / 1e6,
                    f.near.size(),
                    f.tiles.size(),
                    secondClipsMax,
                    secondHolesMax,
                    f.plan.size(),
                    owner.session.compiling.size(),
                    owner.session.specialsQueue.size() + (!owner.hasSpecialsJob() ? 0 : 1),
                    owner.session.pipeline == null ? 0 : owner.session.pipeline.waiting(),
                    owner.session.nearBytes >> 20,
                    owner.session.tileBytes >> 20,
                    owner.building(),
                    uploadMaxNanos / 1e6,
                    slowest,
                    slowestNanos / 1e6));
            uploadMaxNanos = slowestNanos = 0;
            slowest = "-";
            secondStart = now;
            secondFrames = 0;
            secondNanos = secondMaxNanos = 0;
            secondHolesMax = secondClipsMax = 0;
        }
    }

    private static Boolean angelica;

    private static boolean angelica() {
        if (angelica == null) {
            try {
                Class.forName("com.gtnewhorizons.angelica.glsm.GLStateManager", false, FreeView.class.getClassLoader());
                angelica = true;
            } catch (Throwable t) {
                angelica = false;
            }
        }
        return angelica;
    }

    // ---------------------------------------------------------------- measuring how it scales

    /**
     * {@code -Dwayfarmap.pipelineBench=1,2,4,6,8}: with the 3D map left still, everything is thrown away and built
     * again once per number of builders, timed until the view is drawn whole; the results go to the log.
     */
    private static final String BENCH = System.getProperty("wayfarmap.pipelineBench");
    private int[] benchCounts;
    private int benchIndex = -1, benchSettled, benchFrames;
    private long benchStart, benchFrameNanos, benchMaxFrame;
    private long[] benchTotals;
    int benchWorkers;
    private final List<String> benchLines = new ArrayList<>();

    void bench(int level, long frameNanos) {
        if (BENCH == null) {
            return;
        }
        long now = System.nanoTime();
        if (benchCounts == null) {
            String[] parts = BENCH.split(",");
            benchCounts = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                benchCounts[i] = Integer.parseInt(parts[i].trim());
            }
            benchStart = now;
            return;
        }
        if (benchIndex >= benchCounts.length) {
            return;
        }
        if (benchIndex < 0) {
            // A few seconds for the game to settle after the map opened.
            if (now - benchStart > 8_000_000_000L) {
                benchNext(now);
            }
            return;
        }
        benchFrames++;
        benchFrameNanos += frameNanos;
        benchMaxFrame = Math.max(benchMaxFrame, frameNanos);
        boolean done = owner.settled() && owner.session.pipeline != null && owner.session.pipeline.idle();
        benchSettled = done ? benchSettled + 1 : 0;
        if (benchSettled < 20) {
            return;
        }
        long[] totals = owner.session.pipeline.totals(), nanos = owner.session.pipeline.workerNanos();
        long all = Math.max(1, nanos[0] + nanos[1] + nanos[2]);
        String line = String.format(
            "PIPELINE_BENCH level %d, builders %d: %.0f ms; regions %d, chunks unpacked %d, near %d, columns %d,"
                + " tiles %d; builders busy %d%%, idle %d%%, waiting data %d%%; frames %d, avg %.1f ms, max %.1f ms",
            level,
            benchWorkers,
            (now - benchStart) / 1e6,
            totals[0] - benchTotals[0],
            totals[1] - benchTotals[1],
            totals[2] - benchTotals[2],
            totals[3] - benchTotals[3],
            totals[4] - benchTotals[4],
            nanos[0] * 100 / all,
            nanos[1] * 100 / all,
            nanos[2] * 100 / all,
            benchFrames,
            benchFrameNanos / 1e6 / benchFrames,
            benchMaxFrame / 1e6);
        benchLines.add(line);
        WayFarMap.LOG.info(line);
        WayFarMap.LOG.info("PIPELINE_BENCH stats: {}", owner.session.pipeline.line());
        benchNext(now);
        if (benchIndex >= benchCounts.length) {
            for (String l : benchLines) {
                WayFarMap.LOG.info("PIPELINE_BENCH_SUMMARY {}", l);
            }
        }
    }

    /**
     * {@code -Dwayfarmap.pipelineThroughput=1,2,4,6,8}: the builders' pace alone, without the screen: for each number
     * of builders a pipeline of its own starts cold (nothing unpacked, no columns) and builds every recorded chunk
     * block by block and the tiles of levels 1 to 3 over them; the drawings are thrown away. Results go to the log.
     */
    private static final String THROUGHPUT = System.getProperty("wayfarmap.pipelineThroughput");
    private boolean throughputStarted;
    private Thread throughputBench;

    void startThroughput(BlockStore s) {
        if (THROUGHPUT != null && !throughputStarted) {
            // Snapshot the camera area on the render thread before the benchmark waits for the map to warm up.
            net.minecraft.entity.player.EntityPlayer player = Minecraft.getMinecraft().thePlayer;
            int prx = player == null ? 0 : (int) Math.floor(player.posX) >> 9;
            int prz = player == null ? 0 : (int) Math.floor(player.posZ) >> 9;
            startThroughput(s, prx, prz);
        }
    }

    Thread startThroughput(BlockStore s, int prx, int prz) {
        throughputStarted = true;
        throughputBench = new Thread(() -> throughput(s, prx, prz), "WayFarMap 3D throughput bench");
        throughputBench.setDaemon(true);
        throughputBench.start();
        return throughputBench;
    }

    void stopThroughput() {
        if (throughputBench != null) {
            throughputBench.interrupt();
            throughputBench = null;
        }
    }

    private void throughput(BlockStore s, int prx, int prz) {
        try {
            Thread.sleep(20_000L);
            List<long[]> plan = new ArrayList<>();
            Set<Long> ids = new HashSet<>();
            Set<Long> tileKeys = new HashSet<>();
            long order = 0;
            for (int rz = prz - 8; rz <= prz + 8; rz++) {
                for (int rx = prx - 8; rx <= prx + 8; rx++) {
                    if (Thread.currentThread()
                        .isInterrupted()) return;
                    if (!s.anyInRegion(rx, rz)) {
                        continue;
                    }
                    for (int i = 0; i < 1024; i++) {
                        int cx = (rx << 5) + (i & 31), cz = (rz << 5) + (i >> 5);
                        if (s.time(cx, cz) == 0 || s.top(cx, cz) < 0) {
                            continue;
                        }
                        plan.add(new long[] { FreeView.JOB_NEAR, 0, cx, cz, order++ });
                        ids.add(FreePipeline.Job.id(FreeView.JOB_NEAR, 0, cx, cz));
                        for (int level = 1; level <= 3; level++) {
                            int chunks = FreeLod.tileChunks(level);
                            int tx = Math.floorDiv(cx, chunks), tz = Math.floorDiv(cz, chunks);
                            if (tileKeys.add(FreePipeline.Job.id(FreeView.JOB_TILE, level, tx, tz))) {
                                plan.add(new long[] { FreeView.JOB_TILE, level, tx, tz, 1_000_000L + order++, 0 });
                                ids.add(FreePipeline.Job.id(FreeView.JOB_TILE, level, tx, tz));
                            }
                        }
                    }
                }
            }
            List<String> lines = new ArrayList<>();
            for (String part : THROUGHPUT.split(",")) {
                int n = Integer.parseInt(part.trim());
                java.util.concurrent.atomic.AtomicInteger finished = new java.util.concurrent.atomic.AtomicInteger();
                Set<Long> done = java.util.concurrent.ConcurrentHashMap.newKeySet();
                FreePipeline[] holder = new FreePipeline[1];
                FreePipeline p = new FreePipeline(s, (job, worker) -> {
                    FreePipeline q = holder[0];
                    if (job.kind == FreeView.JOB_NEAR) {
                        FreeColumns had = q.columns.get(FreeView.key(job.x, job.z));
                        worker.mesher.makeColumns = had == null || had.time != worker.access.time(job.x, job.z);
                        FreeMesher.Result r = worker.mesher.build(job.x, job.z);
                        if (r.columns != null) {
                            q.columns.put(FreeView.key(job.x, job.z), r.columns);
                        }
                    } else if (job.kind == FreeView.JOB_TILE) {
                        worker.lod.build(
                            job.level,
                            job.x,
                            job.z,
                            (cx, cz) -> FreeView.tileColumns(q, worker, cx, cz),
                            job.hash);
                    } else {
                        long time = worker.access.time(job.x, job.z);
                        FreeColumns c = q.columns.get(FreeView.key(job.x, job.z));
                        if (time > 0 && (c == null || c.time != time)) {
                            ChunkBlocks blocks = worker.access.chunk(job.x, job.z);
                            if (blocks != null) {
                                q.columns.put(
                                    FreeView.key(job.x, job.z),
                                    FreeColumns.build(worker.access, blocks, job.x, job.z, time));
                            }
                        }
                    }
                    if (ids.contains(job.id) && done.add(job.id)) {
                        finished.incrementAndGet();
                    }
                }, FreeView.COLUMNS_BYTES);
                holder[0] = p;
                System.gc();
                Thread.sleep(2000L);
                long start = System.nanoTime();
                long gcStart = FreePipeline.gcNanos();
                try {
                    p.start(n);
                    p.setPlan(plan);
                    while (finished.get() < ids.size() && System.nanoTime() - start < 300_000_000_000L) {
                        Thread.sleep(5L);
                    }
                    long elapsed = System.nanoTime() - start;
                    long[] totals = p.totals(), nanos = p.workerNanos();
                    long all = Math.max(1, nanos[0] + nanos[1] + nanos[2]);
                    String line = String.format(
                        "PIPELINE_THROUGHPUT builders %d: %.0f ms for %d jobs (%d of them done); regions %d, chunks unpacked"
                            + " %d, near %d (%.0f/s), columns %d, tiles %d; builders busy %d%%, idle %d%%, waiting data %d%%;"
                            + " builders' processor time %.0f ms (%.0f%% of busy); GC %.0f ms",
                        n,
                        elapsed / 1e6,
                        ids.size(),
                        finished.get(),
                        totals[0],
                        totals[1],
                        totals[2],
                        totals[2] / (elapsed / 1e9),
                        totals[3],
                        totals[4],
                        nanos[0] * 100 / all,
                        nanos[1] * 100 / all,
                        nanos[2] * 100 / all,
                        nanos[3] / 1e6,
                        nanos[3] * 100.0 / Math.max(1, nanos[0]),
                        (FreePipeline.gcNanos() - gcStart) / 1e6);
                    WayFarMap.LOG.info(line);
                    WayFarMap.LOG.info("PIPELINE_THROUGHPUT stats: {}", p.line());
                    lines.add(line);
                } finally {
                    p.close();
                }
            }
            for (String line : lines) {
                WayFarMap.LOG.info("PIPELINE_THROUGHPUT_SUMMARY {}", line);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread()
                .interrupt();
        } catch (Throwable t) {
            WayFarMap.LOG.warn("Free 3D view: throughput bench failed", t);
        }
    }

    private void benchNext(long now) {
        benchIndex++;
        if (benchIndex >= benchCounts.length) {
            benchWorkers = 0;
            return;
        }
        benchWorkers = benchCounts[benchIndex];
        int keepDimension = owner.session.dimension;
        owner.reset();
        owner.begin(keepDimension);
        benchStart = System.nanoTime();
        benchSettled = benchFrames = 0;
        benchFrameNanos = benchMaxFrame = 0;
        benchTotals = owner.session.pipeline == null ? new long[5] : owner.session.pipeline.totals();
    }

    /** The longest a hand-over to the card took this second, and its longest step (for the log). */
    long uploadMaxNanos, slowestNanos;
    private String slowest = "-";

    void slow(String what, long since) {
        long took = System.nanoTime() - since;
        if (took > slowestNanos) {
            slowestNanos = took;
            slowest = what;
        }
    }

    private static int hiddenLayers;
    /** The kinds of blocks drawn their own way so far, in the order first met (to hide one kind after another). */
    private static final java.util.List<Block> seenKinds = new java.util.ArrayList<>();
    private static final java.util.Set<Block> seenSet = new java.util.HashSet<>();
    /** The kinds of block left out up close (keys 6 and 7), empty for none. */
    static final java.util.Set<Block> hiddenKinds = new java.util.HashSet<>();
    /** The search for the kind that draws a wrong thing: the kinds still suspected, [searchFrom, searchTo). */
    private static java.util.List<Block> searched;
    private static int searchFrom, searchTo;

    static void seen(Block block, boolean model, int x, int y, int z) {
        if (seenSet.add(block)) {
            seenKinds.add(block);
            ViewLog.log(
                "KIND",
                "#" + seenKinds.size()
                    + " "
                    + ViewLog.block(block, 0)
                    + " drawn "
                    + (model ? "from its recorded model" : "by the game's renderer")
                    + ", first at "
                    + x
                    + " "
                    + y
                    + " "
                    + z);
        }
    }

    /**
     * Finds the kind of block drawn its own way that draws a wrong thing, by halves: the first half of the suspected
     * kinds is left out up close, everything drawn again; {@code gone} says whether the wrong thing went away with
     * them (else it is in the other half). Starts a search if none is going on. Returns what to tell the player.
     */
    String searchKinds(boolean gone) {
        if (searched == null) {
            searched = new java.util.ArrayList<>(seenKinds);
            searchFrom = 0;
            searchTo = searched.size();
        } else {
            int middle = (searchFrom + searchTo + 1) / 2;
            if (gone) {
                searchTo = middle;
            } else {
                searchFrom = middle;
            }
        }
        hiddenKinds.clear();
        String say;
        if (searchTo - searchFrom <= 1) {
            String found = searchFrom < searched.size() ? ViewLog.block(searched.get(searchFrom), 0) : "none";
            say = "found: " + found + " (all shown again)";
            ViewLog.log("LAYERS", "the kind drawing the wrong thing: " + found);
            searched = null;
        } else {
            int middle = (searchFrom + searchTo + 1) / 2;
            hiddenKinds.addAll(searched.subList(searchFrom, middle));
            say = "left out " + (middle - searchFrom)
                + " kinds of "
                + (searchTo - searchFrom)
                + " suspected: 6 if the wrong thing is gone, 7 if not";
            StringBuilder names = new StringBuilder();
            for (Block block : searched.subList(searchFrom, middle)) {
                names.append(' ')
                    .append(ViewLog.block(block, 0));
            }
            ViewLog.log("LAYERS", "left out now:" + names);
        }
        owner.reset();
        return say;
    }

    static boolean shown(int layer) {
        return (hiddenLayers & layer) == 0;
    }

    /** Hides or shows a layer of the drawing (only while the 3D view log is on); returns whether it is shown now. */
    static boolean toggleLayer(int layer) {
        hiddenLayers ^= layer;
        ViewLog.log(
            "LAYERS",
            "hidden now: " + (hiddenLayers == 0 ? "none"
                : ((hiddenLayers & FreeView.LAYER_BLOCKS) != 0 ? "1 blocks and models " : "")
                    + ((hiddenLayers & FreeView.LAYER_SEE_THROUGH) != 0 ? "2 see-through " : "")
                    + ((hiddenLayers & FreeView.LAYER_GAME) != 0 ? "3 the game's renderers " : "")
                    + ((hiddenLayers & FreeView.LAYER_FAR) != 0 ? "4 from afar " : "")
                    + ((hiddenLayers & FreeView.LAYER_MODELS) != 0 ? "5 recorded models" : "")));
        return shown(layer);
    }

    /** All layers shown again (the log turned off, the map closed). */
    static void showAllLayers() {
        hiddenLayers = 0;
        searched = null;
        if (!hiddenKinds.isEmpty()) {
            hiddenKinds.clear();
            FreeView.INSTANCE.reset();
        }
    }

    /**
     * Writes to the 3D view log all about the block at (x, y, z) as the map has it and as the world has it now: the
     * recorded block, how it is drawn (cube, model, the game's renderer), when its chunk was recorded, the block in the
     * world there, the chunk's recorded blocks that differ from the world's, and the models around it that reach past
     * their block. For finding blocks on the map that aren't in the world, or that are see-through.
     */
    /**
     * The quads of the recorded model at (x, y, z), one a line: the pass, the sprite, the four corners in 1/256 of a
     * block from the block's corner (x y z) and the side it lies on (-1: inside the block). For seeing what another mod
     * put into a model (MyCTMLib's quarters of a casing, an overlay over them) without its jar.
     */
    private static void logQuads(ChunkBlocks blocks, int x, int y, int z) {
        if (y < blocks.yMin || y > blocks.yMax) {
            return;
        }
        int model = blocks.model(ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin));
        if (model < 0) {
            return;
        }
        int[] data = blocks.modelData;
        int from = blocks.quadsFrom(model), to = blocks.quadsTo(model);
        StringBuilder r = new StringBuilder("  model quads ").append((to - from) / BlockModels.QUAD);
        int shown = 0;
        for (int q = from; q + BlockModels.QUAD <= to && shown < 200; q += BlockModels.QUAD, shown++) {
            int head = data[q], index = head & 0xFFFFFF;
            r.append("\n    #")
                .append(shown)
                .append(" pass ")
                .append(head >>> 24)
                .append(' ')
                .append(index < blocks.modelSprites.length ? blocks.modelSprites[index] : "?" + index)
                .append(" side ")
                .append(ModelQuads.sideOf(data, q))
                .append(':');
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                r.append(' ')
                    .append((short) (data[b] >> 16))
                    .append(',')
                    .append((short) data[b])
                    .append(',')
                    .append((short) (data[b + 1] >> 16));
            }
        }
        ViewLog.log("PICK", r.toString());
    }

    void inspect(int dimensionId, int x, int y, int z) {
        if (dimensionId != owner.session.dimension || owner.session.access == null || owner.session.store == null) {
            ViewLog.log("PICK", x + " " + y + " " + z + ": not the dimension shown");
            return;
        }
        StringBuilder r = new StringBuilder();
        int cx = x >> 4, cz = z >> 4;
        long time = owner.session.store.time(cx, cz);
        r.append(x)
            .append(' ')
            .append(y)
            .append(' ')
            .append(z)
            .append(" chunk ")
            .append(cx)
            .append(',')
            .append(cz)
            .append(": recorded ")
            .append(time <= 0 ? "never (" + time + ")" : (System.currentTimeMillis() - time) / 1000 + " s ago");
        owner.session.access.forget();
        ChunkBlocks blocks = owner.session.access.chunk(cx, cz);
        net.minecraft.world.World world = Minecraft.getMinecraft().theWorld;
        // The client's chunk provider says every chunk exists (an empty one where it has none).
        boolean loaded = world != null && world.provider.dimensionId == dimensionId
            && !(world.getChunkFromChunkCoords(cx, cz) instanceof net.minecraft.world.chunk.EmptyChunk)
            && world.getChunkFromChunkCoords(cx, cz).isChunkLoaded;
        r.append(loaded ? ", loaded in the game" : ", not loaded in the game");
        FreeView.Near near = owner.session.nears.get(FreeView.key(cx, cz));
        r.append(
            near == null ? "; not drawn block by block now"
                : "; drawn block by block from the copy of "
                    + (near.time == time ? "now" : "another time (" + near.time + ")")
                    + (near.pending != null ? ", a newer drawing being made" : ""));
        if (blocks == null) {
            r.append("; no recorded blocks");
            ViewLog.log("PICK", r.toString());
            return;
        }
        r.append("; yMin ")
            .append(blocks.yMin)
            .append(" yMax ")
            .append(blocks.yMax)
            .append(", models ")
            .append(blocks.modelCells.length)
            .append(blocks.modelsPending ? " (more to make)" : "");
        ViewLog.log("PICK", r.toString());
        for (int dy = 1; dy >= -1; dy--) {
            describe(blocks, world, loaded, x, y + dy, z, dy == 0 ? "  here" : dy > 0 ? "  above" : "  below");
        }
        logQuads(blocks, x, y, z);
        if (loaded) {
            // The recorded blocks of the chunk the world doesn't have there (or has others).
            net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            int differ = 0;
            StringBuilder list = new StringBuilder();
            for (int by = Math.max(0, blocks.yMin); by <= Math.min(255, blocks.yMax); by++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int cell = blocks.cell(lx, by, lz);
                        int id = ChunkBlocks.blockId(cell);
                        Block real = chunk.getBlock(lx, by, lz);
                        int realId = Block.getIdFromBlock(real);
                        if (id == realId
                            || (id == 0 && real.getMaterial() == net.minecraft.block.material.Material.air)) {
                            continue;
                        }
                        differ++;
                        if (differ <= 40) {
                            list.append("\n    ")
                                .append((cx << 4) + lx)
                                .append(' ')
                                .append(by)
                                .append(' ')
                                .append((cz << 4) + lz)
                                .append(" map ")
                                .append(id == 0 ? "air" : ViewLog.block(id | ChunkBlocks.meta(cell) << 16))
                                .append(", game ")
                                .append(ViewLog.block(real, chunk.getBlockMetadata(lx, by, lz)));
                        }
                    }
                }
            }
            ViewLog
                .log("PICK", "  the chunk: " + differ + " blocks recorded otherwise than the game has them now" + list);
        }
        // The column as drawn from afar (and in the cut's lid): its runs of blocks, from the top down.
        FreeColumns columns = owner.session.pipeline == null ? null
            : owner.session.pipeline.columns.get(FreeView.key(cx, cz));
        if (columns == null) {
            ViewLog.log("PICK", "  from afar: the chunk's columns not made");
        } else {
            int column = (z & 15) * 16 + (x & 15);
            StringBuilder runs = new StringBuilder("  from afar (columns of the copy ")
                .append(columns.time == time ? "now" : "of another time " + columns.time)
                .append("):");
            for (int at = columns.start[column]; at < columns.start[column + 1]; at++) {
                int run = columns.runs[at];
                int runKey = FreeColumns.Palette.key(FreeColumns.index(run));
                runs.append(' ')
                    .append(FreeColumns.top(run))
                    .append("..")
                    .append(FreeColumns.bottom(run))
                    .append(' ')
                    .append(ViewLog.block(runKey))
                    .append(runKey >>> 20 != 0 ? " (model)" : "")
                    .append(
                        String.format(
                            " #%06x/#%06x",
                            FreeColumns.Palette.top(FreeColumns.index(run)) & 0xFFFFFF,
                            FreeColumns.Palette.side(FreeColumns.index(run)) & 0xFFFFFF))
                    .append(';');
            }
            ViewLog.log("PICK", runs.toString());
        }
        // Models around that reach out of their block: they draw into the blocks next to them.
        StringBuilder reach = new StringBuilder();
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                ChunkBlocks b = owner.session.access.chunk((x + dx) >> 4, (z + dz) >> 4);
                if (b == null || b.modelCells.length == 0) {
                    continue;
                }
                for (int dy = -3; dy <= 3; dy++) {
                    int by = y + dy;
                    if (by < b.yMin || by > b.yMax) {
                        continue;
                    }
                    int index = ChunkBlocks.index((x + dx) & 15, by, (z + dz) & 15, b.yMin);
                    int model = b.model(index);
                    if (model < 0) {
                        continue;
                    }
                    float[] box = modelBox(b, model);
                    if (box[0] < -0.5f || box[1] < -0.5f
                        || box[2] < -0.5f
                        || box[3] > 1.5f
                        || box[4] > 1.5f
                        || box[5] > 1.5f) {
                        reach.append("\n    ")
                            .append(x + dx)
                            .append(' ')
                            .append(by)
                            .append(' ')
                            .append(z + dz)
                            .append(' ')
                            .append(ViewLog.block(FreeBlocks.key(b.cells[index])))
                            .append(" model from ")
                            .append(
                                String.format(
                                    "%.2f %.2f %.2f to %.2f %.2f %.2f",
                                    box[0],
                                    box[1],
                                    box[2],
                                    box[3],
                                    box[4],
                                    box[5]));
                    }
                }
            }
        }
        if (reach.length() > 0) {
            ViewLog.log("PICK", "  models around reaching out of their block:" + reach);
        }
    }

    private void describe(ChunkBlocks blocks, net.minecraft.world.World world, boolean loaded, int x, int y, int z,
        String what) {
        StringBuilder r = new StringBuilder(what).append(' ')
            .append(y)
            .append(": ");
        if (y < blocks.yMin || y > blocks.yMax) {
            r.append(y < blocks.yMin ? "below the copy (drawn as its filler)" : "above the copy (air)");
        } else {
            int index = ChunkBlocks.index(x & 15, y, z & 15, blocks.yMin);
            int cell = blocks.cells[index];
            int id = ChunkBlocks.blockId(cell);
            if (id == 0) {
                r.append("map air");
            } else {
                int key = FreeBlocks.key(cell);
                int draw = FreeBlocks.draw(key);
                r.append("map ")
                    .append(ViewLog.block(key))
                    .append(" drawn ")
                    .append(
                        draw == FreeBlocks.DRAW_CUBE ? "as a cube"
                            : draw == FreeBlocks.DRAW_SPECIAL ? "its own way"
                                : draw == FreeBlocks.DRAW_LIQUID ? "as liquid"
                                    : draw == FreeBlocks.DRAW_SNOW ? "as snow" : "not (" + draw + ")");
                if (ChunkBlocks.deep(blocks.cells, index)) {
                    r.append(", deep inside (left out)");
                } else if (ChunkBlocks.closedIn(blocks.cells, index)) {
                    r.append(", closed in");
                }
                Block block = Block.getBlockById(id);
                if (block != null) {
                    r.append(", opaque ")
                        .append(block.isOpaqueCube())
                        .append(", render type ")
                        .append(block.getRenderType())
                        .append(", pass ")
                        .append(block.getRenderBlockPass());
                    if (owner.session.broken.contains(block)) {
                        r.append(", its renderer failed: a box");
                    }
                }
                if (draw == FreeBlocks.DRAW_SPECIAL) {
                    int model = blocks.model(index);
                    if (model >= 0) {
                        float[] box = modelBox(blocks, model);
                        int[] passes = new int[4];
                        IIcon[] icons = ModelQuads.icons(blocks);
                        int[] data = blocks.modelData;
                        for (int q = blocks.quadsFrom(model); q + BlockModels.QUAD
                            <= blocks.quadsTo(model); q += BlockModels.QUAD) {
                            int pass = data[q] >>> 24 == 1 ? 1 : 0;
                            int sprite = data[q] & 0xFFFFFF;
                            IIcon icon = icons == null || sprite >= icons.length ? null : icons[sprite];
                            boolean solid = icon != null && FreeMesher.solid(data, q, icon);
                            passes[pass * 2 + (solid ? 0 : 1)]++;
                        }
                        r.append(", model: pass 0 ")
                            .append(passes[0])
                            .append(" solid + ")
                            .append(passes[1])
                            .append(" see-through quads, pass 1 ")
                            .append(passes[2])
                            .append(" solid + ")
                            .append(passes[3])
                            .append(" see-through")
                            .append(icons == null ? " (icons not ready)" : "")
                            .append(", from ")
                            .append(
                                String.format(
                                    "%.2f %.2f %.2f to %.2f %.2f %.2f",
                                    box[0],
                                    box[1],
                                    box[2],
                                    box[3],
                                    box[4],
                                    box[5]));
                    } else {
                        r.append(blocks.modelsPending ? ", no model yet (a cube)" : ", no model (the game's renderer)");
                    }
                }
            }
            r.append(", light ")
                .append(ChunkBlocks.blockLight(cell))
                .append('/')
                .append(ChunkBlocks.skyLight(cell));
        }
        if (loaded && y >= 0 && y <= 255) {
            Block real = world.getBlock(x, y, z);
            r.append("; game ")
                .append(ViewLog.block(real, world.getBlockMetadata(x, y, z)));
            net.minecraft.tileentity.TileEntity te = world.getTileEntity(x, y, z);
            if (te != null) {
                r.append(" (")
                    .append(
                        te.getClass()
                            .getName())
                    .append(')');
            }
        }
        ViewLog.log("PICK", r.toString());
    }

    /** A model's box, relative to its block: {minX, minY, minZ, maxX, maxY, maxZ}. */
    private static float[] modelBox(ChunkBlocks blocks, int model) {
        float[] box = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE,
            -Float.MAX_VALUE };
        int[] data = blocks.modelData;
        for (int q = blocks.quadsFrom(model); q + BlockModels.QUAD <= blocks.quadsTo(model); q += BlockModels.QUAD) {
            for (int c = 0; c < 4; c++) {
                int b = q + 1 + c * 4;
                float px = ModelQuads.unpos(data[b] >> 16), py = ModelQuads.unpos(data[b]),
                    pz = ModelQuads.unpos(data[b + 1] >> 16);
                box[0] = Math.min(box[0], px);
                box[1] = Math.min(box[1], py);
                box[2] = Math.min(box[2], pz);
                box[3] = Math.max(box[3], px);
                box[4] = Math.max(box[4], py);
                box[5] = Math.max(box[5], pz);
            }
        }
        if (box[0] == Float.MAX_VALUE) {
            Arrays.fill(box, 0);
        }
        return box;
    }
}
