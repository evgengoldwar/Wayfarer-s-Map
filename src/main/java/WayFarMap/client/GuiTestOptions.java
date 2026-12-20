package WayFarMap.client;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import org.lwjgl.input.Keyboard;

/**
 * The test's options beside the blocks: whether the natural patch is built, which multiblocks are built (of the
 * blocks chosen, of every mod, of the mods ticked on {@link GuiMultiMods}), whether the game itself is photographed,
 * whether the
 * camera bench runs, whether a run starts by itself and closes the game at the end, the time of day of the shots.
 * Changes the settings screen's
 * copy: saved with its Save.
 */
final class GuiTestOptions extends GuiScreen {

    private static final int DONE = 0, BENCH = 1, NATURE = 2, TIME = 3, AUTO = 4, MULTI = 5, MULTI_MODS = 6, GAME = 7;

    private final GuiTestSettings parent;

    GuiTestOptions(GuiTestSettings parent) {
        this.parent = parent;
    }

    @Override
    public void initGui() {
        buttonList.clear();
        int x = width / 2 - 100, y = height / 6 + 24;
        buttonList.add(new GuiButton(BENCH, x, y, 200, 20, ""));
        buttonList.add(new GuiButton(NATURE, x, y + 24, 200, 20, ""));
        buttonList.add(new GuiButton(MULTI, x, y + 48, 200, 20, ""));
        buttonList.add(new GuiButton(MULTI_MODS, x, y + 72, 200, 20, ""));
        buttonList.add(new GuiButton(AUTO, x, y + 96, 200, 20, ""));
        buttonList.add(new GuiButton(TIME, x, y + 120, 200, 20, ""));
        buttonList.add(new GuiButton(GAME, x, y + 144, 200, 20, ""));
        buttonList.add(new GuiButton(DONE, x, y + 176, 200, 20, I18n.format("gui.done")));
        labels();
    }

    private static String onOff(boolean on) {
        return I18n.format(on ? "options.on" : "options.off");
    }

    private void labels() {
        for (Object o : buttonList) {
            GuiButton b = (GuiButton) o;
            switch (b.id) {
                case BENCH:
                    b.displayString = I18n.format("wayfarmap.test.bench", onOff(parent.bench));
                    break;
                case NATURE:
                    b.displayString = I18n.format("wayfarmap.test.nature", onOff(parent.nature));
                    break;
                case GAME:
                    b.displayString = I18n.format("wayfarmap.test.game", onOff(parent.game));
                    break;
                case MULTI:
                    b.displayString = I18n.format(
                        "wayfarmap.test.multiblocks",
                        parent.multiblocks == TestSettings.Multi.OFF ? onOff(false)
                            : I18n.format(
                                "wayfarmap.test.multiblocks." + parent.multiblocks.name()
                                    .toLowerCase()));
                    break;
                case MULTI_MODS:
                    b.displayString = I18n.format("wayfarmap.test.multimods", parent.multiMods.size());
                    b.enabled = parent.multiblocks == TestSettings.Multi.MODS;
                    break;
                case TIME:
                    b.displayString = I18n.format(
                        "wayfarmap.test.time",
                        I18n.format(
                            "wayfarmap.test.time." + parent.time.name()
                                .toLowerCase()));
                    break;
                case AUTO:
                    b.displayString = I18n.format(parent.auto ? "wayfarmap.test.auto.on" : "wayfarmap.test.auto.off");
                    break;
                default:
                    break;
            }
        }
    }

    @Override
    protected void actionPerformed(GuiButton b) {
        switch (b.id) {
            case DONE:
                mc.displayGuiScreen(parent);
                return;
            case BENCH:
                parent.bench = !parent.bench;
                break;
            case NATURE:
                parent.nature = !parent.nature;
                break;
            case GAME:
                parent.game = !parent.game;
                break;
            case MULTI:
                parent.multiblocks = parent.multiblocks.next();
                break;
            case MULTI_MODS:
                mc.displayGuiScreen(new GuiMultiMods(this, parent.multiMods));
                return;
            case TIME:
                parent.time = parent.time.next();
                break;
            case AUTO:
                parent.auto = !parent.auto;
                break;
            default:
                break;
        }
        labels();
    }

    @Override
    protected void keyTyped(char c, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(parent);
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partial) {
        drawDefaultBackground();
        drawCenteredString(
            fontRendererObj,
            I18n.format("wayfarmap.test.options.title"),
            width / 2,
            height / 6,
            0xFFFFFF);
        super.drawScreen(mouseX, mouseY, partial);
    }
}
