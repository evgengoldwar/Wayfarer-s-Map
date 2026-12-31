package WayFarMap.client.gui;

import java.util.Arrays;
import java.util.Collections;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import WayFarMap.Config;
import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.map.iso.IsoProjection;

/** 3D camera angles, glides, cut and recording controls. */
final class IsoCamera {

    private final GuiWorldMap screen;

    IsoCamera(GuiWorldMap screen) {
        this.screen = screen;
    }

    static IsoProjection isoProjection() {
        syncIsoAngles();
        return isoFree() ? IsoProjection.free(isoYaw, isoPitch) : IsoProjection.of(Config.isoRotation);
    }

    // The free camera of the 3D map: Q/E turn it around, W/S tilt it, R back to the nearest of the four views.

    /** Elevation of the four views the tiles are drawn at, and the free camera's limits, in degrees. */
    private static final double ISO_PITCH = 30, MIN_PITCH = 15, MAX_PITCH = 90;
    /** Turning speeds at full hold, degrees a second. */
    private static final double YAW_SPEED = 90, PITCH_SPEED = 45;
    /** The camera's side (as the tiles' azimuth) and height in degrees: NaN until shown. Kept while the game runs. */
    static double isoYaw = Double.NaN, isoPitch = ISO_PITCH;
    /** The view the free angles were taken from: when the setting changes elsewhere, the camera follows it. */
    private static int isoSyncedRotation = -1;
    private double yawSpeed, pitchSpeed;
    /** Where the camera glides to (R, north, from above): yaw and pitch, NaN when it doesn't. */
    double glideYaw = Double.NaN, glidePitch = Double.NaN;
    /** The cut of the 3D map: blocks from this height up are left out ({@link FreeView#NO_CUT}: none). */
    static int isoCut = FreeView.NO_CUT;
    /** The cut slider's knob is being dragged. */
    private boolean draggingCut;
    /** The world point kept in the middle of the screen while the camera turns. */
    private double[] turnPivot;

    static double standardYaw(int rotation) {
        return 45 + 90 * rotation;
    }

    static void syncIsoAngles() {
        if (Double.isNaN(isoYaw) || isoSyncedRotation != Config.isoRotation) {
            isoYaw = standardYaw(Config.isoRotation);
            isoPitch = ISO_PITCH;
            isoSyncedRotation = Config.isoRotation;
        }
    }

    /** Whether the camera is off the four views the tiles are drawn at (the map is drawn live then). */
    static boolean isoFree() {
        double yaw = Math.floorMod(Math.round(isoYaw * 1000), 360_000) / 1000.0;
        return Math.abs(yaw - standardYaw(Config.isoRotation)) > 1e-3 || Math.abs(isoPitch - ISO_PITCH) > 1e-3;
    }

    /** The turning keys are for the camera: the map is open on top, with no text being typed. */
    private boolean isoKeysFree() {
        return screen.client().currentScreen == screen && !screen.welcome
            && screen.importNotice == null
            && !(screen.layers.searchAvailable() && screen.searchField.isFocused())
            && !screen.controlDown();
    }

    /**
     * Turns the camera while Q/E/W/S are held, speeding up and slowing down smoothly, or glides it to a chosen view,
     * around the world point in the middle of the screen.
     */
    void updateIsoTurn(double seconds) {
        if (!screen.isoShown()) {
            yawSpeed = 0;
            pitchSpeed = 0;
            glideYaw = Double.NaN;
            turnPivot = null;
            return;
        }
        syncIsoAngles();
        boolean keys = isoKeysFree();
        int yawHeld = keys ? (Keyboard.isKeyDown(Keyboard.KEY_E) ? 1 : 0) - (Keyboard.isKeyDown(Keyboard.KEY_Q) ? 1 : 0)
            : 0;
        int pitchHeld = keys
            ? (Keyboard.isKeyDown(Keyboard.KEY_W) ? 1 : 0) - (Keyboard.isKeyDown(Keyboard.KEY_S) ? 1 : 0)
            : 0;
        if (yawHeld != 0 || pitchHeld != 0) {
            glideYaw = Double.NaN;
        }
        double ease = 1 - Math.exp(-9 * seconds);
        yawSpeed += (yawHeld * YAW_SPEED - yawSpeed) * ease;
        pitchSpeed += (pitchHeld * PITCH_SPEED - pitchSpeed) * ease;
        if (yawHeld == 0 && Math.abs(yawSpeed) < 1) {
            yawSpeed = 0;
        }
        if (pitchHeld == 0 && Math.abs(pitchSpeed) < 1) {
            pitchSpeed = 0;
        }
        boolean gliding = !Double.isNaN(glideYaw);
        if (yawSpeed == 0 && pitchSpeed == 0 && !gliding) {
            turnPivot = null;
            return;
        }
        if (turnPivot == null || screen.camera.dragging) {
            turnPivot = screen.camera.middlePoint();
        }
        if (gliding) {
            double t = 1 - Math.exp(-8 * seconds);
            isoYaw += (glideYaw - isoYaw) * t;
            isoPitch += (glidePitch - isoPitch) * t;
            if (Math.abs(glideYaw - isoYaw) < 0.05 && Math.abs(glidePitch - isoPitch) < 0.05) {
                isoYaw = glideYaw;
                isoPitch = glidePitch;
                glideYaw = Double.NaN;
                double quarters = (isoYaw - 45) / 90;
                if (isoPitch == ISO_PITCH && quarters == Math.rint(quarters)) {
                    // One of the four views: its tiles again.
                    Config.rotateIso(Math.floorMod((int) quarters, 4) - Config.isoRotation);
                    isoYaw = standardYaw(Config.isoRotation);
                    isoSyncedRotation = Config.isoRotation;
                }
            }
        } else {
            isoYaw += yawSpeed * seconds;
            isoPitch = Math.max(MIN_PITCH, Math.min(MAX_PITCH, isoPitch + pitchSpeed * seconds));
        }
        // Kept near the setting's view, so the nearest one is found by rounding.
        double base = standardYaw(Config.isoRotation);
        double shift = 0;
        while (isoYaw + shift - base > 180) {
            shift -= 360;
        }
        while (isoYaw + shift - base < -180) {
            shift += 360;
        }
        isoYaw += shift;
        if (!Double.isNaN(glideYaw)) {
            glideYaw += shift;
        }
        if (!screen.camera.following()) {
            screen.camera.centerOn(turnPivot[0], turnPivot[1], turnPivot[2]);
        }
        screen.camera.zooming = false;
    }

    /** Glides the camera to a side ({@code yaw} as the tiles' azimuth, taken the short way round) and height. */
    private void glideIso(double yaw, double pitch) {
        syncIsoAngles();
        double delta = yaw - isoYaw;
        delta -= 360 * Math.rint(delta / 360);
        glideYaw = isoYaw + delta;
        glidePitch = pitch;
    }

    /** R: back to the nearest of the four views the tiles are drawn at. */
    void glideToStandard() {
        glideIso(standardYaw((int) Math.round((isoYaw - 45) / 90)), ISO_PITCH);
    }

    /** North up, at the height the camera is. */
    void glideNorth() {
        glideIso(0, isoPitch);
    }

    /** Straight from above, and back to the usual height from there. */
    void glideTopDown() {
        glideIso(isoYaw, isoPitch > MAX_PITCH - 1 ? ISO_PITCH : MAX_PITCH);
    }

    /** Whether the 3D map is drawn live (turned freely or cut), not from its tiles. */
    private boolean isoLive() {
        return screen.isoShown() && (isoFree() || isoCut != FreeView.NO_CUT);
    }

    /**
     * Whether the 3D map is drawn from the recorded blocks: always. One renderer for the four views, any angle and the
     * cut, so turning, going back to a view (R), zooming and cutting never change how it looks.
     */
    boolean isoDrawnLive() {
        return screen.isoShown();
    }

    /** Turns the cut on (at the block in the middle of the screen, which is taken away) or off. */
    void toggleCut() {
        if (isoCut != FreeView.NO_CUT) {
            isoCut = FreeView.NO_CUT;
            return;
        }
        double[] middle = screen.camera.middlePoint();
        isoCut = Math.max(1, Math.min(256, (int) Math.floor(middle[1]) - 1));
    }

    void moveCut(int blocks) {
        if (isoCut != FreeView.NO_CUT) {
            isoCut = Math.max(1, Math.min(256, isoCut + blocks));
        }
    }

    // ---------------------------------------------------------------- 3D quality slider

    private static final int QUALITY_WIDTH = 20, QUALITY_ROW = 14;

    private int qualityX() {
        return screen.width - QUALITY_WIDTH - 6;
    }

    private int qualityTop() {
        return GuiWorldMap.HEADER_HEIGHT + 6;
    }

    /** The quality (0-3) of the slider's cell under the mouse, -1 if not on it; the best is at the top. */
    int qualityAt(int mouseX, int mouseY) {
        int x = qualityX(), top = qualityTop();
        int rows = Config.ISO_QUALITY_MAX + 1;
        if (!Theme.inside(mouseX, mouseY, x, top, x + QUALITY_WIDTH, top + rows * QUALITY_ROW)) {
            return -1;
        }
        return Config.ISO_QUALITY_MAX - (mouseY - top) / QUALITY_ROW;
    }

    /** Top of the block recording switch under the quality slider. */
    private int recordTop() {
        return qualityTop() + (Config.ISO_QUALITY_MAX + 1) * QUALITY_ROW + 4;
    }

    /** Whether the mouse is on the block recording switch. */
    boolean onRecordSwitch(int mouseX, int mouseY) {
        int x = qualityX(), top = recordTop();
        return Theme.inside(mouseX, mouseY, x, top, x + QUALITY_WIDTH, top + QUALITY_ROW);
    }

    /**
     * Under the quality slider: the switch of block recording ({@link Config#record3d}), red while the blocks of
     * explored chunks are kept for the 3D map, so it can be turned on and off without the settings.
     */
    private void drawRecordSwitch(int mouseX, int mouseY) {
        int x = qualityX(), top = recordTop();
        boolean hovered = onRecordSwitch(mouseX, mouseY);
        boolean on = Config.record3d;
        Theme.fill(x - 1, top - 1, x + QUALITY_WIDTH + 1, top + QUALITY_ROW, on ? Theme.DANGER : Theme.BORDER);
        int color = on ? hovered ? Theme.DANGER_STRONG_HOVER : Theme.DANGER_STRONG
            : hovered ? Theme.CONTROL_HOVER : Theme.PANEL;
        Theme.fill(x, top, x + QUALITY_WIDTH, top + QUALITY_ROW - 1, color);
        Theme.centered(screen.font(), "REC", x + QUALITY_WIDTH / 2, top + 3, on ? Theme.TEXT : Theme.TEXT_MUTED);
        if (hovered && !screen.menus.hasMenu()) {
            String text = Lang.format("wayfarmap.option.map.record3d") + ": "
                + Lang.format(on ? "wayfarmap.iso.record_on" : "wayfarmap.iso.record_off");
            screen.tooltip(Arrays.asList(text, Lang.format("wayfarmap.iso.record_hint")), mouseX, mouseY);
        }
    }

    /** Pixels per block the 3D map is drawn with at most: 64 at the top down to 8. */
    void drawQualitySlider(int mouseX, int mouseY) {
        drawRecordSwitch(mouseX, mouseY);
        int x = qualityX(), top = qualityTop();
        int rows = Config.ISO_QUALITY_MAX + 1;
        int hovered = qualityAt(mouseX, mouseY);
        Theme.fill(x - 1, top - 1, x + QUALITY_WIDTH + 1, top + rows * QUALITY_ROW + 1, Theme.BORDER);
        for (int quality = Config.ISO_QUALITY_MAX; quality >= 0; quality--) {
            int y = top + (Config.ISO_QUALITY_MAX - quality) * QUALITY_ROW;
            int color;
            if (quality == Config.isoQuality) {
                color = Theme.ACCENT;
            } else if (quality < Config.isoQuality) {
                color = Theme.ACCENT_DIM;
            } else {
                color = quality == hovered ? Theme.CONTROL_HOVER : Theme.PANEL;
            }
            Theme.fill(x, y, x + QUALITY_WIDTH, y + QUALITY_ROW - 1, color);
            Theme.centered(
                screen.font(),
                String.valueOf(8 << quality),
                x + QUALITY_WIDTH / 2,
                y + 3,
                quality <= Config.isoQuality ? Theme.TEXT : Theme.TEXT_MUTED);
        }
        if (hovered >= 0 && !screen.menus.hasMenu()) {
            String text = Lang.format("wayfarmap.iso.quality") + ": "
                + Lang.format("wayfarmap.iso.quality_value", 8 << hovered);
            screen.tooltip(Collections.singletonList(text), mouseX, mouseY);
        }
    }

    // ---------------------------------------------------------------- 3D cut slider

    /**
     * Under the quality slider on the right, like the cave layer slider of the flat map: "A" (automatic) shows the
     * map whole; off, the slider below it picks the height the map is cut at.
     */
    private int cutAutoTop() {
        return recordTop() + QUALITY_ROW + 8;
    }

    private int cutTrackTop() {
        return cutAutoTop() + 18;
    }

    private int cutTrackBottom() {
        return Math.max(cutTrackTop() + 40, screen.height - GuiWorldMap.FOOTER_HEIGHT - 8);
    }

    /** The cut height at a height of the mouse on the track: 256 at the top, 1 at the bottom. */
    private int cutAt(int mouseY) {
        double t = (mouseY - cutTrackTop()) / (double) Math.max(1, cutTrackBottom() - cutTrackTop());
        return Math.max(1, Math.min(256, (int) Math.round(256 - t * 255)));
    }

    private boolean onCutAuto(int mouseX, int mouseY) {
        int x = screen.sliderX(), top = cutAutoTop();
        return Theme.inside(mouseX, mouseY, x - 4, top, x + GuiWorldMap.SLIDER_WIDTH + 4, top + 14);
    }

    private boolean onCutTrack(int mouseX, int mouseY) {
        int x = screen.sliderX();
        return isoCut != FreeView.NO_CUT
            && Theme.inside(mouseX, mouseY, x - 4, cutTrackTop(), x + GuiWorldMap.SLIDER_WIDTH + 4, cutTrackBottom());
    }

    boolean clickCameraPanel(int mouseX, int mouseY) {
        if (onCutAuto(mouseX, mouseY)) {
            toggleCut();
            return true;
        }
        if (onCutTrack(mouseX, mouseY)) {
            draggingCut = true;
            isoCut = cutAt(mouseY);
            return true;
        }
        return false;
    }

    void cancelCutDrag() {
        draggingCut = false;
    }

    void drawCameraPanel(int mouseX, int mouseY) {
        if (draggingCut) {
            if (Mouse.isButtonDown(0) && isoCut != FreeView.NO_CUT) {
                isoCut = cutAt(mouseY);
            } else {
                draggingCut = false;
            }
        }
        int x = screen.sliderX();
        boolean auto = isoCut == FreeView.NO_CUT;
        int autoTop = cutAutoTop();
        boolean autoHovered = !screen.menus.hasMenu() && onCutAuto(mouseX, mouseY);
        Theme.fill(
            x - 4,
            autoTop,
            x + GuiWorldMap.SLIDER_WIDTH + 4,
            autoTop + 14,
            auto ? Theme.ACCENT_DIM : Theme.CONTROL);
        Theme.outline(
            x - 4,
            autoTop,
            x + GuiWorldMap.SLIDER_WIDTH + 4,
            autoTop + 14,
            autoHovered ? Theme.ACCENT : Theme.BORDER);
        Theme.centered(screen.font(), "A", x + GuiWorldMap.SLIDER_WIDTH / 2, autoTop + 3, Theme.TEXT);
        if (!auto) {
            int top = cutTrackTop(), bottom = cutTrackBottom();
            Theme.fill(x - 1, top - 1, x + GuiWorldMap.SLIDER_WIDTH + 1, bottom + 1, Theme.BORDER);
            Theme.fill(x, top, x + GuiWorldMap.SLIDER_WIDTH, bottom, Theme.PANEL);
            // A mark every 16 blocks, as the cave slider's layers.
            for (int y = 16; y < 256; y += 16) {
                int mark = top + (int) Math.round((256 - y) / 255.0 * (bottom - top));
                Theme.fill(x + 2, mark, x + GuiWorldMap.SLIDER_WIDTH - 2, mark + 1, Theme.CONTROL_HOVER);
            }
            int knob = top + (int) Math.round((256 - isoCut) / 255.0 * (bottom - top));
            Theme.fill(x, knob - 2, x + GuiWorldMap.SLIDER_WIDTH, knob + 2, Theme.ACCENT);
            boolean hovered = draggingCut || onCutTrack(mouseX, mouseY);
            String label = "Y " + isoCut;
            int labelWidth = screen.font()
                .getStringWidth(label);
            int labelY = knob - 4;
            Theme.label(x - labelWidth - 10, labelY - 2, x - 4, labelY + 10);
            Theme.text(screen.font(), label, x - labelWidth - 7, labelY, hovered ? Theme.TEXT : Theme.TEXT_MUTED);
        }
        if (autoHovered) {
            screen.tooltip(
                Collections.singletonList(Lang.format(auto ? "wayfarmap.gui.iso_cut" : "wayfarmap.gui.iso_cut_auto")),
                mouseX,
                mouseY);
        }
    }
}
