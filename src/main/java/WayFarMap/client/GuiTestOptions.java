package WayFarMap.client;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import org.lwjgl.input.Keyboard;

/**
 * The test's options beside the blocks: whether the lighting scene and the natural patch are built, the two alone, the
 * time of day of the shots, and what is done at the end. Changes the settings screen's copy: saved with its Save.
 */
final class GuiTestOptions extends GuiScreen {

    private static final int DONE = 0, SCENE = 1, NATURE = 2, LIGHT_ONLY = 3, TIME = 4, END = 5;

    private final GuiTestSettings parent;

    GuiTestOptions(GuiTestSettings parent) {
        this.parent = parent;
    }

    @Override
    public void initGui() {
        buttonList.clear();
        int x = width / 2 - 100, y = height / 6 + 24;
        buttonList.add(new GuiButton(SCENE, x, y, 200, 20, ""));
        buttonList.add(new GuiButton(NATURE, x, y + 24, 200, 20, ""));
        buttonList.add(new GuiButton(LIGHT_ONLY, x, y + 48, 200, 20, ""));
        buttonList.add(new GuiButton(END, x, y + 72, 200, 20, ""));
        buttonList.add(new GuiButton(TIME, x, y + 104, 200, 20, ""));
        buttonList.add(new GuiButton(DONE, x, y + 148, 200, 20, I18n.format("gui.done")));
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
                    b.displayString = I18n.format("wayfarmap.test.scene", partName(parent.scene));
                    b.enabled = !parent.lightOnly;
                    break;
                case NATURE:
                    b.displayString = I18n.format("wayfarmap.test.nature", partName(parent.nature));
                    b.enabled = !parent.lightOnly;
                    break;
                case LIGHT_ONLY:
                    b.displayString = I18n.format(
                        "wayfarmap.test.lightonly",
                        I18n.format(parent.lightOnly ? "options.on" : "options.off"));
                    break;
                case TIME:
                    b.displayString = I18n.format(
                        "wayfarmap.test.time",
                        I18n.format(
                            "wayfarmap.test.time." + parent.time.name()
                                .toLowerCase()));
                    break;
                case END:
                    b.displayString = I18n.format(parent.quit ? "wayfarmap.test.end.quit" : "wayfarmap.test.end.show");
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
            case SCENE:
                parent.scene = parent.scene.next();
                break;
            case NATURE:
                parent.nature = parent.nature.next();
                break;
            case LIGHT_ONLY:
                parent.lightOnly = !parent.lightOnly;
                break;
            case TIME:
                parent.time = parent.time.next();
                break;
            case END:
                parent.quit = !parent.quit;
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
        drawCenteredString(
            fontRendererObj,
            I18n.format("wayfarmap.test.time.hint"),
            width / 2,
            height / 6 + 24 + 104 + 26,
            0x909090);
        super.drawScreen(mouseX, mouseY, partial);
    }
}
