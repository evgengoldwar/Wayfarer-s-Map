package WayFarMap.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * The mods whose multiblocks the test builds, for {@link TestSettings.Multi#MODS}: every mod with blocks that have a
 * tile entity (those that may control a multiblock), each ticked or not, one to test a mod's multiblocks on their own,
 * several, or all. Changes the settings screen's copy: saved with its Save.
 */
final class GuiMultiMods extends GuiScreen {

    private static final int DONE = 0, ALL = 1, NONE = 2;
    private static final int ROW = 14, BOX = 9;

    /** The mods with blocks that have a tile entity, and how many kinds: read once, the game's items don't change. */
    private static Map<String, Integer> catalog;

    private final GuiScreen parent;
    private final Set<String> ticked;
    private final List<String> mods = new ArrayList<>();
    private int top, bottom, left, right, scroll;

    GuiMultiMods(GuiScreen parent, Set<String> ticked) {
        this.parent = parent;
        this.ticked = ticked;
    }

    @Override
    public void initGui() {
        if (catalog == null) {
            catalog = AllBlocksTest.multiMods();
        }
        mods.clear();
        mods.addAll(catalog.keySet());
        top = 32;
        bottom = height - 32;
        left = width / 2 - 140;
        right = width / 2 + 140;
        scroll = Math.min(scroll, maxScroll());
        buttonList.clear();
        int y = height - 26;
        buttonList.add(new GuiButton(ALL, width / 2 - 154, y, 100, 20, I18n.format("wayfarmap.test.multimods.all")));
        buttonList.add(new GuiButton(NONE, width / 2 - 50, y, 100, 20, I18n.format("wayfarmap.test.multimods.none")));
        buttonList.add(new GuiButton(DONE, width / 2 + 54, y, 100, 20, I18n.format("gui.done")));
    }

    private int visible() {
        return Math.max(1, (bottom - top) / ROW);
    }

    private int maxScroll() {
        return Math.max(0, mods.size() - visible());
    }

    @Override
    protected void actionPerformed(GuiButton b) {
        switch (b.id) {
            case DONE:
                mc.displayGuiScreen(parent);
                break;
            case ALL:
                ticked.addAll(mods);
                break;
            case NONE:
                ticked.clear();
                break;
            default:
                break;
        }
    }

    @Override
    protected void keyTyped(char c, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(parent);
        }
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        super.mouseClicked(x, y, button);
        if (button != 0 || x < left || x >= right || y < top || y >= bottom) {
            return;
        }
        int i = scroll + (y - top) / ROW;
        if (i < mods.size()) {
            String m = mods.get(i);
            if (!ticked.remove(m)) {
                ticked.add(m);
            }
        }
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            scroll = Math.max(0, Math.min(maxScroll(), scroll + (wheel > 0 ? -3 : 3)));
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partial) {
        drawDefaultBackground();
        drawCenteredString(
            fontRendererObj,
            I18n.format("wayfarmap.test.multimods.title", ticked.size(), mods.size()),
            width / 2,
            10,
            0xFFFFFF);
        drawRect(left, top, right, bottom, 0x90000000);
        if (mods.isEmpty()) {
            drawCenteredString(
                fontRendererObj,
                I18n.format("wayfarmap.test.multimods.empty"),
                width / 2,
                top + 8,
                0x909090);
        }
        for (int i = 0; i < visible() && scroll + i < mods.size(); i++) {
            String m = mods.get(scroll + i);
            int ry = top + i * ROW;
            if (mouseX >= left && mouseX < right && mouseY >= ry && mouseY < ry + ROW) {
                drawRect(left + 1, ry, right - 1, ry + ROW, 0x30FFFFFF);
            }
            int bx = left + 4, by = ry + (ROW - BOX) / 2;
            drawRect(bx, by, bx + BOX, by + BOX, 0xFFA0A0A0);
            drawRect(bx + 1, by + 1, bx + BOX - 1, by + BOX - 1, 0xFF202020);
            if (ticked.contains(m)) {
                drawRect(bx + 2, by + 2, bx + BOX - 2, by + BOX - 2, 0xFF60E060);
            }
            String text = m + " §7" + I18n.format("wayfarmap.test.multimods.kinds", catalog.get(m));
            fontRendererObj.drawString(
                fontRendererObj.trimStringToWidth(text, right - bx - BOX - 8),
                bx + BOX + 4,
                ry + 3,
                0xFFFFFF);
        }
        super.drawScreen(mouseX, mouseY, partial);
    }
}
