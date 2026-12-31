package WayFarMap.client.gui;

import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import WayFarMap.WayFarMap;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.io.SafeFile;

/**
 * A scripted run over the 3D map for finding faults: turns it all the way round, tilts it, zooms through every
 * level, pans, cuts and snaps back, timing each frame and photographing the map before and after, so a run shows
 * lag (slow frames, parts standing in) and changes of look (pictures that should match but don't). Only with
 * {@code -Dwayfarmap.bench3d=true}, started with F9 on the 3D map; writes to {@code wayfarmap-bench} in the game
 * directory.
 */
final class IsoBench implements Closeable {

    static final boolean ENABLED = Boolean.getBoolean("wayfarmap.bench3d");

    /** What the bench moves. */
    interface Camera {

        double yaw();

        double standardYaw();

        void set(double yaw, double pitch, double scale, double centerX, double centerZ, int cut);

        double scale();

        double centerX();

        double centerZ();

        double groundY();

        /** R as pressed. */
        void pressR();

        boolean gliding();
    }

    private final Camera camera;
    private final File dir;
    private final PrintWriter log;
    private final double yaw0, scale0, x0, z0, cut0;
    private final double pitch0 = 30;

    private final List<Step> steps = new ArrayList<>();
    private int stepIndex = -1, stepFrame;
    private long stepStart, lastFrame;
    private boolean done;

    // per phase
    private String phase;
    private final List<Double> frameMs = new ArrayList<>();
    private final List<Double> cpuMs = new ArrayList<>();
    private int pendingFrames, maxBacklog;
    private double maxUpload, maxPlan, maxDraw;
    private long phaseStart;
    private int settledRun;
    private final List<String> summary = new ArrayList<>();

    IsoBench(Camera camera, File gameDir) {
        this.camera = camera;
        yaw0 = camera.standardYaw();
        scale0 = camera.scale();
        x0 = camera.centerX();
        z0 = camera.centerZ();
        cut0 = Math.max(10, camera.groundY() - 6);
        script();
        dir = new File(gameDir, "wayfarmap-bench");
        PrintWriter w;
        try {
            File file = new File(dir, "bench.log");
            if (!SafeFile.unlinked(file)) throw new IOException("Linked bench log: " + file);
            Files.createDirectories(dir.toPath());
            w = new PrintWriter(Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            WayFarMap.LOG.warn("Cannot create camera benchmark log", e);
            w = new PrintWriter(System.out) {

                @Override
                public void close() {
                    flush();
                }
            };
        }
        log = w;
        next();
    }

    /** F9, closing the map and terminating a test can all cancel the same run. */
    @Override
    public void close() {
        if (done) return;
        done = true;
        log.println("CANCELLED");
        log.close();
    }

    boolean done() {
        return done;
    }

    /** One step of the run: it moves the camera over its frames, or waits for the map to settle. */
    private abstract static class Step {

        final String name;

        Step(String name) {
            this.name = name;
        }

        /** Sets the camera for frame f; false when the step is over. */
        abstract boolean frame(int f, long millis);
    }

    private void view(double yaw, double pitch, double scale, double dx, double dz, int cut) {
        camera.set(yaw, pitch, scale, x0 + dx, z0 + dz, cut);
    }

    private void script() {
        final int frames = 150;
        // The starting view, settled, as the picture all others are held against.
        hold("base", yaw0, pitch0, scale0, FreeView.NO_CUT);
        settle("base");
        // All the way round.
        move("yaw360", frames, t -> view(yaw0 + 360 * t, pitch0, scale0, 0, 0, FreeView.NO_CUT));
        hold("yaw360-end", yaw0, pitch0, scale0, FreeView.NO_CUT);
        snapNow("yaw360-now");
        settle("yaw360-settled");
        // A quarter, the next view, and back with R.
        move("yaw37", 40, t -> view(yaw0 + 37 * t, pitch0, scale0, 0, 0, FreeView.NO_CUT));
        steps.add(new Step("R") {

            @Override
            boolean frame(int f, long millis) {
                if (f == 0) {
                    camera.pressR();
                }
                return camera.gliding() && f < 600;
            }
        });
        snapNow("R-now");
        settle("R-settled");
        // Down to the lowest and up to straight above.
        move("pitch", frames, t -> {
            double p = t < 0.33 ? pitch0 - 15 * t / 0.33
                : t < 0.83 ? 15 + 75 * (t - 0.33) / 0.5 : 90 - 60 * (t - 0.83) / 0.17;
            view(yaw0, p, scale0, 0, 0, FreeView.NO_CUT);
        });
        hold("pitch-end", yaw0, pitch0, scale0, FreeView.NO_CUT);
        snapNow("pitch-now");
        settle("pitch-settled");
        // Out to the farthest, settled there, in to the nearest, and back.
        double far = 0.125, near = 16;
        move("zoom-out", frames, t -> view(yaw0, pitch0, scale0 * Math.pow(far / scale0, t), 0, 0, FreeView.NO_CUT));
        settle("zoom-far");
        move("zoom-in", frames, t -> view(yaw0, pitch0, far * Math.pow(near / far, t), 0, 0, FreeView.NO_CUT));
        settle("zoom-near");
        move(
            "zoom-back",
            frames / 2,
            t -> view(yaw0, pitch0, near * Math.pow(scale0 / near, t), 0, 0, FreeView.NO_CUT));
        snapNow("zoom-now");
        settle("zoom-settled");
        // Panned along the strip and back.
        double reach = 600 / scale0;
        move("pan", frames, t -> {
            double d = Math.sin(t * Math.PI) * reach;
            view(yaw0, pitch0, scale0, d, 0, FreeView.NO_CUT);
        });
        hold("pan-end", yaw0, pitch0, scale0, FreeView.NO_CUT);
        snapNow("pan-now");
        settle("pan-settled");
        // Zoomed out, panned far: the coarse levels.
        move("pan-far", frames, t -> {
            double d = Math.sin(t * Math.PI) * 2500;
            view(yaw0, pitch0, 0.25, d, 0, FreeView.NO_CUT);
        });
        hold("pan-far-end", yaw0, pitch0, scale0, FreeView.NO_CUT);
        settle("pan-far-settled");
        // The cut: on, swept down and up, then turned.
        hold("cut-on", yaw0, pitch0, scale0, (int) cut0);
        snapNow("cut-now");
        settle("cut-settled");
        move("cut-sweep", frames, t -> {
            int cut = (int) Math.round(cut0 + 30 * Math.sin(t * Math.PI * 2));
            view(yaw0, pitch0, scale0, 0, 0, Math.max(1, cut));
        });
        hold("cut-back", yaw0, pitch0, scale0, (int) cut0);
        snapNow("cut-back-now");
        move("cut-yaw", frames, t -> view(yaw0 + 360 * t, pitch0, scale0, 0, 0, (int) cut0));
        hold("cut-yaw-end", yaw0, pitch0, scale0, (int) cut0);
        snapNow("cut-yaw-now");
        move("cut-zoom", frames, t -> {
            double s = scale0 * Math.pow(0.125 / scale0, Math.sin(t * Math.PI));
            view(yaw0, pitch0, s, 0, 0, (int) cut0);
        });
        hold("cut-zoom-end", yaw0, pitch0, scale0, (int) cut0);
        snapNow("cut-zoom-now");
        settle("cut-end-settled");
        hold("off", yaw0, pitch0, scale0, FreeView.NO_CUT);
        settle("final");
    }

    private interface Motion {

        void at(double t);
    }

    private void move(String name, int frames, Motion motion) {
        steps.add(new Step(name) {

            @Override
            boolean frame(int f, long millis) {
                motion.at(Math.min(1, f / (double) frames));
                return f < frames;
            }
        });
    }

    private void hold(String name, double yaw, double pitch, double scale, int cut) {
        steps.add(new Step(name) {

            @Override
            boolean frame(int f, long millis) {
                view(yaw, pitch, scale, 0, 0, cut);
                return f < 2;
            }
        });
    }

    /** The picture of the next frame, whatever is drawn yet. */
    private void snapNow(String name) {
        steps.add(new Step("snap:" + name) {

            @Override
            boolean frame(int f, long millis) {
                return f < 1;
            }
        });
    }

    /** Waits until the map is drawn as it should be (or 40 s), then takes its picture. */
    private void settle(String label) {
        steps.add(new Step("settle:" + label) {

            private boolean asked;

            @Override
            boolean frame(int f, long millis) {
                if (f == 0) {
                    asked = false;
                }
                if (asked) {
                    return false;
                }
                if (FreeView.INSTANCE.settled() && FreeView.INSTANCE.backlog() == 0) {
                    settledRun++;
                } else {
                    settledRun = 0;
                }
                if (settledRun >= 8 || millis > 40_000) {
                    if (millis > 40_000) {
                        log.println("TIMEOUT settling " + label);
                    }
                    snapRequest = label;
                    asked = true;
                }
                return true;
            }
        });
    }

    private String snapRequest;

    /** Before the map is drawn: moves the camera. */
    void beforeFrame() {
        if (done) {
            return;
        }
        long now = System.nanoTime();
        if (lastFrame != 0 && stepFrame > 0) {
            frameMs.add((now - lastFrame) / 1e6);
        }
        lastFrame = now;
        Step step = steps.get(stepIndex);
        if (!step.frame(stepFrame, (now - stepStart) / 1_000_000)) {
            finishStep(step);
            if (done) {
                return;
            }
            steps.get(stepIndex)
                .frame(0, 0);
        }
        stepFrame++;
    }

    /** Right after the map is drawn: its stats, and the picture when the step asks for one. */
    void afterMap() {
        if (done) {
            return;
        }
        FreeView.Stats s = FreeView.INSTANCE.stats;
        cpuMs.add((s.uploadNanos + s.planNanos + s.drawNanos) / 1e6);
        maxUpload = Math.max(maxUpload, s.uploadNanos / 1e6);
        maxPlan = Math.max(maxPlan, s.planNanos / 1e6);
        maxDraw = Math.max(maxDraw, s.drawNanos / 1e6);
        if (s.pending) {
            pendingFrames++;
        }
        maxBacklog = Math.max(maxBacklog, FreeView.INSTANCE.backlog());
        Step step = steps.get(stepIndex);
        if (step.name.startsWith("snap:") && stepFrame == 1) {
            snap(step.name.substring(5));
        }
        if (snapRequest != null) {
            snap(snapRequest);
            snapRequest = null;
        }
    }

    private void finishStep(Step step) {
        report(step.name);
        next();
    }

    private void next() {
        stepIndex++;
        stepFrame = 0;
        stepStart = System.nanoTime();
        settledRun = 0;
        frameMs.clear();
        cpuMs.clear();
        pendingFrames = 0;
        maxBacklog = 0;
        maxUpload = maxPlan = maxDraw = 0;
        if (stepIndex >= steps.size()) {
            done = true;
            log.println("== summary");
            for (String line : summary) {
                log.println(line);
            }
            log.println("DONE");
            log.close();
            System.out.println("[wayfarmap bench] done: " + dir);
        }
    }

    private void report(String name) {
        double[] f = frameMs.stream()
            .mapToDouble(Double::doubleValue)
            .toArray();
        double[] c = cpuMs.stream()
            .mapToDouble(Double::doubleValue)
            .toArray();
        Arrays.sort(f);
        Arrays.sort(c);
        String line = String.format(
            Locale.ROOT,
            "%-20s frames %4d, wall avg %6.1f p95 %6.1f max %6.1f ms | map cpu avg %5.2f p95 %5.2f max %6.2f ms (upload %5.1f plan %5.1f draw %5.1f) | pending %3d | backlog max %4d | %.1f s | %s",
            name,
            f.length,
            avg(f),
            pct(f, 0.95),
            f.length == 0 ? 0 : f[f.length - 1],
            avg(c),
            pct(c, 0.95),
            c.length == 0 ? 0 : c[c.length - 1],
            maxUpload,
            maxPlan,
            maxDraw,
            pendingFrames,
            maxBacklog,
            (System.nanoTime() - stepStart) / 1e9,
            FreeView.INSTANCE.stats.line());
        summary.add(line);
        log.println(line);
        log.flush();
    }

    private static double avg(double[] a) {
        double s = 0;
        for (double v : a) {
            s += v;
        }
        return a.length == 0 ? 0 : s / a.length;
    }

    private static double pct(double[] a, double p) {
        return a.length == 0 ? 0 : a[Math.min(a.length - 1, (int) (a.length * p))];
    }

    private void snap(String name) {
        int w = Display.getWidth(), h = Display.getHeight();
        ByteBuffer buffer = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        try {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);
        } finally {
            GL11.glPopClientAttrib();
        }
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = ((h - 1 - y) * w + x) * 4;
                int rgb = (buffer.get(i) & 0xFF) << 16 | (buffer.get(i + 1) & 0xFF) << 8 | buffer.get(i + 2) & 0xFF;
                image.setRGB(x, y, rgb);
            }
        }
        try {
            SafeFile.replace(
                new File(dir, name + ".png"),
                out -> { if (!ImageIO.write(image, "png", out)) throw new IOException("No PNG encoder"); });
        } catch (IOException e) {
            log.println("snap failed: " + e);
        }
        log.println("snap " + name);
    }
}
