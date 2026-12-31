package WayFarMap.client.gui;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import WayFarMap.Config;
import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.map.ChunkLoadClient;
import WayFarMap.client.map.ChunkLoadMissing;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.MapCleaner;
import WayFarMap.client.map.MapManager;

/** Area loading controls, progress and selection hints. */
final class AreaLoadPanel {

    private final GuiWorldMap screen;

    AreaLoadPanel(GuiWorldMap screen) {
        this.screen = screen;
    }

    /** Height of the buttons of the area loading toolbar. */
    private static final int LOAD_BAR_HEIGHT = 14;

    /**
     * The area loading toolbar under the header: its row of buttons (the 3D switch, loading every saved chunk,
     * stopping, deleting the dimension's map), the progress of the loading while there is one, the colors and the
     * mouse keys.
     */
    private static final int LOAD_ROW = GuiWorldMap.HEADER_HEIGHT + 5, LOAD_PROGRESS_HEIGHT = 12;
    /** Buttons of the area loading toolbar, as {@link #loadBarSegment} tells them. */
    private static final int LOAD_3D = 0, LOAD_ALL = 1, LOAD_STOP = 2, LOAD_WIPE = 3;
    private static final int LOAD_GAP = 6;
    /** Color of the 3D switch when on, as the chunks queued for the 3D map. */
    private static final int LOAD_3D_COLOR = ChunkLoadView.LEGEND_PENDING_3D;

    /** Labels of the toolbar's buttons, by {@code LOAD_*}. */
    private String[] loadLabels() {
        return new String[] { Lang.format("wayfarmap.gui.load_3d"), Lang.format("wayfarmap.gui.load_all_saved"),
            Lang.format("wayfarmap.gui.load_stop"), Lang.format("wayfarmap.gui.load_wipe") };
    }

    /** Whether the Stop button does anything: an area is being loaded, or chunks are shown queued. */
    private static boolean canStopLoading() {
        return ChunkLoadClient.INSTANCE.isRunning() || ChunkLoadView.pendingCountAll() > 0;
    }

    /** Left and right edges of the toolbar's buttons ({@code LOAD_*} twice: x0, x1), centered. */
    private int[] loadLayout() {
        String[] labels = loadLabels();
        int[] widths = new int[labels.length];
        int total = LOAD_GAP * (labels.length - 1);
        for (int i = 0; i < labels.length; i++) {
            widths[i] = screen.font()
                .getStringWidth(labels[i]) + 22;
            total += widths[i];
        }
        int[] edges = new int[labels.length * 2];
        int x = screen.width / 2 - total / 2;
        for (int i = 0; i < labels.length; i++) {
            edges[2 * i] = x;
            edges[2 * i + 1] = x + widths[i];
            x += widths[i] + LOAD_GAP;
        }
        return edges;
    }

    /** Top of the progress bar, or -1 while no loading is shown. */
    private int loadProgressRow() {
        return ChunkLoadClient.INSTANCE.isShown() ? LOAD_ROW + LOAD_BAR_HEIGHT + 5 : -1;
    }

    /** Top of the legend line: under the progress bar when there is one. */
    private int loadLegendRow() {
        int progress = loadProgressRow();
        return progress >= 0 ? progress + LOAD_PROGRESS_HEIGHT + 5 : LOAD_ROW + LOAD_BAR_HEIGHT + 5;
    }

    /** Bottom of the whole toolbar: the mouse keys under the legend only while the hints are open. */
    private int loadPanelBottom() {
        return loadLegendRow() + ((Config.chunkloadHints ? loadHintLines().length : 0) + 1) * 11 + 1;
    }

    /** Room on each side of the legend for the hints' toggle in the toolbar's lower right corner. */
    private static final int LOAD_TOGGLE_ROOM = 16;

    /** The button opening and closing the hints, in the toolbar's lower right corner: x0, y0, x1, y1. */
    private int[] loadHintToggle() {
        int right = loadPanelEdges()[1] + 2, bottom = loadPanelBottom() - 2;
        return new int[] { right - 11, bottom - 10, right, bottom };
    }

    boolean overLoadHintToggle(int mouseX, int mouseY) {
        int[] box = loadHintToggle();
        return Theme.inside(mouseX, mouseY, box[0], box[1], box[2], box[3]);
    }

    /** What of the area loading toolbar is under the mouse ({@code LOAD_*}), -1 none. */
    int loadBarSegment(int mouseX, int mouseY) {
        if (mouseY < LOAD_ROW || mouseY >= LOAD_ROW + LOAD_BAR_HEIGHT) {
            return -1;
        }
        int[] edges = loadLayout();
        for (int i = 0; i < edges.length / 2; i++) {
            if (mouseX >= edges[2 * i] && mouseX < edges[2 * i + 1]) {
                return i;
            }
        }
        return -1;
    }

    /** Left and right edges of the whole toolbar: its buttons and the hints under them. */
    private int[] loadPanelEdges() {
        int[] edges = loadLayout();
        int x0 = edges[0], x1 = edges[edges.length - 1];
        if (Config.chunkloadHints) {
            for (String line : loadHintLines()) {
                int w = screen.font()
                    .getStringWidth(line) + 2 * LOAD_TOGGLE_ROOM;
                x0 = Math.min(x0, screen.width / 2 - w / 2);
                x1 = Math.max(x1, screen.width / 2 + w / 2);
            }
        }
        int legend = legendWidth() + 2 * LOAD_TOGGLE_ROOM;
        return new int[] { Math.min(x0, screen.width / 2 - legend / 2), Math.max(x1, screen.width / 2 + legend / 2) };
    }

    /** Whether the mouse is over the area loading toolbar (a drag there doesn't start). */
    boolean overLoadPanel(int mouseX, int mouseY) {
        int[] edges = loadPanelEdges();
        return Theme.inside(mouseX, mouseY, edges[0] - 5, LOAD_ROW - 4, edges[1] + 5, loadPanelBottom());
    }

    /** A click on the toolbar's button. */
    void clickLoadBar(int segment, int mouseX, int mouseY) {
        if (segment == LOAD_3D) {
            Config.setChunkload3d(!Config.chunkload3d);
        } else if (segment == LOAD_ALL) {
            confirmLoadAllSaved(mouseX, mouseY);
        } else if (segment == LOAD_STOP) {
            if (canStopLoading()) {
                // The server ends the loading and tells back: the queued chunks go away then, the batch is dropped.
                screen.client().thePlayer.sendChatMessage("/wf chunkload stop");
            }
        } else if (segment == LOAD_WIPE) {
            confirmWipeDimension(mouseX, mouseY);
        }
    }

    /**
     * Asks before deleting the whole map of the player's dimension: the 2D map, and the 3D map with it while the
     * view's 3D switch is on. The maps are saved and closed first and opened again empty (as the map data screen
     * does).
     */
    private void confirmWipeDimension(int mouseX, int mouseY) {
        int dimension = screen.client().theWorld.provider.dimensionId;
        boolean with3d = Config.chunkload3d;
        List<MapMenu.MenuEntry> entries = new ArrayList<>();
        entries.add(
            new MapMenu.MenuEntry(
                Lang.format(with3d ? "wayfarmap.gui.load_wipe_3d" : "wayfarmap.gui.load_wipe_2d"),
                true,
                () -> wipeDimension(dimension, with3d)).icon(Icons.SMALL_TRASH)
                    .danger());
        entries.add(new MapMenu.MenuEntry(Lang.format("gui.cancel"), true, () -> {}));
        screen.menus.showMenu(entries, MapMenu.MENU_CONFIRM, mouseX, mouseY + 4);
    }

    private void wipeDimension(int dimension, boolean with3d) {
        File world = MapManager.INSTANCE.getWorldDirectory();
        if (world == null) {
            return;
        }
        File directory = new File(world, "dim" + dimension);
        if (!MapManager.INSTANCE
            .resetMaps((with3d ? "2D and 3D map" : "2D map") + " of dim" + dimension + " (area loading view)", () -> {
                ChunkLoadView.clearPending(dimension);
                MapCleaner.delete2d(directory);
                if (with3d) {
                    MapCleaner.delete3d(directory);
                }
            })) {
            screen.client().thePlayer.addChatMessage(Lang.chat("wayfarmap.clean.busy"));
            return;
        }
        ChunkLoadView.refresh();
        screen.client().thePlayer
            .addChatMessage(Lang.chat(with3d ? "wayfarmap.chunkload.wiped_3d" : "wayfarmap.chunkload.wiped_2d"));
    }

    /**
     * Asks before mapping every chunk saved in the world's region files of this dimension ({@code /wf regionload
     * full}, for the 3D map too while the view's 3D switch is on): it can be a lot, and it takes the place of the
     * chunks queued so far.
     */
    private void confirmLoadAllSaved(int mouseX, int mouseY) {
        int dimension = screen.client().theWorld.provider.dimensionId;
        boolean with3d = Config.chunkload3d;
        List<MapMenu.MenuEntry> entries = new ArrayList<>();
        entries.add(
            new MapMenu.MenuEntry(
                Lang.format(with3d ? "wayfarmap.gui.load_all_saved_yes_3d" : "wayfarmap.gui.load_all_saved_yes"),
                true,
                () -> {
                    ChunkLoadView.clearPending(dimension);
                    screen.client().thePlayer.sendChatMessage("/wf regionload " + (with3d ? "3d" : "2d") + " full");
                }));
        // Only the grey chunks: saved in the world, on neither map; those already on it are not loaded again.
        entries.add(
            new MapMenu.MenuEntry(
                Lang.format(with3d ? "wayfarmap.gui.load_missing_3d" : "wayfarmap.gui.load_missing"),
                ChunkLoadMissing.canStart(),
                () -> ChunkLoadMissing.start(dimension)));
        entries.add(new MapMenu.MenuEntry(Lang.format("gui.cancel"), true, () -> {}));
        screen.menus.showMenu(entries, MapMenu.MENU_CONFIRM, mouseX, mouseY + 4);
    }

    /** The lines of keys under the legend: loading on the first, deleting and cancelling on the second. */
    private String[] loadHintLines() {
        return new String[] { Lang.format("wayfarmap.gui.load_keys_load"),
            Lang.format("wayfarmap.gui.load_keys_remove") };
    }

    private String[] legendWords() {
        return new String[] { Lang.format("wayfarmap.gui.load_legend_mapped"),
            Lang.format("wayfarmap.gui.load_legend_mapped_3d"), Lang.format("wayfarmap.gui.load_legend_mapped_both"),
            Lang.format("wayfarmap.gui.load_legend_saved"), Lang.format("wayfarmap.gui.load_legend_pending"),
            Lang.format("wayfarmap.gui.load_legend_pending_3d") };
    }

    /** Width of the legend line: a square before each color's word. */
    private int legendWidth() {
        int w = 0;
        String[] words = legendWords();
        for (int i = 0; i < words.length; i++) {
            w += 9 + screen.font()
                .getStringWidth(words[i]) + (i < words.length - 1 ? 16 : 0);
        }
        return w;
    }

    /** Minutes and seconds (or hours too) of a time in milliseconds. */
    private static String clock(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    /** The text on the progress bar: how many, how fast, the time left (or how long it took once done). */
    private static String loadProgressText() {
        ChunkLoadClient load = ChunkLoadClient.INSTANCE;
        String counts = String.format(Locale.US, "%,d / %,d", load.done(), load.total());
        String map = load.isWith3d() ? "2D + 3D" : "2D";
        if (load.isFinished()) {
            return Lang.format("wayfarmap.gui.load_progress_done", map, counts, clock(load.elapsedMs()));
        }
        long percent = Math.round(load.fraction() * 100);
        double speed = load.chunksPerSecond();
        long left = load.remainingMs();
        String rate = speed > 0 ? String.format(Locale.US, "%.1f", speed) : "...";
        String eta = left >= 0 ? clock(left) : "...";
        return Lang.format("wayfarmap.gui.load_progress", map, counts, percent, rate, clock(load.elapsedMs()), eta);
    }

    /**
     * The toolbar under the header of the area loading view: the 3D switch, loading every saved chunk, stopping,
     * deleting the dimension's whole map; under it the progress, the colors and the mouse keys.
     */
    void drawLoadBar(int mouseX, int mouseY) {
        int[] edges = loadLayout();
        String[] labels = loadLabels();
        int[] panel = loadPanelEdges();
        int bottom = loadPanelBottom();
        Theme.fill(panel[0] - 5, LOAD_ROW - 4, panel[1] + 5, bottom, Theme.PANEL);
        Theme.outline(panel[0] - 5, LOAD_ROW - 4, panel[1] + 5, bottom, Theme.BORDER);
        int hovered = !screen.menus.hasMenu() && !screen.menus.hasDimensions() ? loadBarSegment(mouseX, mouseY) : -1;
        int y0 = LOAD_ROW, y1 = LOAD_ROW + LOAD_BAR_HEIGHT;
        boolean canStop = canStopLoading();

        for (int i = 0; i < labels.length; i++) {
            int sx = edges[2 * i], ex = edges[2 * i + 1];
            boolean over = hovered == i;
            boolean disabled = i == LOAD_STOP && !canStop;
            boolean on = i == LOAD_3D && Config.chunkload3d;
            int line = i == LOAD_WIPE || i == LOAD_STOP ? Theme.DANGER : on ? LOAD_3D_COLOR : Theme.ACCENT;
            Theme.fill(sx, y0, ex, y1, disabled ? Theme.CONTROL_DISABLED : over ? Theme.CONTROL_HOVER : Theme.CONTROL);
            Theme.outline(sx, y0, ex, y1, on ? LOAD_3D_COLOR : over && !disabled ? line : Theme.BORDER);
            if (i == LOAD_3D) {
                // A check box: filled with the 3D color and ticked when on.
                Theme.outline(sx + 5, y0 + 3, sx + 13, y0 + 11, on ? LOAD_3D_COLOR : Theme.TEXT_MUTED);
                if (on) {
                    Theme.fill(sx + 7, y0 + 5, sx + 11, y0 + 9, LOAD_3D_COLOR);
                }
            } else if (i == LOAD_STOP) {
                // A stop square, red while there is something to stop.
                Theme.fill(sx + 6, y0 + 4, sx + 12, y0 + 10, disabled ? Theme.TEXT_DISABLED : Theme.DANGER);
            } else {
                // A mark in the color of what it does: gray like the saved chunks, red for deleting.
                Theme.fill(sx + 6, y0 + 4, sx + 12, y0 + 10, i == LOAD_ALL ? ChunkLoadView.LEGEND_SAVED : Theme.DANGER);
            }
            int color = disabled ? Theme.TEXT_DISABLED
                : i == LOAD_WIPE ? (over ? Theme.DANGER : Theme.blend(Theme.DANGER, Theme.TEXT_MUTED, 0.35))
                    : on ? LOAD_3D_COLOR : over ? Theme.TEXT : Theme.TEXT_MUTED;
            Theme.text(screen.font(), labels[i], sx + 17, y0 + 3, color);
        }

        // The loading going on: a bar filling up, with how many, how fast and the time left on it.
        int progressRow = loadProgressRow();
        if (progressRow >= 0) {
            ChunkLoadClient load = ChunkLoadClient.INSTANCE;
            int bx0 = panel[0], bx1 = panel[1], by0 = progressRow, by1 = progressRow + LOAD_PROGRESS_HEIGHT;
            int barColor = load.isFinished() ? Theme.SUCCESS : load.isWith3d() ? LOAD_3D_COLOR : Theme.ACCENT;
            Theme.fill(bx0, by0, bx1, by1, Theme.CONTROL);
            int filled = bx0 + (int) Math.round((bx1 - bx0) * load.fraction());
            Theme.fill(bx0, by0, filled, by1, (barColor & 0xFFFFFF) | 0x80000000);
            Theme.outline(bx0, by0, bx1, by1, barColor);
            String text = Theme.ellipsize(screen.font(), loadProgressText(), bx1 - bx0 - 8);
            Theme.centered(screen.font(), text, (bx0 + bx1) / 2, by0 + 2, Theme.TEXT);
        }

        // The colors: each word after a square of it.
        int legendRow = loadLegendRow();
        String[] words = legendWords();
        int[] squares = { ChunkLoadView.LEGEND_MAPPED, ChunkLoadView.LEGEND_MAPPED_3D, ChunkLoadView.LEGEND_MAPPED_BOTH,
            ChunkLoadView.LEGEND_SAVED, ChunkLoadView.LEGEND_PENDING, ChunkLoadView.LEGEND_PENDING_3D };
        int hx = screen.width / 2 - legendWidth() / 2;
        for (int i = 0; i < words.length; i++) {
            Theme.fill(hx, legendRow + 1, hx + 6, legendRow + 7, squares[i]);
            hx += 9;
            Theme.text(screen.font(), words[i], hx, legendRow, Theme.TEXT_MUTED);
            hx += screen.font()
                .getStringWidth(words[i]) + 16;
        }
        // The mouse keys, while the hints are open.
        if (Config.chunkloadHints) {
            String[] lines = loadHintLines();
            for (int i = 0; i < lines.length; i++) {
                Theme.centered(screen.font(), lines[i], screen.width / 2, legendRow + 11 * (i + 1), Theme.TEXT_MUTED);
            }
        }
        // The hints' toggle: an arrow up to close them, down to open them.
        boolean overToggle = !screen.menus.hasMenu() && !screen.menus.hasDimensions()
            && overLoadHintToggle(mouseX, mouseY);
        int[] toggle = loadHintToggle();
        Theme.fill(toggle[0], toggle[1], toggle[2], toggle[3], overToggle ? Theme.CONTROL_HOVER : Theme.CONTROL);
        Theme.outline(toggle[0], toggle[1], toggle[2], toggle[3], overToggle ? Theme.ACCENT : Theme.BORDER);
        int arrowColor = overToggle ? Theme.TEXT : Theme.TEXT_MUTED;
        int ax = (toggle[0] + toggle[2]) / 2, ay = (toggle[1] + toggle[3]) / 2 - 1;
        for (int row = 0; row < 3; row++) {
            int ry = Config.chunkloadHints ? ay + 2 - row : ay + row;
            Theme.fill(ax - 2 + row, ry, ax + 3 - row, ry + 1, arrowColor);
        }

        if (hovered >= 0) {
            String[] descriptions = {
                Config.chunkload3d ? "wayfarmap.gui.load_3d.desc_on" : "wayfarmap.gui.load_3d.desc",
                "wayfarmap.gui.load_all_saved.desc", "wayfarmap.gui.load_stop.desc", "wayfarmap.gui.load_wipe.desc" };
            screen.tooltip(
                screen.font()
                    .listFormattedStringToWidth(Lang.format(descriptions[hovered]), 240),
                mouseX,
                mouseY);
        } else if (overToggle) {
            String tip = Lang
                .format(Config.chunkloadHints ? "wayfarmap.gui.load_hints_hide" : "wayfarmap.gui.load_hints_show");
            screen.tooltip(Collections.singletonList(tip), mouseX, mouseY);
        } else if (screen.drag.picking() && !screen.drag.pickSelection.isEmpty()) {
            drawPickInfo(mouseX, mouseY);
        }
    }

    /**
     * By the mouse while dragging: what the drag does, how big the rectangle is and how many of its chunks it takes.
     */
    private void drawPickInfo(int mouseX, int mouseY) {
        int dimension = screen.client().theWorld.provider.dimensionId;
        int w = Math.min(Math.abs(screen.drag.pickEndX - screen.drag.pickStartX) + 1, ChunkLoadView.MAX_SIDE);
        int h = Math.min(Math.abs(screen.drag.pickEndZ - screen.drag.pickStartZ) + 1, ChunkLoadView.MAX_SIDE);
        String size = Lang.format("wayfarmap.gui.pick_size", w, h, screen.drag.pickSelection.size());
        String action;
        String count;
        int color;
        switch (screen.drag.pickMode) {
            case MapDrag.PICK_SAVED:
                action = Lang.format("wayfarmap.gui.pick_saved");
                count = Lang.format(
                    "wayfarmap.gui.pick_count_saved",
                    ChunkLoadView.countSaved(dimension, screen.drag.pickSelection));
                color = Config.chunkload3d ? LOAD_3D_COLOR : ChunkLoadView.LEGEND_PENDING;
                break;
            case MapDrag.PICK_GENERATE:
                action = Lang.format("wayfarmap.gui.pick_generate");
                count = null;
                color = Config.chunkload3d ? LOAD_3D_COLOR : ChunkLoadView.LEGEND_PENDING;
                break;
            case MapDrag.PICK_GENERATE_CAVES:
                action = Lang.format("wayfarmap.gui.pick_generate_caves");
                count = null;
                color = 0xFF58A6FF;
                break;
            case MapDrag.PICK_CANCEL:
                action = Lang.format("wayfarmap.gui.pick_cancel");
                count = Lang.format(
                    "wayfarmap.gui.pick_count_queued",
                    ChunkLoadView.countPending(dimension, screen.drag.pickSelection));
                color = Theme.TEXT;
                break;
            case MapDrag.PICK_DELETE:
                action = Lang.format(Config.chunkload3d ? "wayfarmap.gui.pick_delete_3d" : "wayfarmap.gui.pick_delete");
                count = Lang.format(
                    "wayfarmap.gui.pick_count_mapped",
                    ChunkLoadView.countOnMap(MapManager.INSTANCE.getViewMap(), screen.drag.pickSelection));
                color = Theme.DANGER;
                break;
            default:
                return;
        }
        if (Config.chunkload3d
            && (screen.drag.pickMode == MapDrag.PICK_SAVED || screen.drag.pickMode == MapDrag.PICK_GENERATE
                || screen.drag.pickMode == MapDrag.PICK_GENERATE_CAVES)) {
            action += " §6+3D";
        }
        List<String> lines = new ArrayList<>();
        lines.add(action);
        lines.add("§7" + size);
        if (count != null) {
            lines.add("§7" + count);
        }
        int textWidth = 0;
        for (String line : lines) {
            textWidth = Math.max(
                textWidth,
                screen.font()
                    .getStringWidth(line));
        }
        int x = Math.min(mouseX + 12, screen.width - textWidth - 6), y = mouseY + 12;
        if (y + lines.size() * 10 + 4 > screen.height - GuiWorldMap.FOOTER_HEIGHT) {
            y = mouseY - lines.size() * 10 - 8;
        }
        Theme.label(x - 4, y - 3, x + textWidth + 4, y + lines.size() * 10 + 1);
        Theme.fill(x - 4, y - 3, x - 2, y + lines.size() * 10 + 1, color);
        for (int i = 0; i < lines.size(); i++) {
            Theme.text(screen.font(), lines.get(i), x + 1, y + i * 10, i == 0 ? color : Theme.TEXT);
        }
    }
}
