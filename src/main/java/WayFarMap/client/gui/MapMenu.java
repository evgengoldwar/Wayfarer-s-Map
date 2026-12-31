package WayFarMap.client.gui;

import java.util.ArrayList;
import java.util.List;

import WayFarMap.Config;
import WayFarMap.client.KeyHandler;
import WayFarMap.client.Lang;
import WayFarMap.client.TeamMates;
import WayFarMap.client.Teleport;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.client.gui.ui.Smooth;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.integration.ClaimsLayer;
import WayFarMap.client.integration.Mods;
import WayFarMap.client.integration.OpisLayer;
import WayFarMap.client.integration.PowerfailLayer;
import WayFarMap.client.integration.ProspectingLayer;
import WayFarMap.client.integration.ThaumcraftNodes;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.MapRegion;
import WayFarMap.client.waypoint.TeamWaypoints;
import WayFarMap.client.waypoint.Waypoint;
import WayFarMap.client.waypoint.WaypointManager;
import WayFarMap.client.waypoint.WaypointPresets;
import WayFarMap.client.waypoint.WaypointRenderer;
import WayFarMap.client.waypoint.WaypointShare;

/** Map menus, waypoint actions, dimension picker and their input handling. */
final class MapMenu {

    private final GuiWorldMap screen;

    MapMenu(GuiWorldMap screen) {
        this.screen = screen;
    }

    /** What the open menu is: the right click map menu, the mob filter, the modes or teammates. */
    static final int MENU_MAP = 0, MENU_MOBS = 1, MENU_ADDONS = 2, MENU_TEAM = 3, MENU_MODES = 5, MENU_CONFIRM = 6,
        MENU_WAYPOINT = 7;
    private static final int MENU_WIDTH = 130, TEAM_MENU_WIDTH = 190, MENU_ROW = 14;

    /** Dimension picker under the title; null when closed. */
    private List<MapManager.SavedDimension> dimensionList;
    private int dimensionListX, dimensionListWidth, dimensionOffset;
    /** Title bounds in the header, clickable to open the dimension picker. */
    int titleX0, titleX1;

    /** Right click menu; null when closed. */
    private List<MenuEntry> menu;
    private int menuX, menuY;
    private int menuKind;
    private int menuWidth = MENU_WIDTH;
    /** Waypoint copied with the menu or Ctrl+C, pasted with the map's menu or Ctrl+V; null when nothing is copied. */
    private static Waypoint copiedWaypoint;

    boolean hasMenu() {
        return menu != null;
    }

    boolean hasDimensions() {
        return dimensionList != null;
    }

    boolean teamMenu() {
        return menuKind == MENU_TEAM;
    }

    void closeMenu() {
        menu = null;
    }

    void closeAll() {
        closeMenu();
        dimensionList = null;
    }

    boolean escape() {
        if (hasDimensions()) {
            dimensionList = null;
            return true;
        }
        if (hasMenu()) {
            closeMenu();
            return true;
        }
        return false;
    }

    boolean scrollDimensions(int wheel) {
        if (!hasDimensions()) {
            return false;
        }
        int max = dimensionList.size() - dimensionRows();
        dimensionOffset = Math.max(0, Math.min(max, dimensionOffset - Integer.signum(wheel)));
        return true;
    }

    boolean click(int mouseX, int mouseY, int button) {
        if (clickDimensionList(mouseX, mouseY)) {
            return true;
        }
        if (button != 0 && hasMenu() && menuKind == MENU_CONFIRM) {
            closeMenu();
            return true;
        }
        if (clickMenu(mouseX, mouseY)) {
            return true;
        }
        if (button == 0 && titleX1 > titleX0 && Theme.inside(mouseX, mouseY, titleX0 - 4, 4, titleX1 + 4, 20)) {
            openDimensionList();
            return true;
        }
        return false;
    }

    /** One line of the right click menu. */
    static final class MenuEntry {

        final String label;
        final boolean enabled;
        final Runnable action;
        /** Checkbox state for a toggle (the menu then stays open), null for a plain entry. */
        final Boolean checked;
        /** Small icon before the label, or null. */
        String[] icon;
        /** Muted text on the right: the key that does the same, or null. */
        String hint;
        /** Destructive (deleting): red, with a line above it when it follows other entries. */
        boolean danger;
        /** The current choice of a list (e.g. the map's mode): marked with the accent bar and color. */
        boolean selected;
        /** Color of the icon (ARGB), 0 for the usual muted one. */
        int iconColor;
        /** Entries opened to the side while this one is hovered (marked with an arrow), or null. */
        List<MenuEntry> submenu;
        /** Run by the pencil on the right of the entry, or null for none. */
        Runnable edit;
        /** Waypoint whose marker is drawn in place of the icon, or null. */
        Waypoint preview;
        /** A line above the entry, setting it apart from the ones before. */
        boolean separated;

        MenuEntry(String label, boolean enabled, Runnable action) {
            this(label, enabled, action, null);
        }

        MenuEntry(String label, boolean enabled, Runnable action, Boolean checked) {
            this.label = label;
            this.enabled = enabled;
            this.action = action;
            this.checked = checked;
        }

        MenuEntry icon(String[] icon) {
            this.icon = icon;
            return this;
        }

        /** The key bound to the mod's binding of that name, shown on the right; nothing if it has none. */
        MenuEntry key(String binding) {
            this.hint = KeyHandler.keyName(binding);
            return this;
        }

        /** Muted text on the right, e.g. a key combination. */
        MenuEntry hint(String hint) {
            this.hint = hint;
            return this;
        }

        MenuEntry danger() {
            this.danger = true;
            return this;
        }

        MenuEntry selected(boolean selected) {
            this.selected = selected;
            return this;
        }

        MenuEntry iconColor(int color) {
            this.iconColor = color;
            return this;
        }

        MenuEntry submenu(List<MenuEntry> submenu) {
            this.submenu = submenu;
            return this;
        }

        MenuEntry edit(Runnable edit) {
            this.edit = edit;
            return this;
        }

        MenuEntry preview(Waypoint preview) {
            this.preview = preview;
            return this;
        }

        MenuEntry separated() {
            this.separated = true;
            return this;
        }
    }

    /** Menu under the mod layers button (classic layout): a checkbox per layer; it stays open to switch several. */
    void openAddonsMenu() {
        List<MenuEntry> entries = new ArrayList<>();
        if (Mods.isVisualProspectingLoaded()) {
            entries.add(
                addonToggle("wayfarmap.gui.ores", Config.showOreVeins, Config::toggleOreVeins).icon(Icons.ORE)
                    .iconColor(0xFF5BD6E0)
                    .key("ores"));
            entries.add(
                addonToggle("wayfarmap.gui.fluids", Config.showUndergroundFluids, Config::toggleUndergroundFluids)
                    .icon(Icons.SMALL_DROP)
                    .iconColor(0xFF3F8FE8)
                    .key("fluids"));
        }
        if (Mods.isClaimsAvailable()) {
            entries.add(addonToggle("wayfarmap.gui.claims", Config.showClaims, () -> {
                Config.toggleClaims();
                if (Config.showClaims) {
                    ClaimsLayer.onShow();
                }
            }).icon(Icons.CLAIM)
                .iconColor(0xFFF2C14E)
                .key("claims"));
        }
        if (Mods.isPowerfailsAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.powerfails", Config.showPowerfails, Config::togglePowerfails)
                    .icon(Icons.POWER)
                    .iconColor(0xFFFFD23F)
                    .key("powerfails"));
        }
        if (Mods.isThaumcraftNodesAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.nodes", Config.showThaumcraftNodes, Config::toggleThaumcraftNodes)
                    .icon(Icons.NODE)
                    .iconColor(0xFFC08CFF)
                    .key("nodes"));
        }
        if (Mods.isAe2Loaded()) {
            entries.add(
                addonToggle("wayfarmap.gui.wireless", Config.showWireless, Config::toggleWireless).icon(Icons.WIRELESS)
                    .iconColor(0xFF4FC3F7)
                    .key("wireless"));
        }
        if (Mods.isChargersAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.chargers", Config.showChargers, Config::toggleChargers).icon(Icons.CHARGER)
                    .iconColor(0xFFFFB300)
                    .key("chargers"));
        }
        if (Mods.isDronesAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.drones", Config.showDrones, Config::toggleDrones).icon(Icons.DRONE)
                    .iconColor(0xFF1DE9B6)
                    .key("drones"));
        }
        if (Mods.isGuardsAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.guards", Config.showGuards, Config::toggleGuards).icon(Icons.REPELLATOR)
                    .iconColor(0xFF76FF03)
                    .key("guards"));
        }
        if (Mods.isPollutionAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.pollution", Config.showPollution, Config::togglePollution).icon(Icons.SMOG)
                    .iconColor(0xFFFF8F00)
                    .key("pollution"));
        }
        if (Mods.isOpisAllowed()) {
            entries.add(
                addonToggle("wayfarmap.gui.opis_times", Config.showOpisTimes, MapLayers::toggleOpisTimes)
                    .icon(Icons.CHUNK_TIME)
                    .iconColor(0xFFFF7043)
                    .key("opis_times"));
            entries.add(
                addonToggle("wayfarmap.gui.opis_loaded", Config.showOpisLoaded, MapLayers::toggleOpisLoaded)
                    .icon(Icons.CHUNK_LOADED)
                    .iconColor(0xFF66BB6A)
                    .key("opis_loaded"));
        }
        if (Mods.isFlightAvailable()) {
            entries.add(
                addonToggle("wayfarmap.gui.flight", Config.showFlight, Config::toggleFlight).icon(Icons.FLIGHT)
                    .iconColor(0xFFE040FB)
                    .key("flight"));
        }
        menu = entries;
        menuKind = MENU_ADDONS;
        menuShown();
        menuWidth = menuWidthFor(entries, MENU_WIDTH);
        menuX = Math.max(2, Math.min(screen.addonsButton.xPosition, screen.width - menuWidth - 2));
        menuY = screen.addonsButton.yPosition + 18;
    }

    private MenuEntry addonToggle(String key, boolean on, Runnable toggle) {
        return new MenuEntry(Lang.format(key), true, () -> {
            toggle.run();
            screen.updateLightButtons();
        }, on);
    }

    /** Menu under the "Mobs" button: a checkbox for each kind of mob and for players; all off shows none. */
    void openMobsMenu() {
        List<MenuEntry> entries = new ArrayList<>();
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.neutral", Config.showPassiveMobs, Config::toggleNeutralMobs)
                .icon(Icons.SMALL_NEUTRAL)
                .iconColor(Theme.TEXT)
                .key("passive_mobs"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.ambient", Config.showAmbientMobs, Config::toggleAmbientMobs)
                .icon(Icons.SMALL_BAT)
                .iconColor(0xFFB57EDC)
                .key("ambient_mobs"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.friendly", Config.showOtherEntities, Config::toggleFriendlyMobs)
                .icon(Icons.SMALL_HEART)
                .iconColor(Theme.SUCCESS)
                .key("friendly_mobs"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.pets", Config.showPets, Config::togglePets).icon(Icons.SMALL_PAW)
                .iconColor(0xFFF2C14E)
                .key("pets"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.hostile", Config.showHostileMobs, Config::toggleHostileMobs)
                .icon(Icons.SMALL_CREEPER)
                .iconColor(Theme.DANGER)
                .key("hostile_mobs"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.players", Config.showOtherPlayers, Config::toggleOtherPlayers)
                .icon(Icons.SMALL_PERSON)
                .iconColor(Theme.ACCENT)
                .key("players"));
        entries.add(
            addonToggle("wayfarmap.gui.mobs.menu.items", Config.showItems, Config::toggleItems)
                .icon(Icons.SMALL_DIAMOND)
                .iconColor(0xFF5CE0D8)
                .key("items"));
        menu = entries;
        menuKind = MENU_MOBS;
        menuShown();
        menuWidth = menuWidthFor(entries, MENU_WIDTH);
        menuX = Math.max(2, Math.min(screen.mobsButton.xPosition, screen.width - menuWidth - 2));
        menuY = screen.mobsButton.yPosition + 18;
    }

    /**
     * Menu under the modes button: 2D map, 3D map, 2D map without plants, topography, biomes; the current one is
     * marked.
     */
    void openModesMenu() {
        List<MenuEntry> entries = new ArrayList<>();
        int current = GuiWorldMap.currentMode();
        for (int mode = 0; mode < GuiWorldMap.MODE_KEYS.length; mode++) {
            if (mode == GuiWorldMap.MODE_CHUNKLOAD && !ChunkLoadView.isAllowed()) {
                // Loading from the map is for operators: the mode isn't offered to others.
                continue;
            }
            final int value = mode;
            String label = Lang.format("wayfarmap.gui.modes." + GuiWorldMap.MODE_KEYS[mode]);
            entries.add(
                new MenuEntry(label, true, () -> screen.setMode(value)).icon(GuiWorldMap.MODE_ICONS[mode])
                    .iconColor(GuiWorldMap.MODE_COLORS[mode])
                    .selected(mode == current));
        }
        menu = entries;
        menuKind = MENU_MODES;
        menuShown();
        menuWidth = menuWidthFor(entries, MENU_WIDTH);
        menuX = Math.max(2, Math.min(screen.modesButton.xPosition, screen.width - menuWidth - 2));
        menuY = screen.modesButton.yPosition + 18;
    }

    private void openDimensionList() {
        if (dimensionList != null) {
            dimensionList = null;
            return;
        }
        menu = null;
        dimensionList = MapManager.INSTANCE.listSavedDimensions();
        String here = Lang.format("wayfarmap.gui.dimension_here");
        int widest = 0;
        for (MapManager.SavedDimension dimension : dimensionList) {
            widest = Math.max(
                widest,
                screen.font()
                    .getStringWidth(dimensionLabel(dimension))
                    + screen.font()
                        .getStringWidth("  " + here));
        }
        dimensionOffset = 0;
        int rows = dimensionRows();
        for (int i = 0; i < dimensionList.size(); i++) {
            if (dimensionList.get(i).id == GuiWorldMap.viewDimension()) {
                dimensionOffset = Math.min(dimensionList.size() - rows, Math.max(0, i - rows / 2));
                break;
            }
        }
        dimensionListWidth = Math.min(screen.width - 4, Math.max(titleX1 - titleX0 + 8, widest + 16));
        dimensionListX = Math.max(2, Math.min(titleX0 - 4, screen.width - dimensionListWidth - 2));
    }

    private static String dimensionLabel(MapManager.SavedDimension dimension) {
        return "[" + dimension.id + "] " + dimension.name;
    }

    private int dimensionRows() {
        int rows = Math.min(
            dimensionList.size(),
            Math.max(1, (screen.height - GuiWorldMap.HEADER_HEIGHT - GuiWorldMap.FOOTER_HEIGHT - 4) / MENU_ROW));
        // A resize can expose more rows below the last visible one.
        dimensionOffset = Math.min(dimensionOffset, dimensionList.size() - rows);
        dimensionListWidth = Math.min(dimensionListWidth, Math.max(1, screen.width - 4));
        dimensionListX = Math.max(2, Math.min(dimensionListX, screen.width - dimensionListWidth - 2));
        return rows;
    }

    void drawDimensionList(int mouseX, int mouseY) {
        int top = GuiWorldMap.HEADER_HEIGHT - 2;
        int rows = dimensionRows();
        int h = rows * MENU_ROW + 4;
        Theme.panel(dimensionListX, top, dimensionListX + dimensionListWidth, top + h);
        int shown = GuiWorldMap.viewDimension();
        int playerDimension = screen.client().theWorld.provider.dimensionId;
        String here = Lang.format("wayfarmap.gui.dimension_here");
        if (rows < dimensionList.size()) {
            int thumb = Math.max(4, (h - 4) * rows / dimensionList.size());
            int y = top + 2 + (h - 4 - thumb) * dimensionOffset / (dimensionList.size() - rows);
            int right = dimensionListX + dimensionListWidth;
            Theme.fill(right - 4, y, right - 2, y + thumb, Theme.ACCENT);
        }
        for (int i = 0; i < rows; i++) {
            MapManager.SavedDimension dimension = dimensionList.get(dimensionOffset + i);
            int y = top + 2 + i * MENU_ROW;
            if (dimension.id == shown) {
                Theme.fill(
                    dimensionListX + 1,
                    y,
                    dimensionListX + dimensionListWidth - 1,
                    y + MENU_ROW,
                    Theme.ACCENT_DIM);
            } else if (Theme
                .inside(mouseX, mouseY, dimensionListX, y, dimensionListX + dimensionListWidth, y + MENU_ROW)) {
                    Theme.fill(
                        dimensionListX + 1,
                        y,
                        dimensionListX + dimensionListWidth - 1,
                        y + MENU_ROW,
                        Theme.CONTROL_HOVER);
                }
            int suffix = dimension.id == playerDimension ? screen.font()
                .getStringWidth("  " + here) : 0;
            String label = Theme
                .ellipsize(screen.font(), dimensionLabel(dimension), Math.max(0, dimensionListWidth - 16 - suffix));
            Theme.text(screen.font(), label, dimensionListX + 6, y + 3, Theme.TEXT);
            if (dimension.id == playerDimension) {
                Theme.text(
                    screen.font(),
                    here,
                    dimensionListX + dimensionListWidth
                        - 6
                        - screen.font()
                            .getStringWidth(here),
                    y + 3,
                    Theme.TEXT_MUTED);
            }
        }
    }

    /** @return true if the click was taken by the dimension list (which then closes) */
    private boolean clickDimensionList(int mouseX, int mouseY) {
        if (dimensionList == null) {
            return false;
        }
        List<MapManager.SavedDimension> entries = dimensionList;
        int rows = dimensionRows();
        dimensionList = null;
        int top = GuiWorldMap.HEADER_HEIGHT - 2;
        for (int i = 0; i < rows; i++) {
            int y = top + 2 + i * MENU_ROW;
            if (Theme.inside(mouseX, mouseY, dimensionListX, y, dimensionListX + dimensionListWidth, y + MENU_ROW)) {
                screen.camera.showDimension(entries.get(dimensionOffset + i).id);
            }
        }
        return true;
    }

    /** Menu under the team button: every online teammate and the dimension they are in; a click goes there. */
    void openTeamMenu() {
        List<MenuEntry> entries = new ArrayList<>();
        for (TeamMates.Mate mate : TeamMates.INSTANCE.all()) {
            String where = "[" + mate.dimension + "] " + MapManager.INSTANCE.getDimensionName(mate.dimension);
            String label = mate.name + " \u00a77" + where;
            entries.add(
                new MenuEntry(
                    Theme.ellipsize(screen.font(), label, TEAM_MENU_WIDTH - 12),
                    true,
                    () -> screen.camera.goToTeammate(mate)));
        }
        menu = entries;
        menuKind = MENU_TEAM;
        menuShown();
        menuWidth = TEAM_MENU_WIDTH;
        menuX = Math.max(2, Math.min(screen.teamButton.xPosition, screen.width - TEAM_MENU_WIDTH - 2));
        menuY = screen.teamButton.yPosition + 18;
    }

    // ---------------------------------------------------------------- right click menu

    void openMenu(int mouseX, int mouseY) {
        int dimension = GuiWorldMap.viewDimension();
        // Teleporting works only within the player's dimension.
        boolean here = !MapManager.INSTANCE.isViewingOtherDimension();
        List<MenuEntry> entries = new ArrayList<>();
        // The vein under the mouse right now: the menu keeps it, since the mouse leaves the vein to click an entry.
        // The 3D view has no layers to point at.
        boolean flat = !screen.isoShown() && !screen.chunkloadShown();
        final Object vein = flat && Mods.isVisualProspectingLoaded() && Config.showOreVeins
            ? ProspectingLayer.getHoveredVein()
            : null;
        // Same for the power failure under the mouse.
        final Object powerfail = flat && MapLayers.powerfailsShown() ? PowerfailLayer.getHovered() : null;
        // And for the Thaumcraft node under the mouse.
        final Object node = flat && powerfail == null && MapLayers.nodesShown() ? ThaumcraftNodes.getHovered() : null;
        if (node != null) {
            entries.add(
                new MenuEntry(
                    Lang.format(ThaumcraftNodes.isTracked(node) ? "wayfarmap.node.untrack" : "wayfarmap.node.track"),
                    true,
                    () -> ThaumcraftNodes.toggleTracked(node)));
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.node.deplete"), true, () -> ThaumcraftNodes.markDepleted(node)));
        }
        if (powerfail != null) {
            entries.add(
                new MenuEntry(
                    Lang.format(
                        PowerfailLayer.isTracked(powerfail) ? "wayfarmap.node.untrack" : "wayfarmap.node.track"),
                    true,
                    () -> PowerfailLayer.toggleTracked(powerfail)));
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.powerfail.clear"), true, () -> PowerfailLayer.clear(powerfail))
                    .icon(Icons.SMALL_CHECK));
            final int[] at = PowerfailLayer.position(powerfail);
            entries.add(
                new MenuEntry(
                    Lang.format("wayfarmap.powerfail.waypoint"),
                    true,
                    () -> screen.client()
                        .displayGuiScreen(GuiEditWaypoint.create(screen, at[0], at[1] + 1, at[2], at[3])))
                            .icon(Icons.SMALL_PIN));
        }
        if (vein != null) {
            entries.add(
                new MenuEntry(
                    Lang.format(
                        ProspectingLayer.isTracked(vein) ? "wayfarmap.gui.vein_untrack" : "wayfarmap.gui.vein_track"),
                    true,
                    () -> ProspectingLayer.toggleTracked(vein)));
            entries.add(
                new MenuEntry(
                    Lang.format(
                        ProspectingLayer.isDepleted(vein) ? "wayfarmap.gui.vein_restore"
                            : "wayfarmap.gui.vein_deplete"),
                    true,
                    () -> ProspectingLayer.toggleDepleted(vein)).hint("Del / Backspace"));
        }
        int[] block = screen.camera.blockAt(mouseX, mouseY);
        final int bx = block[0];
        final int bz = block[2];
        // In 3D the block seen there gives the height, also in another dimension.
        final int seenY = block[1] >= 0 ? Math.min(255, block[1] + 1) : 0;
        final int safeY = here ? Teleport.findSafeY(screen.client().theWorld, bx, bz) : 0;
        // In 3D: where the block under the cursor is stood on: the floor of the storey looked into, under a roof the
        // floor below it, rather than the top of the column.
        final int[] seen = here && screen.isoShown() && block.length > 3
            ? Teleport.isoTarget(screen.client().theWorld, block)
            : null;
        if (!here) {
            // Another dimension: through the server's mod (it finds the ground) or CoFH's /cofh tpx.
            final int y = seenY > 0 ? seenY : MapManager.INSTANCE.getViewSurfaceHeight(bx, bz);
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.gui.teleport_here"), Teleport.isOtherDimensionAllowed(), () -> {
                    screen.client()
                        .displayGuiScreen(null);
                    Teleport.teleport(dimension, bx, y, bz);
                }).icon(Icons.SMALL_UP));
        } else if (seen != null) {
            entries.add(
                new MenuEntry(
                    Lang.format("wayfarmap.gui.teleport_here"),
                    Teleport.isAllowed(),
                    () -> Teleport.teleport(seen[0], seen[1], seen[2])).icon(Icons.SMALL_UP));
            if (seen[3] != 0) {
                // Under a roof: onto the roof itself as well.
                entries.add(
                    new MenuEntry(
                        Lang.format("wayfarmap.gui.teleport_roof"),
                        Teleport.isAllowed(),
                        () -> Teleport.teleport(block[0], seenY, block[2])).icon(Icons.SMALL_UP));
            }
        } else {
            entries.add(new MenuEntry(Lang.format("wayfarmap.gui.teleport_here"), Teleport.isAllowed(), () -> {
                if (safeY > 0) {
                    Teleport.teleport(bx, safeY, bz);
                } else {
                    // Unexplored or unknown height: ask which Y to go to.
                    screen.client()
                        .displayGuiScreen(new GuiTeleportY(screen, bx, bz));
                }
            }).icon(Icons.SMALL_UP));
        }
        final int chunkX = bx >> 4, chunkZ = bz >> 4;
        if (flat && MapLayers.opisShown()
            && OpisLayer.has(dimension, chunkX, chunkZ, Config.showOpisTimes, Config.showOpisLoaded)) {
            entries.add(new MenuEntry(Lang.format("wayfarmap.opis.teleport"), true, () -> {
                screen.client()
                    .displayGuiScreen(null);
                OpisLayer.teleport(dimension, chunkX, chunkZ);
            }).icon(Icons.SMALL_UP));
        }
        entries.add(
            new MenuEntry(
                Lang.format("wayfarmap.gui.new_waypoint"),
                true,
                () -> screen.client()
                    .displayGuiScreen(
                        GuiEditWaypoint.create(
                            screen,
                            bx,
                            safeY > 0 ? safeY : seenY > 0 ? seenY : screen.waypointY(bx, bz),
                            bz,
                            dimension))).icon(Icons.SMALL_PLUS)
                                .key("new_waypoint"));
        // A waypoint at once, without its editor: named by its coordinates, no icon.
        final int markY = safeY > 0 ? safeY : seenY > 0 ? seenY : screen.waypointY(bx, bz);
        if (copiedWaypoint != null) {
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.gui.paste"), true, () -> pasteWaypoint(bx, markY, bz))
                    .icon(Icons.SMALL_PASTE)
                    .hint("Ctrl+V"));
        }
        entries.add(
            new MenuEntry(
                Lang.format("wayfarmap.gui.quick_waypoint"),
                true,
                () -> WaypointManager.INSTANCE
                    .addWaypoint(new Waypoint(bx + ", " + markY + ", " + bz, bx, markY, bz, dimension)))
                        .icon(Icons.SMALL_FLAG)
                        .submenu(presetMenu(bx, markY, bz, dimension)));
        if (flat) {
            final int rx = bx >> MapRegion.SHIFT, rz = bz >> MapRegion.SHIFT;
            entries.add(
                new MenuEntry(
                    Lang.format("wayfarmap.gui.delete_region"),
                    true,
                    () -> confirmDeleteRegion(dimension, rx, rz)).icon(Icons.SMALL_TRASH)
                        .danger());
        }
        showMenu(entries, MENU_MAP, mouseX, mouseY);
    }

    /**
     * Menu of a waypoint on the map: share it in chat or with the team, teleport to it, edit, remove or disable it.
     * A teammate's one says whose it is, and is saved as an own one instead of edited or removed.
     */
    void openWaypointMenu(Waypoint waypoint, int mouseX, int mouseY) {
        List<MenuEntry> entries = new ArrayList<>();
        final boolean foreign = waypoint.isForeign();
        if (foreign) {
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.gui.shared_by", waypoint.ownerName), false, () -> {})
                    .icon(Icons.SMALL_PERSON));
        }
        entries.add(
            new MenuEntry(Lang.format("wayfarmap.gui.share_chat"), true, () -> WaypointShare.share(waypoint))
                .icon(Icons.SMALL_CHAT));
        // A switch like the team one: disabled, it is gone from the world and the minimap, faded on this map.
        entries.add(new MenuEntry(Lang.format("wayfarmap.gui.waypoint_enabled"), true, () -> {
            waypoint.enabled = !waypoint.enabled;
            WaypointManager.INSTANCE.waypointChanged();
        }, waypoint.enabled));
        // Teleporting needs /tp permission; into another dimension the server's mod or CoFH's /cofh tpx.
        boolean sameDimension = screen.client().theWorld != null
            && waypoint.dimension == screen.client().theWorld.provider.dimensionId;
        boolean canTeleport = sameDimension ? Teleport.isAllowed() : Teleport.isOtherDimensionAllowed();
        entries.add(new MenuEntry(Lang.format("wayfarmap.gui.teleport"), canTeleport, () -> {
            screen.client()
                .displayGuiScreen(null);
            Teleport.teleport(waypoint.dimension, waypoint.x, waypoint.y, waypoint.z);
        }).icon(Icons.SMALL_UP));
        if (foreign) {
            entries.add(
                new MenuEntry(
                    Lang.format("wayfarmap.gui.save_own"),
                    true,
                    () -> WaypointManager.INSTANCE.saveAsOwn(waypoint)).icon(Icons.SMALL_DISK));
        } else {
            entries.add(
                new MenuEntry(
                    Lang.format("wayfarmap.gui.edit"),
                    true,
                    () -> screen.client()
                        .displayGuiScreen(GuiEditWaypoint.edit(screen, waypoint))).icon(Icons.SMALL_PENCIL));
            final Waypoint original = WaypointManager.INSTANCE.getOriginal(waypoint);
            if (original != null) {
                // A copy of a teammate's waypoint: the map goes to the one it was made of.
                entries.add(
                    new MenuEntry(
                        Lang.format("wayfarmap.gui.go_original"),
                        true,
                        () -> screen.client()
                            .displayGuiScreen(GuiWorldMap.showing(original))).icon(Icons.SMALL_PIN));
            }
            if (!waypoint.death && (TeamWaypoints.INSTANCE.isAvailable() || waypoint.isShared())) {
                entries.add(new MenuEntry(Lang.format("wayfarmap.gui.team_share"), true, () -> {
                    WaypointManager.setShared(waypoint, !waypoint.isShared());
                    WaypointManager.INSTANCE.waypointChanged();
                }, waypoint.isShared()));
            }
        }
        entries.add(
            new MenuEntry(Lang.format("wayfarmap.gui.copy"), true, () -> copiedWaypoint = waypoint.copy())
                .icon(Icons.SMALL_COPY)
                .hint("Ctrl+C"));
        if (!foreign) {
            // Removing comes last, set apart.
            entries.add(
                new MenuEntry(Lang.format("wayfarmap.gui.remove"), true, () -> confirmRemoveWaypoint(waypoint))
                    .icon(Icons.SMALL_TRASH)
                    .danger());
        }
        showMenu(entries, MENU_WAYPOINT, mouseX, mouseY);
    }

    /** Places a copy of the copied waypoint at the block, in the dimension the map shows. */
    private void pasteWaypoint(int x, int y, int z) {
        if (copiedWaypoint == null) {
            return;
        }
        Waypoint pasted = copiedWaypoint.copy();
        pasted.x = x;
        pasted.y = y;
        pasted.z = z;
        pasted.dimension = GuiWorldMap.viewDimension();
        // An ordinary waypoint, saved like any other: shown even if the original was off, the player's own and not
        // shared whatever the original was, and a copy of a death marker is not one more death to keep or drop, nor
        // in the deaths' group.
        pasted.enabled = true;
        pasted.makeOwn();
        if (pasted.death) {
            pasted.death = false;
            pasted.diedAt = 0;
            pasted.group = null;
        }
        WaypointManager.INSTANCE.addWaypoint(pasted);
    }

    /** Ctrl+C on a waypoint copies it; anywhere else it forgets the copied one. */
    void copyAtMouse(int mouseX, int mouseY) {
        Waypoint hovered = screen.waypointAt(mouseX, mouseY);
        copiedWaypoint = hovered != null ? hovered.copy() : null;
    }

    /** The new waypoint key opens the editor for a waypoint at the block under the mouse, as the menu's entry does. */
    void newWaypointAtMouse(int mouseX, int mouseY) {
        if (screen.chunkloadShown()) {
            return;
        }
        int[] block = screen.camera.blockAt(mouseX, mouseY);
        int bx = block[0], bz = block[2];
        int seenY = block[1] >= 0 ? Math.min(255, block[1] + 1) : 0;
        int safeY = MapManager.INSTANCE.isViewingOtherDimension() ? 0
            : Teleport.findSafeY(screen.client().theWorld, bx, bz);
        int y = safeY > 0 ? safeY : seenY > 0 ? seenY : screen.waypointY(bx, bz);
        screen.client()
            .displayGuiScreen(GuiEditWaypoint.create(screen, bx, y, bz, GuiWorldMap.viewDimension()));
    }

    /** Ctrl+V pastes the copied waypoint under the mouse, at the same height a quick waypoint would get. */
    void pasteAtMouse(int mouseX, int mouseY) {
        if (copiedWaypoint == null || screen.chunkloadShown()) {
            return;
        }
        int[] block = screen.camera.blockAt(mouseX, mouseY);
        int bx = block[0], bz = block[2];
        int seenY = block[1] >= 0 ? Math.min(255, block[1] + 1) : 0;
        int safeY = MapManager.INSTANCE.isViewingOtherDimension() ? 0
            : Teleport.findSafeY(screen.client().theWorld, bx, bz);
        pasteWaypoint(bx, safeY > 0 ? safeY : seenY > 0 ? seenY : screen.waypointY(bx, bz), bz);
    }

    /**
     * Presets of quick waypoints, opened beside the quick waypoint: each puts down its waypoint at the block (only the
     * place is new), its pencil edits it; and a new one.
     */
    private List<MenuEntry> presetMenu(int x, int y, int z, int dimension) {
        List<MenuEntry> entries = new ArrayList<>();
        for (final Waypoint preset : WaypointPresets.INSTANCE.all()) {
            String name = preset.name == null || preset.name.trim()
                .isEmpty() ? Lang.format("wayfarmap.gui.preset_unnamed") : preset.name;
            entries.add(
                new MenuEntry(name, true, () -> WaypointPresets.place(preset, x, y, z, dimension)).preview(preset)
                    .edit(
                        () -> screen.client()
                            .displayGuiScreen(GuiEditWaypoint.editPreset(screen, preset))));
        }
        MenuEntry create = new MenuEntry(
            Lang.format("wayfarmap.gui.preset_new"),
            true,
            () -> screen.client()
                .displayGuiScreen(GuiEditWaypoint.createPreset(screen))).icon(Icons.SMALL_PLUS);
        entries.add(entries.isEmpty() ? create : create.separated());
        return entries;
    }

    /** Opens a menu at the point, as wide as its longest entry. */
    void showMenu(List<MenuEntry> entries, int kind, int x, int y) {
        int widest = menuWidthFor(entries, MENU_WIDTH);
        menu = entries;
        menuKind = kind;
        menuShown();
        menuWidth = widest;
        menuX = Math.max(2, Math.min(x, screen.width - widest - 2));
        menuY = Math.min(y, screen.height - entries.size() * MENU_ROW - 6);
    }

    private void confirmRemoveWaypoint(Waypoint waypoint) {
        List<MenuEntry> entries = new ArrayList<>();
        entries.add(
            new MenuEntry(
                Lang.format("wayfarmap.gui.delete_region_yes"),
                true,
                () -> WaypointManager.INSTANCE.removeWaypoint(waypoint)).icon(Icons.SMALL_TRASH)
                    .danger());
        entries.add(new MenuEntry(Lang.format("gui.cancel"), true, () -> {}));
        showMenu(entries, MENU_CONFIRM, menuX, menuY);
    }

    /** Asks before deleting a region of the flat map, in the same place as the menu was. */
    private void confirmDeleteRegion(int dimension, int rx, int rz) {
        List<MenuEntry> entries = new ArrayList<>();
        entries.add(
            new MenuEntry(
                Lang.format("wayfarmap.gui.delete_region_yes"),
                true,
                () -> MapManager.INSTANCE.deleteFlatRegion(dimension, rx, rz)).icon(Icons.SMALL_TRASH)
                    .danger());
        entries.add(new MenuEntry(Lang.format("gui.cancel"), true, () -> {}));
        showMenu(entries, MENU_CONFIRM, menuX, menuY);
    }

    /** How long a menu takes to drop open, in milliseconds. */
    private static final long MENU_OPEN_MS = 120;
    /** When the open menu was opened, and the kind and time of the last one closed by a click. */
    private long menuOpenedAt, menuClosedAt;
    private int menuClosedKind = -1;
    /** How lit each row of the open menu is by the mouse, for the entries it was made for. */
    private Smooth[] menuLight = new Smooth[0];
    private List<MenuEntry> menuLightFor;

    /**
     * A menu was just put up: it drops open, unless it is the same menu opened again right after a click in it (a
     * toggle that keeps the menu open, showing the new state).
     */
    private void menuShown() {
        long now = System.currentTimeMillis();
        if (menuKind != menuClosedKind || now - menuClosedAt > 200) {
            menuOpenedAt = now;
        }
    }

    /** Width of a menu: its longest label, with room for icons or checkboxes and for the key hints. */
    private int menuWidthFor(List<MenuEntry> entries, int minimum) {
        int widest = minimum;
        int iconColumn = iconColumn(entries);
        for (MenuEntry entry : entries) {
            int w = screen.font()
                .getStringWidth(entry.label) + 14;
            if (entry.checked != null) {
                w += 12;
            }
            if (entry.icon != null) {
                w += iconColumn + 5;
            }
            if (entry.hint != null) {
                w += screen.font()
                    .getStringWidth(entry.hint) + 12;
            }
            if (entry.submenu != null) {
                w += 10;
            }
            widest = Math.max(widest, w);
        }
        return widest;
    }

    void drawMenu(int mouseX, int mouseY) {
        int h = menu.size() * MENU_ROW + 4;
        if (menuLightFor != menu) {
            menuLightFor = menu;
            submenuOf = -1;
            menuLight = new Smooth[menu.size()];
            for (int i = 0; i < menuLight.length; i++) {
                menuLight[i] = new Smooth(0);
            }
        }
        // Drops open: cut to a growing part of its height, coming down a little.
        double t = Math.min(1, (System.currentTimeMillis() - menuOpenedAt) / (double) MENU_OPEN_MS);
        double open = 1 - Math.pow(1 - t, 3);
        int shownHeight = (int) Math.ceil(h * (0.35 + 0.65 * open));
        int drop = (int) Math.round((1 - open) * 4);
        int top = menuY - drop;
        Theme.clip(menuX, top, menuX + menuWidth, top + shownHeight);
        Theme.panel(menuX, top, menuX + menuWidth, top + h);
        for (int i = 0; i < menu.size(); i++) {
            MenuEntry entry = menu.get(i);
            int y = top + 2 + i * MENU_ROW;
            boolean hovered = entry.enabled && Theme.inside(mouseX, mouseY, menuX, y, menuX + menuWidth, y + MENU_ROW);
            double lit = menuLight[i].update(hovered ? 1 : 0, 22);
            if (entry.danger && i > 0 && !menu.get(i - 1).danger) {
                // Destructive entries are set apart by a line.
                Theme.fill(menuX + 4, y, menuX + menuWidth - 4, y + 1, Theme.BORDER);
            }
            if (entry.selected) {
                // The current choice: always marked, a little lit.
                Theme.fill(menuX + 1, y, menuX + menuWidth - 1, y + MENU_ROW, 0x60000000 | Theme.ACCENT_DIM & 0xFFFFFF);
                Theme.fill(menuX + 1, y, menuX + 3, y + MENU_ROW, Theme.ACCENT);
            }
            if (lit > 0.02) {
                int light = Theme.blend(Theme.CONTROL_HOVER & 0xFFFFFF, Theme.CONTROL_HOVER, lit);
                Theme.fill(menuX + 1, y, menuX + menuWidth - 1, y + MENU_ROW, light);
                int bar = entry.danger ? Theme.DANGER : Theme.ACCENT;
                Theme.fill(menuX + 1, y, menuX + 3, y + MENU_ROW, Theme.blend(bar & 0xFFFFFF, bar, lit));
            }
            int color = !entry.enabled ? Theme.TEXT_DISABLED : entry.danger ? Theme.DANGER : Theme.TEXT;
            int textX = menuX + 6;
            if (entry.checked != null) {
                // Checkbox.
                Theme.outline(menuX + 5, y + 3, menuX + 13, y + 11, entry.checked ? Theme.ACCENT : Theme.BORDER);
                if (entry.checked) {
                    Theme.fill(menuX + 7, y + 5, menuX + 11, y + 9, Theme.ACCENT);
                }
                textX = menuX + 18;
                if (entry.icon != null) {
                    textX = drawMenuIcon(entry, textX, y, hovered) + 4;
                }
            } else if (entry.icon != null) {
                textX = drawMenuIcon(entry, menuX + 6, y, hovered) + 5;
            }
            Theme.text(screen.font(), entry.label, textX, y + 3, color);
            if (entry.hint != null) {
                int hintX = menuX + menuWidth
                    - 6
                    - screen.font()
                        .getStringWidth(entry.hint);
                Theme.text(screen.font(), entry.hint, hintX, y + 3, Theme.TEXT_DISABLED);
            }
            if (entry.submenu != null) {
                drawArrow(menuX + menuWidth - 8, y + MENU_ROW / 2, hovered || submenuOf == i);
            }
        }
        Theme.unclip();
        if (open >= 1) {
            updateSubmenu(mouseX, mouseY);
            if (submenuOf >= 0) {
                drawSubmenu(mouseX, mouseY);
            }
        }
        boolean teleportAllowed = MapManager.INSTANCE.isViewingOtherDimension() ? Teleport.isOtherDimensionAllowed()
            : Teleport.isAllowed();
        if (menuKind == MENU_MAP && !teleportAllowed && open >= 1) {
            String note = Lang.format("wayfarmap.gui.no_teleport_permission");
            Theme.text(screen.font(), note, menuX + 2, menuY + h + 3, Theme.TEXT_DISABLED);
        }
    }

    /** Entry of the open menu whose submenu is open, or -1; where that submenu is. */
    private int submenuOf = -1;
    private int submenuX, submenuY, submenuWidth;
    /** Width of the pencil at the right of a submenu entry that can be edited. */
    private static final int EDIT_WIDTH = 14;

    /** Small arrow pointing right, centered on the height, its tip at the point. */
    private static void drawArrow(int x, int cy, boolean lit) {
        int color = lit ? Theme.ACCENT : Theme.TEXT_MUTED;
        for (int i = 0; i < 4; i++) {
            Theme.fill(x - 3 + i, cy - 3 + i, x - 2 + i, cy + 4 - i, color);
        }
    }

    /**
     * Opens the submenu of the entry under the mouse, or closes it when the mouse is on another entry; it stays open
     * while the mouse goes over to it or leaves the menus. Placed to the right of the menu, or to the left without
     * room.
     */
    private void updateSubmenu(int mouseX, int mouseY) {
        if (submenuOf >= 0 && submenuOf < menu.size()
            && Theme.inside(mouseX, mouseY, submenuX, submenuY, submenuX + submenuWidth, submenuY + submenuHeight())) {
            return;
        }
        for (int i = 0; i < menu.size(); i++) {
            int y = menuY + 2 + i * MENU_ROW;
            if (Theme.inside(mouseX, mouseY, menuX, y, menuX + menuWidth, y + MENU_ROW)) {
                MenuEntry entry = menu.get(i);
                if (entry.submenu == null || !entry.enabled) {
                    submenuOf = -1;
                } else if (submenuOf != i) {
                    submenuOf = i;
                    List<MenuEntry> sub = entry.submenu;
                    submenuWidth = Math.min(220, menuWidthFor(sub, 110) + 16 + EDIT_WIDTH);
                    submenuX = menuX + menuWidth - 1;
                    if (submenuX + submenuWidth > screen.width - 2) {
                        submenuX = Math.max(2, menuX - submenuWidth + 1);
                    }
                    submenuY = Math.max(2, Math.min(y - 2, screen.height - sub.size() * MENU_ROW - 6));
                }
                return;
            }
        }
        if (submenuOf >= menu.size()) {
            submenuOf = -1;
        }
    }

    private int submenuHeight() {
        return submenuHeightOf(menu.get(submenuOf).submenu);
    }

    private void drawSubmenu(int mouseX, int mouseY) {
        List<MenuEntry> sub = menu.get(submenuOf).submenu;
        int x0 = submenuX, x1 = submenuX + submenuWidth;
        Theme.panel(x0, submenuY, x1, submenuY + submenuHeight());
        for (int i = 0; i < sub.size(); i++) {
            MenuEntry entry = sub.get(i);
            int y = submenuY + 2 + i * MENU_ROW;
            boolean hovered = Theme.inside(mouseX, mouseY, x0, y, x1, y + MENU_ROW);
            boolean onEdit = hovered && entry.edit != null && mouseX >= x1 - EDIT_WIDTH - 2;
            if (entry.separated && i > 0) {
                Theme.fill(x0 + 4, y, x1 - 4, y + 1, Theme.BORDER);
            }
            if (hovered) {
                Theme.fill(x0 + 1, y, x1 - 1, y + MENU_ROW, Theme.CONTROL_HOVER);
                Theme.fill(x0 + 1, y, x0 + 3, y + MENU_ROW, Theme.ACCENT);
            }
            int textX = x0 + 6;
            if (entry.preview != null) {
                WaypointRenderer.drawMapMarker(entry.preview, x0 + 10, y + MENU_ROW / 2, 8f, false);
                textX = x0 + 19;
            } else if (entry.icon != null) {
                int color = hovered ? Theme.ACCENT : Theme.TEXT_MUTED;
                int iconY = y + (MENU_ROW - entry.icon.length) / 2;
                Icons.draw(entry.icon, x0 + 10 - Icons.width(entry.icon) / 2, iconY, color);
                textX = x0 + 19;
            }
            int room = x1 - textX - 4 - (entry.edit != null ? EDIT_WIDTH : 0);
            String label = entry.label;
            if (screen.font()
                .getStringWidth(label) > room) {
                label = screen.font()
                    .trimStringToWidth(
                        label,
                        room - screen.font()
                            .getStringWidth("..."))
                    + "...";
            }
            Theme.text(screen.font(), label, textX, y + 3, Theme.TEXT);
            if (entry.edit != null) {
                if (onEdit) {
                    Theme.fill(x1 - EDIT_WIDTH - 2, y + 1, x1 - 2, y + MENU_ROW - 1, Theme.CONTROL_HOVER);
                }
                String[] pencil = Icons.SMALL_PENCIL;
                Icons.draw(
                    pencil,
                    x1 - 2 - (EDIT_WIDTH + Icons.width(pencil)) / 2,
                    y + (MENU_ROW - pencil.length) / 2,
                    onEdit ? Theme.ACCENT : Theme.TEXT_MUTED);
            }
        }
    }

    /** A click in the open submenu runs its entry, or the entry's pencil; @return true if it was in the submenu */
    private boolean clickSubmenu(List<MenuEntry> entries, int mouseX, int mouseY) {
        if (submenuOf < 0 || submenuOf >= entries.size() || entries.get(submenuOf).submenu == null) {
            return false;
        }
        List<MenuEntry> sub = entries.get(submenuOf).submenu;
        int x1 = submenuX + submenuWidth;
        for (int i = 0; i < sub.size(); i++) {
            int y = submenuY + 2 + i * MENU_ROW;
            if (Theme.inside(mouseX, mouseY, submenuX, y, x1, y + MENU_ROW)) {
                MenuEntry entry = sub.get(i);
                if (entry.edit != null && mouseX >= x1 - EDIT_WIDTH - 2) {
                    entry.edit.run();
                } else if (entry.enabled) {
                    entry.action.run();
                }
                return true;
            }
        }
        return Theme.inside(mouseX, mouseY, submenuX, submenuY, x1, submenuY + submenuHeightOf(sub));
    }

    private static int submenuHeightOf(List<MenuEntry> sub) {
        return sub.size() * MENU_ROW + 4;
    }

    /** Whether the menu is a list of choices (one of its entries is the current one), like the modes. */
    private static boolean isChoiceMenu(List<MenuEntry> entries) {
        for (MenuEntry entry : entries) {
            if (entry.selected) {
                return true;
            }
        }
        return false;
    }

    /** Width of the column the menu's icons are centered in: its widest icon, so the labels line up. */
    private static int iconColumn(List<MenuEntry> entries) {
        int widest = 7;
        for (MenuEntry entry : entries) {
            if (entry.icon != null) {
                widest = Math.max(widest, Icons.width(entry.icon));
            }
        }
        return widest;
    }

    /** The entry's icon, centered in its row and in the menu's icon column; returns where the column ends. */
    private int drawMenuIcon(MenuEntry entry, int x, int y, boolean hovered) {
        int color;
        if (!entry.enabled) {
            color = Theme.TEXT_DISABLED;
        } else if (entry.danger) {
            color = Theme.DANGER;
        } else if (entry.iconColor != 0) {
            // Its own color: darker while its toggle is off, or in a list of choices while it isn't the one chosen.
            boolean on = entry.checked != null ? entry.checked : !isChoiceMenu(menu) || entry.selected;
            color = Theme.iconShade(entry.iconColor, hovered, false, !on);
        } else if (entry.selected || hovered) {
            color = Theme.ACCENT;
        } else {
            color = Theme.TEXT_MUTED;
        }
        int column = iconColumn(menu);
        int iconX = x + (column - Icons.width(entry.icon)) / 2;
        Icons.draw(entry.icon, iconX, y + (MENU_ROW - entry.icon.length) / 2, color);
        return x + column;
    }

    /** @return true if the click was taken by the menu (which then closes) */
    private boolean clickMenu(int mouseX, int mouseY) {
        if (menu == null) {
            return false;
        }
        List<MenuEntry> entries = menu;
        menu = null;
        menuClosedKind = menuKind;
        menuClosedAt = System.currentTimeMillis();
        boolean inSubmenu = clickSubmenu(entries, mouseX, mouseY);
        submenuOf = -1;
        if (inSubmenu) {
            return true;
        }
        for (int i = 0; i < entries.size(); i++) {
            int y = menuY + 2 + i * MENU_ROW;
            MenuEntry entry = entries.get(i);
            if (Theme.inside(mouseX, mouseY, menuX, y, menuX + menuWidth, y + MENU_ROW) && entry.enabled) {
                entry.action.run();
                if (entry.checked != null && menuKind == MENU_MOBS) {
                    // Toggles keep the menu open, showing the new state.
                    openMobsMenu();
                } else if (entry.checked != null && menuKind == MENU_ADDONS && screen.addonsButton != null) {
                    openAddonsMenu();
                }
            }
        }
        return true;
    }
}
