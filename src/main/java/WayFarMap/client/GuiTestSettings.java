package WayFarMap.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * The 3D map test's settings: which blocks it tests, chosen in three lists, mods, the blocks of the mod picked and the
 * kinds (metadata) of the block picked, each ticked as a whole or in part (none ticked: every block of every mod); a
 * search over all three; whether the lighting scene and the natural patch are built, the two alone, and what is done
 * at the end; an optional regular expression for what the lists can't say. Saved into {@link TestSettings}' file.
 */
final class GuiTestSettings extends GuiScreen {

    private static final int SAVE = 0, CANCEL = 1, CLEAR = 2, SCENE = 3, NATURE = 4, LIGHT_ONLY = 5, END = 6;
    private static final int ROW = 18, BOX = 9;

    private final GuiScreen parent;

    /** What is ticked here, saved only with Save. */
    private final Set<String> mods = new TreeSet<>(TestSettings.mods), blocks = new TreeSet<>(TestSettings.blocks),
        kinds = new TreeSet<>(TestSettings.kinds);
    private TestSettings.Part scene = TestSettings.scene, nature = TestSettings.nature;
    private boolean lightOnly = TestSettings.lightOnly, quit = TestSettings.quit;

    /** Every kind, by group (mod, or the fluids) and block, in the order of the lists. */
    private static Map<String, Map<String, List<AllBlocksTest.Entry>>> catalog;
    private static final Map<String, String> shown = new java.util.HashMap<>();

    private GuiTextField search, expression;
    private String modPicked, blockPicked;
    private final Column modList = new Column(), blockList = new Column(), kindList = new Column();
    private String problem;

    GuiTestSettings(GuiScreen parent) {
        this.parent = parent;
    }

    /** Every block the test can place, read once: the game's items don't change while it runs. */
    private static Map<String, Map<String, List<AllBlocksTest.Entry>>> catalog() {
        if (catalog == null) {
            Map<String, Map<String, List<AllBlocksTest.Entry>>> c = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (AllBlocksTest.Entry e : AllBlocksTest.collectAll()) {
                c.computeIfAbsent(e.group(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(TestSettings.block(e.label), k -> new ArrayList<>())
                    .add(e);
                shown.put(e.label, AllBlocksTest.shownName(e));
            }
            catalog = c;
        }
        return catalog;
    }

    // ---------------------------------------------------------------- what is ticked

    private static String modName(String group) {
        return group.equals(TestSettings.FLUIDS) ? I18n.format("wayfarmap.test.fluids") : group;
    }

    /** 2 ticked, 1 in part, 0 not. */
    private int modState(String group) {
        if (mods.contains(group)) {
            return 2;
        }
        for (String b : catalog().get(group)
            .keySet()) {
            if (blockState(group, b) > 0) {
                return 1;
            }
        }
        return 0;
    }

    private int blockState(String group, String block) {
        if (mods.contains(group) || blocks.contains(block)) {
            return 2;
        }
        for (AllBlocksTest.Entry e : catalog().get(group)
            .get(block)) {
            if (kinds.contains(e.label)) {
                return 1;
            }
        }
        return 0;
    }

    private boolean kindTicked(String group, String block, String label) {
        return mods.contains(group) || blocks.contains(block) || kinds.contains(label);
    }

    private void toggleMod(String group) {
        boolean on = modState(group) != 2;
        for (String b : catalog().get(group)
            .keySet()) {
            blocks.remove(b);
            for (AllBlocksTest.Entry e : catalog().get(group)
                .get(b)) {
                kinds.remove(e.label);
            }
        }
        if (on) {
            mods.add(group);
        } else {
            mods.remove(group);
        }
    }

    private void toggleBlock(String group, String block) {
        boolean on = blockState(group, block) != 2;
        if (mods.remove(group)) {
            // The mod was ticked as a whole: now all its blocks but this one.
            blocks.addAll(
                catalog().get(group)
                    .keySet());
        }
        blocks.remove(block);
        for (AllBlocksTest.Entry e : catalog().get(group)
            .get(block)) {
            kinds.remove(e.label);
        }
        if (on) {
            blocks.add(block);
        }
    }

    private void toggleKind(String group, String block, String label) {
        boolean on = !kindTicked(group, block, label);
        if (mods.remove(group)) {
            blocks.addAll(
                catalog().get(group)
                    .keySet());
        }
        if (blocks.remove(block)) {
            // The block was ticked as a whole: now all its kinds but this one.
            for (AllBlocksTest.Entry e : catalog().get(group)
                .get(block)) {
                kinds.add(e.label);
            }
        }
        if (on) {
            kinds.add(label);
        } else {
            kinds.remove(label);
        }
    }

    /** What the search finds: a kind by its id or shown name. */
    private boolean found(String label) {
        String q = search == null ? ""
            : search.getText()
                .trim()
                .toLowerCase();
        return q.isEmpty() || label.toLowerCase()
            .contains(q)
            || shown.getOrDefault(label, "")
                .toLowerCase()
                .contains(q);
    }

    private boolean found(String group, String block) {
        for (AllBlocksTest.Entry e : catalog().get(group)
            .get(block)) {
            if (found(e.label)) {
                return true;
            }
        }
        return false;
    }

    private boolean foundMod(String group) {
        if (found(group)) {
            return true;
        }
        for (String b : catalog().get(group)
            .keySet()) {
            if (found(group, b)) {
                return true;
            }
        }
        return false;
    }

    /** What the settings as saved will test, in a few words, for the test's screen. */
    static String summary() {
        String what;
        if (TestSettings.lightOnly) {
            return I18n.format("wayfarmap.test.will.light");
        }
        if (!TestSettings.partial()) {
            what = I18n.format("wayfarmap.test.will.all");
        } else {
            what = choice(
                TestSettings.mods.size(),
                TestSettings.blocks.size(),
                TestSettings.kinds.size(),
                TestSettings.only);
        }
        if (TestSettings.sceneOn()) {
            what += ", " + I18n.format("wayfarmap.test.will.scene");
        }
        if (TestSettings.natureOn()) {
            what += ", " + I18n.format("wayfarmap.test.will.nature");
        }
        return what;
    }

    /** What is ticked, its parts that aren't none: "2 mods, 5 kinds, ^gregtech:". */
    private static String choice(int mods, int blocks, int kinds, String expression) {
        List<String> parts = new ArrayList<>();
        if (mods > 0) {
            parts.add(I18n.format("wayfarmap.test.n.mods", mods));
        }
        if (blocks > 0) {
            parts.add(I18n.format("wayfarmap.test.n.blocks", blocks));
        }
        if (kinds > 0) {
            parts.add(I18n.format("wayfarmap.test.n.kinds", kinds));
        }
        if (!expression.trim()
            .isEmpty()) {
            parts.add(expression.trim());
        }
        return parts.isEmpty() ? I18n.format("wayfarmap.test.will.all") : String.join(", ", parts);
    }

    // ---------------------------------------------------------------- the screen

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        catalog();
        String searchText = search == null ? "" : search.getText();
        String expressionText = expression == null ? TestSettings.only : expression.getText();
        search = new GuiTextField(fontRendererObj, width / 2 - 100, 18, 200, 12);
        search.setMaxStringLength(100);
        search.setText(searchText);
        search.setFocused(true);
        int bottom = height - 26, toggles = height - 50, w = (width - 20 - 12) / 4;
        expression = new GuiTextField(fontRendererObj, 10, bottom + 4, width - 20 - 3 * 64 - 12, 12);
        expression.setMaxStringLength(500);
        expression.setText(expressionText);
        int lists = 36, listsEnd = toggles - 6, cw = (width - 20 - 8) / 10;
        modList.place(10, lists, cw * 3, listsEnd - lists);
        blockList.place(10 + cw * 3 + 4, lists, cw * 4, listsEnd - lists);
        kindList.place(10 + cw * 7 + 8, lists, width - 10 - (10 + cw * 7 + 8), listsEnd - lists);
        buttonList.clear();
        buttonList.add(new GuiButton(SCENE, 10, toggles, w, 20, ""));
        buttonList.add(new GuiButton(NATURE, 10 + (w + 4), toggles, w, 20, ""));
        buttonList.add(new GuiButton(LIGHT_ONLY, 10 + 2 * (w + 4), toggles, w, 20, ""));
        buttonList.add(new GuiButton(END, 10 + 3 * (w + 4), toggles, w, 20, ""));
        int bx = width - 10 - 3 * 64 - 8;
        buttonList.add(new GuiButton(CLEAR, bx, bottom, 64, 20, I18n.format("wayfarmap.test.clear")));
        buttonList.add(new GuiButton(CANCEL, bx + 68, bottom, 64, 20, I18n.format("gui.cancel")));
        buttonList.add(new GuiButton(SAVE, bx + 136, bottom, 64, 20, I18n.format("wayfarmap.test.save")));
        labels();
    }

    private static String partName(TestSettings.Part p) {
        return I18n.format(
            "wayfarmap.test.part." + p.name()
                .toLowerCase());
    }

    private void labels() {
        for (Object o : buttonList) {
            GuiButton b = (GuiButton) o;
            switch (b.id) {
                case SCENE:
                    b.displayString = I18n.format("wayfarmap.test.scene", partName(scene));
                    b.enabled = !lightOnly;
                    break;
                case NATURE:
                    b.displayString = I18n.format("wayfarmap.test.nature", partName(nature));
                    b.enabled = !lightOnly;
                    break;
                case LIGHT_ONLY:
                    b.displayString = I18n
                        .format("wayfarmap.test.lightonly", I18n.format(lightOnly ? "options.on" : "options.off"));
                    break;
                case END:
                    b.displayString = I18n.format(quit ? "wayfarmap.test.end.quit" : "wayfarmap.test.end.show");
                    break;
                default:
                    break;
            }
        }
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
    }

    @Override
    protected void actionPerformed(GuiButton b) {
        switch (b.id) {
            case SAVE:
                if (!TestSettings.setOnly(expression.getText())) {
                    problem = I18n.format("wayfarmap.test.bad_expression");
                    return;
                }
                TestSettings.mods.clear();
                TestSettings.mods.addAll(mods);
                TestSettings.blocks.clear();
                TestSettings.blocks.addAll(blocks);
                TestSettings.kinds.clear();
                TestSettings.kinds.addAll(kinds);
                TestSettings.scene = scene;
                TestSettings.nature = nature;
                TestSettings.lightOnly = lightOnly;
                TestSettings.quit = quit;
                TestSettings.save(AllBlocksTest.out());
                mc.displayGuiScreen(parent);
                break;
            case CANCEL:
                TestSettings.load(AllBlocksTest.out());
                mc.displayGuiScreen(parent);
                break;
            case CLEAR:
                mods.clear();
                blocks.clear();
                kinds.clear();
                expression.setText("");
                break;
            case SCENE:
                scene = scene.next();
                break;
            case NATURE:
                nature = nature.next();
                break;
            case LIGHT_ONLY:
                lightOnly = !lightOnly;
                break;
            case END:
                quit = !quit;
                break;
            default:
                break;
        }
        labels();
    }

    @Override
    protected void keyTyped(char c, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            actionPerformed((GuiButton) buttonList.get(5));
            return;
        }
        if (search.textboxKeyTyped(c, key)) {
            modList.scroll = blockList.scroll = kindList.scroll = 0;
        }
        expression.textboxKeyTyped(c, key);
    }

    @Override
    public void updateScreen() {
        search.updateCursorCounter();
        expression.updateCursorCounter();
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        super.mouseClicked(x, y, button);
        search.mouseClicked(x, y, button);
        expression.mouseClicked(x, y, button);
        for (Column c : new Column[] { modList, blockList, kindList }) {
            if (button == 0 && c.onBar(x, y)) {
                dragging = c;
                c.scrollTo(y);
                return;
            }
        }
        Row r = rowAt(x, y);
        if (r == null) {
            return;
        }
        boolean box = x < r.column.x + 4 + BOX + 2;
        if (r.kind != null) {
            toggleKind(r.group, r.block, r.kind);
        } else if (r.block != null) {
            if (box) {
                toggleBlock(r.group, r.block);
            } else {
                blockPicked = r.block;
                kindList.scroll = 0;
            }
        } else {
            if (box) {
                toggleMod(r.group);
            } else {
                modPicked = r.group;
                blockPicked = null;
                blockList.scroll = kindList.scroll = 0;
            }
        }
    }

    /** The list whose scroll bar is held. */
    private Column dragging;

    @Override
    protected void mouseClickMove(int x, int y, int button, long held) {
        super.mouseClickMove(x, y, button, held);
        if (dragging != null) {
            dragging.scrollTo(y);
        }
    }

    @Override
    protected void mouseMovedOrUp(int x, int y, int which) {
        super.mouseMovedOrUp(x, y, which);
        if (which >= 0) {
            dragging = null;
        }
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel == 0) {
            return;
        }
        int x = Mouse.getEventX() * width / mc.displayWidth,
            y = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        for (Column c : new Column[] { modList, blockList, kindList }) {
            if (c.inside(x, y)) {
                c.scroll = Math.max(0, Math.min(c.maxScroll(), c.scroll + (wheel > 0 ? -3 : 3)));
            }
        }
    }

    // ---------------------------------------------------------------- the lists

    /** A line of a list: a mod (block and kind null), a block of it (kind null) or a kind of that. */
    private static final class Row {

        Column column;
        String group, block, kind;
        String text;
        ItemStack icon;
        int state;
        boolean picked;
    }

    private final class Column {

        int x, y, w, h, scroll;
        final List<Row> rows = new ArrayList<>();

        void place(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        boolean inside(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }

        int visible() {
            return Math.max(1, (h - 14) / ROW);
        }

        int maxScroll() {
            return Math.max(0, rows.size() - visible());
        }

        void add(Row r) {
            r.column = this;
            rows.add(r);
        }

        static final int BAR = 6;

        boolean scrolls() {
            return rows.size() > visible();
        }

        /** Whether the point is on the scroll bar's track. */
        boolean onBar(int mx, int my) {
            return scrolls() && mx >= x + w - BAR - 1 && mx < x + w && my >= y + 14 && my < y + h;
        }

        int thumb() {
            return Math.max(10, (h - 14) * visible() / Math.max(1, rows.size()));
        }

        int thumbTop() {
            return y + 14 + (h - 14 - thumb()) * scroll / Math.max(1, maxScroll());
        }

        /** Scrolls so the thumb's middle is at the point. */
        void scrollTo(int my) {
            int track = h - 14 - thumb();
            if (track <= 0) {
                return;
            }
            double t = (my - (y + 14) - thumb() / 2.0) / track;
            scroll = (int) Math.round(Math.max(0, Math.min(1, t)) * maxScroll());
        }
    }

    /** The three lists as they are now: the search, what is picked and what is ticked. */
    private void fill() {
        modList.rows.clear();
        blockList.rows.clear();
        kindList.rows.clear();
        for (Map.Entry<String, Map<String, List<AllBlocksTest.Entry>>> m : catalog().entrySet()) {
            String group = m.getKey();
            if (!foundMod(group)) {
                continue;
            }
            Row r = new Row();
            r.group = group;
            r.text = modName(group) + " \u00a77("
                + m.getValue()
                    .size()
                + ")";
            r.state = modState(group);
            r.picked = group.equals(modPicked);
            modList.add(r);
        }
        Map<String, List<AllBlocksTest.Entry>> mod = modPicked == null ? null : catalog().get(modPicked);
        if (mod != null) {
            for (Map.Entry<String, List<AllBlocksTest.Entry>> b : mod.entrySet()) {
                if (!found(modPicked, b.getKey()) && !found(modPicked)) {
                    continue;
                }
                List<AllBlocksTest.Entry> list = b.getValue();
                Row r = new Row();
                r.group = modPicked;
                r.block = b.getKey();
                String name = shown.getOrDefault(list.get(0).label, "");
                String id = b.getKey()
                    .substring(
                        b.getKey()
                            .indexOf(':') + 1);
                r.text = name + (list.size() > 1 ? " \u00a77(" + list.size() + ")" : "") + " \u00a77" + id;
                r.icon = list.get(0).stack;
                r.state = blockState(modPicked, b.getKey());
                r.picked = b.getKey()
                    .equals(blockPicked);
                blockList.add(r);
            }
            List<AllBlocksTest.Entry> block = blockPicked == null ? null : mod.get(blockPicked);
            if (block != null) {
                for (AllBlocksTest.Entry e : block) {
                    Row r = new Row();
                    r.group = modPicked;
                    r.block = blockPicked;
                    r.kind = e.label;
                    int at = e.label.lastIndexOf('@');
                    r.text = (at < 0 ? "" : "\u00a77" + e.label.substring(at) + "\u00a7r ")
                        + shown.getOrDefault(e.label, "");
                    r.icon = e.stack;
                    r.state = kindTicked(modPicked, blockPicked, e.label) ? 2 : 0;
                    kindList.add(r);
                }
            }
        }
        for (Column c : new Column[] { modList, blockList, kindList }) {
            c.scroll = Math.min(c.scroll, c.maxScroll());
        }
    }

    private Row rowAt(int mx, int my) {
        for (Column c : new Column[] { modList, blockList, kindList }) {
            if (!c.inside(mx, my) || my < c.y + 14 || c.onBar(mx, my)) {
                continue;
            }
            int i = c.scroll + (my - c.y - 14) / ROW;
            return i >= 0 && i < c.rows.size() ? c.rows.get(i) : null;
        }
        return null;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partial) {
        drawDefaultBackground();
        fill();
        drawCenteredString(fontRendererObj, I18n.format("wayfarmap.test.setup.title"), width / 2, 5, 0xFFFFFF);
        if (search.getText()
            .isEmpty() && !search.isFocused()) {
            fontRendererObj
                .drawString(I18n.format("wayfarmap.test.search"), search.xPosition + 4, search.yPosition + 2, 0x808080);
        }
        search.drawTextBox();
        drawColumn(modList, I18n.format("wayfarmap.test.mods"), mouseX, mouseY);
        drawColumn(
            blockList,
            modPicked == null ? I18n.format("wayfarmap.test.blocks.pick")
                : I18n.format("wayfarmap.test.blocks", modName(modPicked)),
            mouseX,
            mouseY);
        drawColumn(
            kindList,
            blockPicked == null ? I18n.format("wayfarmap.test.kinds.pick") : I18n.format("wayfarmap.test.kinds"),
            mouseX,
            mouseY);
        String line = choice(mods.size(), blocks.size(), kinds.size(), "");
        fontRendererObj.drawString(line, width / 2 + 106, 20, 0xAAAAAA);
        expression.drawTextBox();
        if (expression.getText()
            .isEmpty() && !expression.isFocused()) {
            fontRendererObj.drawString(
                I18n.format("wayfarmap.test.expression"),
                expression.xPosition + 4,
                expression.yPosition + 2,
                0x808080);
        }
        if (problem != null) {
            drawCenteredString(fontRendererObj, problem, width / 2, height - 62, 0xFF6060);
        }
        super.drawScreen(mouseX, mouseY, partial);
    }

    private void drawColumn(Column c, String title, int mouseX, int mouseY) {
        drawRect(c.x, c.y, c.x + c.w, c.y + c.h, 0x90000000);
        fontRendererObj.drawString(fontRendererObj.trimStringToWidth(title, c.w - 6), c.x + 3, c.y + 3, 0xFFFFAA);
        int n = c.visible();
        for (int i = 0; i < n && c.scroll + i < c.rows.size(); i++) {
            Row r = c.rows.get(c.scroll + i);
            int ry = c.y + 14 + i * ROW;
            if (r.picked) {
                drawRect(c.x + 1, ry, c.x + c.w - 1, ry + ROW, 0x60FFFFFF);
            } else if (mouseX >= c.x && mouseX < c.x + c.w && mouseY >= ry && mouseY < ry + ROW) {
                drawRect(c.x + 1, ry, c.x + c.w - 1, ry + ROW, 0x30FFFFFF);
            }
            // The tick box: full, in part, empty.
            int bx = c.x + 4, by = ry + (ROW - BOX) / 2;
            drawRect(bx, by, bx + BOX, by + BOX, 0xFFA0A0A0);
            drawRect(bx + 1, by + 1, bx + BOX - 1, by + BOX - 1, 0xFF202020);
            if (r.state == 2) {
                drawRect(bx + 2, by + 2, bx + BOX - 2, by + BOX - 2, 0xFF60E060);
            } else if (r.state == 1) {
                drawRect(bx + 2, by + 3, bx + BOX - 2, by + BOX - 3, 0xFFE0C040);
            }
            int tx = bx + BOX + 4;
            if (r.icon != null) {
                drawIcon(r.icon, tx, ry + 1);
                tx += 18;
            }
            fontRendererObj.drawString(
                fontRendererObj.trimStringToWidth(r.text, c.x + c.w - tx - Column.BAR - 4),
                tx,
                ry + 5,
                0xFFFFFF);
        }
        if (c.scrolls()) {
            // The scroll bar: its track, and the thumb, lighter under the mouse or held.
            int bx = c.x + c.w - Column.BAR - 1, ty = c.thumbTop();
            drawRect(bx, c.y + 14, bx + Column.BAR, c.y + c.h - 1, 0xFF181818);
            boolean hot = dragging == c || c.onBar(mouseX, mouseY);
            drawRect(bx, ty, bx + Column.BAR, ty + c.thumb(), hot ? 0xFFC0C0C0 : 0xFF808080);
        }
    }

    /** Items whose icon threw once (a mod's renderer that needs a world): not drawn again. */
    private static final java.util.Set<String> noIcon = new java.util.HashSet<>();

    private void drawIcon(ItemStack stack, int x, int y) {
        String key = stack.getItem()
            .hashCode() + "@"
            + stack.getItemDamage();
        if (noIcon.contains(key)) {
            return;
        }
        try {
            GL11.glPushMatrix();
            RenderHelper.enableGUIStandardItemLighting();
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), stack, x, y);
        } catch (Throwable t) {
            noIcon.add(key);
            System.out.println("[wayfarmap allblocks] no icon for " + stack + ": " + t);
            // What it began drawing is ended, else every icon after it fails too.
            try {
                net.minecraft.client.renderer.Tessellator.instance.draw();
            } catch (Throwable ignored) {}
        } finally {
            RenderHelper.disableStandardItemLighting();
            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glPopMatrix();
        }
    }
}
