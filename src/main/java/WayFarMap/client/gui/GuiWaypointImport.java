package WayFarMap.client.gui;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import org.lwjgl.Sys;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import WayFarMap.WayFarMap;
import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.FlatButton;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.gui.ui.WindowHeader;
import WayFarMap.client.waypoint.WaypointManager;

/**
 * Picks an exported waypoints file from {@code wayfarmap/waypoints} and adds its waypoints to this world's: newest
 * first, a click imports one. Waypoints already here are left out, so a file can be imported again safely.
 */
public class GuiWaypointImport extends ScaledScreen {

    private static final int WIDTH = 320, ROW = 20, ROWS = 8, PAD = 10;
    private static final int HEIGHT = WindowHeader.HEIGHT + PAD + ROWS * ROW + 6 + 12 + 8 + 18 + PAD;
    private static final int ID_BACK = 0, ID_FOLDER = 1;

    private final GuiScreen parent;
    private List<File> files = new ArrayList<>();
    private int left, top, scroll, ticks;
    /** What the last import did, and its color; null before one. */
    private String result;
    private int resultColor;

    public GuiWaypointImport(GuiScreen parent) {
        this.parent = parent;
    }

    /** Where exported waypoints are kept: {@code wayfarmap/waypoints} in the game folder. */
    public static File folder(Minecraft mc) {
        return new File(new File(mc.mcDataDir, "wayfarmap"), "waypoints");
    }

    @Override
    public void initGui() {
        left = (width - WIDTH) / 2;
        top = (height - HEIGHT) / 2;
        reload();
        buttonList.clear();
        int y = top + HEIGHT - PAD - 18;
        int w = (WIDTH - 2 * PAD - 6) / 2;
        FlatButton open = new FlatButton(
            ID_FOLDER,
            left + PAD,
            y,
            w,
            18,
            Lang.format("wayfarmap.gui.waypoints_folder"));
        open.icon = Icons.LOGS;
        buttonList.add(open);
        buttonList.add(new FlatButton(ID_BACK, left + WIDTH - PAD - w, y, w, 18, Lang.format("gui.back")));
        buttonList.add(WindowHeader.closeButton(ID_BACK, left + WIDTH, top));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (++ticks >= 20) {
            reload();
        }
    }

    private void reload() {
        ticks = 0;
        File[] found = folder(mc).listFiles(
            f -> f.isFile() && f.getName()
                .toLowerCase()
                .endsWith(".json"));
        files = found == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(found));
        files.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        scroll = Math.max(0, Math.min(scroll, files.size() - ROWS));
    }

    private int listTop() {
        return top + WindowHeader.HEIGHT + PAD;
    }

    /** The file under the mouse, or null. */
    private File fileAt(int mouseX, int mouseY) {
        int x0 = left + PAD, x1 = left + WIDTH - PAD, y0 = listTop();
        if (mouseX < x0 || mouseX >= x1 || mouseY < y0 || mouseY >= y0 + ROWS * ROW) {
            return null;
        }
        int index = scroll + (mouseY - y0) / ROW;
        return index < files.size() ? files.get(index) : null;
    }

    private void importFile(File file) {
        int[] counts = WaypointManager.INSTANCE.importFrom(file);
        if (counts == null) {
            result = Lang.format("wayfarmap.gui.waypoints_import_failed", file.getName());
            resultColor = Theme.DANGER;
        } else {
            result = Lang.format("wayfarmap.gui.waypoints_imported", counts[0], counts[1]);
            resultColor = counts[0] > 0 ? Theme.SUCCESS : Theme.TEXT_MUTED;
        }
    }

    private void openFolder() {
        File folder = folder(mc);
        folder.mkdirs();
        try {
            java.awt.Desktop.getDesktop()
                .open(folder);
        } catch (Throwable t) {
            try {
                Sys.openURL(
                    "file://" + folder.getAbsolutePath()
                        .replace('\\', '/'));
            } catch (Throwable t2) {
                WayFarMap.LOG.warn("Could not open " + folder, t2);
            }
        }
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == ID_BACK) {
            mc.displayGuiScreen(parent);
        } else if (button.id == ID_FOLDER) {
            openFolder();
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        super.mouseClicked(mouseX, mouseY, button);
        File file = button == 0 ? fileAt(mouseX, mouseY) : null;
        if (file != null) {
            importFile(file);
        }
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            scroll = Math.max(0, Math.min(scroll - Integer.signum(wheel), files.size() - ROWS));
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(parent);
        }
    }

    @Override
    public void drawScaled(int mouseX, int mouseY, float partialTicks) {
        Theme.dimScreen(0, 0, width, height);
        Theme.panel(left, top, left + WIDTH, top + HEIGHT);
        WindowHeader.draw(
            fontRendererObj,
            left,
            top,
            left + WIDTH,
            left + WIDTH - WindowHeader.CLOSE_ROOM,
            Icons.WAYPOINTS,
            Lang.format("wayfarmap.gui.waypoints_import_title"),
            Lang.format("wayfarmap.gui.waypoints_import_hint"),
            Theme.TEXT_MUTED,
            null);
        int x0 = left + PAD, x1 = left + WIDTH - PAD, y0 = listTop();
        Theme.fill(x0, y0, x1, y0 + ROWS * ROW, Theme.CARD);
        Theme.outline(x0, y0, x1, y0 + ROWS * ROW, Theme.BORDER);
        if (files.isEmpty()) {
            Theme.centered(
                fontRendererObj,
                Lang.format("wayfarmap.gui.waypoints_import_empty"),
                (x0 + x1) / 2,
                y0 + ROWS * ROW / 2 - 4,
                Theme.TEXT_MUTED);
        }
        File hovered = fileAt(mouseX, mouseY);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        for (int i = 0; i < ROWS && scroll + i < files.size(); i++) {
            File file = files.get(scroll + i);
            int y = y0 + i * ROW;
            if (file.equals(hovered)) {
                Theme.fill(x0 + 1, y + 1, x1 - 1, y + ROW - 1, Theme.ROW_HOVER);
            }
            Icons.draw(Icons.SMALL_PAGE, x0 + 6, y + (ROW - Icons.SMALL_PAGE.length) / 2, Theme.ACCENT);
            String date = format.format(new Date(file.lastModified()));
            int dateWidth = fontRendererObj.getStringWidth(date);
            Theme.text(fontRendererObj, date, x1 - 6 - dateWidth, y + 6, Theme.TEXT_MUTED);
            String name = file.getName();
            name = name.substring(0, name.length() - 5);
            int textX = x0 + 6 + Icons.width(Icons.SMALL_PAGE) + 6;
            Theme.text(
                fontRendererObj,
                Theme.ellipsize(fontRendererObj, name, x1 - 6 - dateWidth - 8 - textX),
                textX,
                y + 6,
                file.equals(hovered) ? Theme.TEXT_BRIGHT : Theme.TEXT);
        }
        if (files.size() > ROWS) {
            double position = scroll / (double) (files.size() - ROWS);
            Theme.scrollbar(x1 - 3, y0 + 1, y0 + ROWS * ROW - 1, ROWS, files.size(), position, false);
        }
        int resultY = y0 + ROWS * ROW + 6;
        if (result != null) {
            Theme.text(fontRendererObj, Theme.ellipsize(fontRendererObj, result, x1 - x0), x0, resultY, resultColor);
        }
        super.drawScaled(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
