package WayFarMap.client.gui;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.MathHelper;
import net.minecraft.world.biome.BiomeGenBase;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import WayFarMap.Config;
import WayFarMap.Perf;
import WayFarMap.Tags;
import WayFarMap.WayFarMap;
import WayFarMap.client.IsoEntityDrawer;
import WayFarMap.client.KeyHandler;
import WayFarMap.client.Lang;
import WayFarMap.client.MapDrawer;
import WayFarMap.client.TeamMates;
import WayFarMap.client.gui.ui.FlatButton;
import WayFarMap.client.gui.ui.FlatTextField;
import WayFarMap.client.gui.ui.IconButton;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.client.gui.ui.ScaledScreen;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.integration.ChargersLayer;
import WayFarMap.client.integration.ClaimsLayer;
import WayFarMap.client.integration.DronesLayer;
import WayFarMap.client.integration.FlightLayer;
import WayFarMap.client.integration.GuardsLayer;
import WayFarMap.client.integration.Mods;
import WayFarMap.client.integration.OpisLayer;
import WayFarMap.client.integration.PollutionLayer;
import WayFarMap.client.integration.PowerfailLayer;
import WayFarMap.client.integration.ProspectingLayer;
import WayFarMap.client.integration.ThaumcraftNodes;
import WayFarMap.client.integration.WirelessLayer;
import WayFarMap.client.map.ChunkLoadClient;
import WayFarMap.client.map.ChunkLoadMissing;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.JourneyMapImport;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.MapRegion;
import WayFarMap.client.map.Topography;
import WayFarMap.client.map.export.MapExport;
import WayFarMap.client.map.iso.FreeView;
import WayFarMap.client.waypoint.Waypoint;
import WayFarMap.client.waypoint.WaypointManager;
import WayFarMap.client.waypoint.WaypointRenderer;

/** Fullscreen world map: drag to pan, mouse wheel to zoom. */
public class GuiWorldMap extends ScaledScreen {
    final MapViewStore views = new MapViewStore(this);
    final MapMenu menus = new MapMenu(this);
    final MapLayers layers = new MapLayers(this);
    final AreaLoadPanel area = new AreaLoadPanel(this);
    final MapCamera camera = new MapCamera(this);
    final IsoCamera isoCamera = new IsoCamera(this);
    final MapDrag drag = new MapDrag(this);
    Minecraft client() {
        return mc;
    }

    FontRenderer font() {
        return fontRendererObj;
    }

    void addLayerButton(IconButton button) {
        buttonList.add(button);
    }

    void tooltip(List<String> lines, int x, int y) {
        drawHoveringText(lines, x, y, fontRendererObj);
    }

    boolean controlDown() {
        return isCtrlKeyDown();
    }

    /** Test shots center the view before the optional tilt animation. */
    private void applyTestView(double yaw, double pitch, int cut, double scale, double x, double y, double z, double finalPitch) {
        welcome = false;
        welcomeWindowClosed = true;
        IsoCamera.isoYaw = yaw;
        IsoCamera.isoPitch = pitch;
        IsoCamera.isoCut = cut;
        camera.scale = scale;
        camera.zooming = false;
        camera.followPaused = true;
        isoCamera.glideYaw = Double.NaN;
        camera.centerOn(x, y, z);
        IsoCamera.isoPitch = finalPitch;
    }

    /** H hides the waypoints from this map and shows them again; kept while the game runs. */
    private static boolean waypointsHidden;

    static final int HEADER_HEIGHT = 24;
    private static final int COMPASS_Y = HEADER_HEIGHT + 6 + IsoCompass.RADIUS;
    static final int FOOTER_HEIGHT = 14;
    private static final float MARKER_SIZE = 12f;
    private static final float MIN_MARKER_SIZE = 6f;
    static final int ID_WAYPOINTS = 0, ID_LIGHT = 1, ID_SETTINGS = 3, ID_CAVES = 4, ID_GRID = 6, ID_HELP = 10,
        ID_MOBS = 11, ID_TEAM = 14, ID_EXPORT = 17, ID_FOLLOW = 18, ID_STATS = 19, ID_MODES = 20, ID_CLOSE = 21,
        ID_ABOUT = 22, ID_LAYER = 100, ID_ADDONS = 13;
    static final int SLIDER_WIDTH = 10;
    private static final String[] CAVE_MODE_KEYS = { "auto", "off", "on" };
    /** Lang key suffixes of {@link Config#gridStyle} values. */
    private static final String[] GRID_STYLE_KEYS = { "default", "regions", "chunks" };
    /** Lang key suffixes of {@link Config#mapLightMode} values. */
    private static final String[] LIGHT_MODE_KEYS = { "auto", "day", "night" };
    boolean initialized;

    /** Map lighting: auto, day or night, switched in turn. */
    private IconButton lightButton;
    private IconButton caveButton;
    /** The map's mode: 2D, 3D, topography or biomes, picked from a list. */
    IconButton modesButton;
    private IconButton gridButton;
    /** Open the map at the player every time, or where it was closed. */
    private IconButton followButton;
    IconButton mobsButton;
    /** Saves the whole map (flat or 3D) as a zoomable picture. */
    private IconButton exportButton;
    /** The button layout the header was built for ({@link Config#mapButtonLayout}). */
    private int builtLayout = -1;
    /** The buttons were made with those of the Opis layers: only for players with rights to it. */
    boolean builtOpis;
    /** The mod layers menu's button (classic layout); null in the modern one or without those mods. */
    IconButton addonsButton;
    /** Left edge of the buttons on the right of the header, and of those in its middle. */
    private int headerRightStart, headerCenterStart;
    /** Online teammates, to jump to them; shown only while there are some. */
    IconButton teamButton;
    /** Search of biomes, ore veins, fluids or power failures; kept between openings of the map. */
    static String searchText = "";
    FlatTextField searchField;
    private IconButton helpButton;
    private IconButton aboutButton;
    private boolean draggingCaveSlider;
    private int ticks;
    /** Waypoint to show in the middle of the map when it opens, or null. */
    private Waypoint focus;

    /** The world map opened on the waypoint, in its dimension. */
    public static GuiWorldMap showing(Waypoint waypoint) {
        GuiWorldMap map = new GuiWorldMap();
        map.focus = waypoint;
        return map;
    }

    @Override
    public void initGui() {
        super.initGui();
        checkWelcome();
        updateSurfaceView();
        if (!initialized && mc.thePlayer != null) {
            // Only on first open, not when the window is resized: back where the map was closed (unless it follows
            // the player), or at the player.
            initialized = true;
            MapManager.INSTANCE.stopViewing();
            if (Config.mapFollowPlayer || !views.restoreView()) {
                camera.centerOn(mc.thePlayer.posX, mc.thePlayer.boundingBox.minY, mc.thePlayer.posZ);
            }
            if (focus != null) {
                camera.centerOnWaypoint(focus);
                focus = null;
            }
            if (Mods.isVisualProspectingLoaded()) {
                ProspectingLayer.onOpenMap();
            }
            if (Mods.isOpisAvailable()) {
                OpisLayer.onShow();
            }
        }
        camera.lastFrameNanos = System.nanoTime();
        buttonList.clear();
        builtLayout = Config.mapButtonLayout;
        builtOpis = Mods.isOpisAllowed();
        addonsButton = null;
        layers.layerButtons.clear();
        if (classic()) {
            addClassicHeaderButtons();
        } else {
            addModernHeaderButtons();
        }

        addViewButtons();
    }

    /**
     * Modern header: the dimension's name on the left, the view switches in the middle (mobs, grid, mode, caves,
     * light, follow, teammates), the screens on the right (waypoints, data, pictures; settings, close).
     */
    private void addModernHeaderButtons() {
        int x = width - 24;
        // Top right corner: closes the map, like Esc.
        buttonList.add(new IconButton(ID_CLOSE, x, 4, Icons.CLOSE, Lang.format("wayfarmap.gui.close")));
        String settingsName = Lang.format("wayfarmap.gui.settings");
        IconButton settingsButton = new IconButton(ID_SETTINGS, 0, 4, Icons.SETTINGS, settingsName);
        settingsButton.iconColor = COLOR_SETTINGS;
        x = addIconButtonLeftOf(settingsButton, x, 8);
        // The others can be hidden in the settings; the settings button and the dimension title always stay.
        int gap = 8;
        exportButton = new IconButton(ID_EXPORT, 0, 4, Icons.CAMERA, Lang.format("wayfarmap.gui.export"));
        exportButton.iconColor = COLOR_EXPORT;
        if (Config.isMapButtonShown("export")) {
            x = addIconButtonLeftOf(exportButton, x, gap);
            gap = 3;
        }
        if (Config.isMapButtonShown("stats")) {
            IconButton statsButton = new IconButton(ID_STATS, 0, 4, Icons.STATS, Lang.format("wayfarmap.gui.data"));
            statsButton.iconColor = COLOR_STATS;
            x = addIconButtonLeftOf(statsButton, x, gap);
            gap = 3;
        }
        if (Config.isMapButtonShown("waypoints")) {
            IconButton waypointsButton = new IconButton(
                ID_WAYPOINTS,
                0,
                4,
                Icons.WAYPOINTS,
                Lang.format("wayfarmap.gui.waypoints"));
            waypointsButton.iconColor = COLOR_WAYPOINTS;
            x = addIconButtonLeftOf(waypointsButton, x, gap);
        }
        headerRightStart = x;
        layers.addLayerButtons();
    }

    /** The classic layout ({@link Config#MAP_LAYOUT_CLASSIC}). */
    private static boolean classic() {
        return Config.mapButtonLayout == Config.MAP_LAYOUT_CLASSIC;
    }

    /**
     * Classic header, left: settings, waypoints, data, pictures and the mod layers menu (the view switches are on the
     * right, the name in the middle, the zoom by the close button).
     */
    private void addClassicHeaderButtons() {
        int x = 4;
        String settingsName = Lang.format("wayfarmap.gui.settings");
        IconButton settingsButton = new IconButton(ID_SETTINGS, x, 4, Icons.SETTINGS, settingsName);
        settingsButton.iconColor = COLOR_SETTINGS;
        x = addIconButton(settingsButton, x);
        if (Config.isMapButtonShown("waypoints")) {
            IconButton waypointsButton = new IconButton(
                ID_WAYPOINTS,
                x,
                4,
                Icons.WAYPOINTS,
                Lang.format("wayfarmap.gui.waypoints"));
            waypointsButton.iconColor = COLOR_WAYPOINTS;
            x = addIconButton(waypointsButton, x);
        }
        if (Config.isMapButtonShown("stats")) {
            IconButton statsButton = new IconButton(ID_STATS, x, 4, Icons.STATS, Lang.format("wayfarmap.gui.data"));
            statsButton.iconColor = COLOR_STATS;
            x = addIconButton(statsButton, x);
        }
        exportButton = new IconButton(ID_EXPORT, x, 4, Icons.CAMERA, Lang.format("wayfarmap.gui.export"));
        exportButton.iconColor = COLOR_EXPORT;
        if (Config.isMapButtonShown("export")) {
            x = addIconButton(exportButton, x);
        }
        if (Config.isMapButtonShown("addons") && (Mods.isVisualProspectingLoaded() || Mods.isClaimsAvailable()
            || Mods.isPowerfailsAvailable()
            || Mods.isThaumcraftNodesAvailable()
            || Mods.isAe2Loaded()
            || Mods.isChargersAvailable()
            || Mods.isDronesAvailable()
            || Mods.isGuardsAvailable()
            || Mods.isPollutionAvailable()
            || builtOpis
            || Mods.isFlightAvailable())) {
            addonsButton = new IconButton(ID_ADDONS, x, 4, Icons.ADDONS, Lang.format("wayfarmap.gui.addons"));
            addonsButton.iconColor = COLOR_ADDONS;
            addIconButton(addonsButton, x);
        }
        // Top right corner: closes the map, like Esc.
        buttonList.add(new IconButton(ID_CLOSE, width - 24, 4, Icons.CLOSE, Lang.format("wayfarmap.gui.close")));
        headerRightStart = width - 24;
    }

    private int addIconButton(IconButton button, int x) {
        buttonList.add(button);
        return x + button.getWidth() + 3;
    }

    /** Right end of the buttons on the left of the classic header. */
    private int headerLeftEnd() {
        int end = 0;
        for (Object o : buttonList) {
            GuiButton button = (GuiButton) o;
            if (button.id == ID_WAYPOINTS || button.id == ID_SETTINGS
                || button.id == ID_STATS
                || button.id == ID_EXPORT
                || button.id == ID_ADDONS) {
                end = Math.max(end, button.xPosition + ((FlatButton) button).getWidth());
            }
        }
        return end;
    }

    /** The view switches (placed by {@link #layoutCenterButtons}), the footer's buttons and the search. */
    private void addViewButtons() {
        lightButton = new IconButton(ID_LIGHT, 0, 4, Icons.DAY_NIGHT, "");
        caveButton = new IconButton(ID_CAVES, 0, 4, Icons.CAVES, "");
        modesButton = new IconButton(ID_MODES, 0, 4, Icons.MAP2D, "");
        gridButton = new IconButton(ID_GRID, 0, 4, Icons.GRID, Lang.format("wayfarmap.gui.grid"));
        followButton = new IconButton(ID_FOLLOW, 0, 4, Icons.FOLLOW, Lang.format("wayfarmap.gui.follow"));
        mobsButton = new IconButton(ID_MOBS, 0, 4, Icons.MOBS, "");
        teamButton = new IconButton(ID_TEAM, 0, 4, Icons.TEAM, Lang.format("wayfarmap.gui.team"));
        caveButton.iconColor = COLOR_CAVES;
        gridButton.iconColor = COLOR_GRID;
        followButton.iconColor = COLOR_FOLLOW;
        mobsButton.iconColor = COLOR_MOBS;
        teamButton.iconColor = COLOR_TEAM;
        teamButton.visible = teamShown();
        followButton.visible = Config.isMapButtonShown("follow");
        lightButton.visible = Config.isMapButtonShown("light");
        caveButton.visible = Config.isMapButtonShown("caves");
        modesButton.visible = Config.isMapButtonShown("modes");
        gridButton.visible = Config.isMapButtonShown("grid");
        mobsButton.visible = Config.isMapButtonShown("mobs");
        for (IconButton button : centerButtons()) {
            buttonList.add(button);
        }
        updateLightButtons();
        menus.menu = null;
        menus.dimensionList = null;

        // Bottom right corner: about the mod, its author and links.
        aboutButton = new IconButton(
            ID_ABOUT,
            width - 22,
            height - FOOTER_HEIGHT + 1,
            Icons.ABOUT,
            Lang.format("wayfarmap.gui.about_button"));
        aboutButton.setHeight(13);
        aboutButton.iconColor = COLOR_HELP;
        aboutButton.visible = Config.isMapButtonShown("about");
        buttonList.add(aboutButton);
        // Next to it: the help screen with every feature explained.
        helpButton = new IconButton(
            ID_HELP,
            aboutButton.visible ? width - 44 : width - 22,
            height - FOOTER_HEIGHT + 1,
            Icons.HELP,
            Lang.format("wayfarmap.gui.help_button"));
        helpButton.setHeight(13);
        helpButton.iconColor = COLOR_HELP;
        helpButton.visible = Config.isMapButtonShown("help");
        buttonList.add(helpButton);

        Keyboard.enableRepeatEvents(true);
        searchField = new FlatTextField(fontRendererObj, width / 2 - 90, HEADER_HEIGHT + 4, 180, 14)
            .setHint(Lang.format("wayfarmap.gui.search_hint"))
            .setOnCleared(() -> {
                searchText = "";
                layers.applySearch();
            });
        searchField.setMaxStringLength(40);
        searchField.setText(searchText);
        layers.applySearch();
    }

    /** The teammates button: while some are online, unless hidden in the settings. */
    private boolean teamShown() {
        return Config.isMapButtonShown("team") && !TeamMates.INSTANCE.all()
            .isEmpty();
    }

    /** Buttons in the middle of the header, from the left to the right. */
    private IconButton[] centerButtons() {
        return new IconButton[] { mobsButton, gridButton, modesButton, caveButton, lightButton, followButton,
            teamButton };
    }

    /**
     * Places the view switches next to each other, leaving out hidden ones: around the middle of the header, or in
     * the classic layout on its right, from the zoom leftwards (follow, light, caves, mode, grid, mobs, teammates).
     */
    private void layoutCenterButtons() {
        if (classic()) {
            // Left of the zoom text, which is left of the close button.
            int right = width - 58;
            for (IconButton button : new IconButton[] { followButton, lightButton, caveButton, modesButton, gridButton,
                mobsButton, teamButton }) {
                if (!button.visible) {
                    continue;
                }
                right -= button.getWidth();
                button.xPosition = right;
                right -= 3;
            }
            headerCenterStart = right;
            return;
        }
        int total = 0;
        for (IconButton button : centerButtons()) {
            if (button.visible) {
                total += button.getWidth() + 3;
            }
        }
        int left = width / 2 - Math.max(0, total - 3) / 2;
        // Never under the buttons on the right when the window is narrow.
        left = Math.min(left, headerRightStart - 8 - Math.max(0, total - 3));
        headerCenterStart = left;
        for (IconButton button : centerButtons()) {
            if (!button.visible) {
                continue;
            }
            button.xPosition = left;
            left += button.getWidth() + 3;
        }
    }

    // ---------------------------------------------------------------- 3D view

    /** True when the map is drawn in 3D: the surface (biome view and cave layers stay flat). */
    boolean isoShown() {
        return Config.isometric && !layers.columnViewShown() && MapManager.INSTANCE.getViewCaveLayer() < 0;
    }

    /** The scripted run over the 3D map, while one goes ({@link IsoBench}). */
    private IsoBench bench;

    private IsoBench.Camera benchCamera() {
        IsoCamera.syncIsoAngles();
        camera.followPaused = true;
        return new IsoBench.Camera() {

            @Override
            public double yaw() {
                return IsoCamera.isoYaw;
            }

            @Override
            public double standardYaw() {
                return IsoCamera.standardYaw(Config.isoRotation);
            }

            @Override
            public void set(double yaw, double pitch, double scale, double x, double z, int cut) {
                IsoCamera.isoYaw = yaw;
                IsoCamera.isoPitch = pitch;
                camera.scale = scale;
                camera.zooming = false;
                isoCamera.glideYaw = Double.NaN;
                camera.followPaused = true;
                camera.centerX = x;
                camera.centerZ = z;
                IsoCamera.isoCut = cut;
            }

            @Override
            public double scale() {
                return camera.scale;
            }

            @Override
            public double centerX() {
                return camera.centerX;
            }

            @Override
            public double centerZ() {
                return camera.centerZ;
            }

            @Override
            public double groundY() {
                return camera.middlePoint()[1];
            }

            @Override
            public void pressR() {
                isoCamera.glideToStandard();
            }

            @Override
            public boolean gliding() {
                return !Double.isNaN(isoCamera.glideYaw);
            }
        };
    }

    /** Puts the button {@code gap} pixels left of {@code x}; returns its left edge. */
    private int addIconButtonLeftOf(IconButton button, int x, int gap) {
        button.xPosition = x - gap - button.getWidth();
        buttonList.add(button);
        return button.xPosition;
    }

    /** "Mobs: neutral, ambient, friendly, pets, hostile, players", or that none are shown. */
    private static String mobsButtonText() {
        List<String> shown = new ArrayList<>();
        if (Config.showPassiveMobs) {
            shown.add(Lang.format("wayfarmap.gui.mobs.neutral"));
        }
        if (Config.showAmbientMobs) {
            shown.add(Lang.format("wayfarmap.gui.mobs.ambient"));
        }
        if (Config.showOtherEntities) {
            shown.add(Lang.format("wayfarmap.gui.mobs.friendly"));
        }
        if (Config.showPets) {
            shown.add(Lang.format("wayfarmap.gui.mobs.pets"));
        }
        if (Config.showHostileMobs) {
            shown.add(Lang.format("wayfarmap.gui.mobs.hostile"));
        }
        if (Config.showOtherPlayers) {
            shown.add(Lang.format("wayfarmap.gui.mobs.players"));
        }
        if (Config.showItems) {
            shown.add(Lang.format("wayfarmap.gui.mobs.items"));
        }
        return Lang.format("wayfarmap.gui.mobs") + ": "
            + (shown.isEmpty() ? Lang.format("wayfarmap.gui.mobs.none") : String.join(", ", shown));
    }

    /** Opens the pictures of the map: making one of what the map shows, and the ones made so far. */
    private void openPictures() {
        String what;
        int caveLayer = MapManager.INSTANCE.getViewCaveLayer();
        if (layers.biomeViewShown()) {
            what = "biomes";
        } else if (Topography.isShown()) {
            what = "topo";
        } else if (caveLayer >= 0) {
            what = "caves_" + caveLayer * 16 + "-" + (caveLayer * 16 + 15);
        } else {
            what = Config.showPlants ? "2d" : "bare";
        }
        File world = MapManager.INSTANCE.getWorldDirectory();
        String name = (world == null ? "map" : world.getName()) + "_" + MapManager.INSTANCE.getViewedDimensionName();
        mc.displayGuiScreen(
            new GuiMapPictures(
                this,
                viewDimension(),
                isoShown(),
                what,
                name,
                MapManager.INSTANCE.getViewedDimensionName()));
    }

    private static String caveButtonText() {
        return Lang.format("wayfarmap.gui.caves") + ": "
            + Lang.format("wayfarmap.option.map.caveMode." + CAVE_MODE_KEYS[Config.caveMode]);
    }

    /** The forced mode is highlighted; with both off the map follows the time of day. */
    void updateLightButtons() {
        if (searchField != null) {
            // The layers shown may have changed; send them the search.
            layers.applySearch();
        }
        // Lighting: the sun or the moon when fixed, a half dark circle with a dot when automatic.
        int light = Config.mapLightMode >= 0 && Config.mapLightMode < LIGHT_MODE_KEYS.length ? Config.mapLightMode
            : Config.LIGHT_AUTO;
        lightButton.icon = light == Config.LIGHT_DAY ? Icons.DAY
            : light == Config.LIGHT_NIGHT ? Icons.NIGHT : Icons.DAY_NIGHT;
        lightButton.iconColor = light == Config.LIGHT_NIGHT ? COLOR_MOON : COLOR_SUN;
        lightButton.active = light != Config.LIGHT_AUTO;
        lightButton.badge = light == Config.LIGHT_AUTO ? Theme.ACCENT : 0;
        lightButton.tooltip = Lang.format("wayfarmap.option.map.lightMode") + ": "
            + Lang.format("wayfarmap.option.map.lightMode." + LIGHT_MODE_KEYS[light]);
        // Caves: highlighted when on, a dot when automatic, dimmed when off.
        caveButton.active = Config.caveMode == Config.CAVES_ON;
        caveButton.dim = Config.caveMode == Config.CAVES_OFF;
        caveButton.badge = Config.caveMode == Config.CAVES_AUTO ? Theme.ACCENT : 0;
        caveButton.tooltip = caveButtonText();
        int mode = currentMode();
        modesButton.icon = MODE_ICONS[mode];
        modesButton.iconColor = MODE_COLORS[mode];
        modesButton.active = mode != MODE_FLAT;
        modesButton.tooltip = Lang.format("wayfarmap.gui.modes") + ": "
            + Lang.format("wayfarmap.gui.modes." + MODE_KEYS[mode]);
        gridButton.active = Config.chunkGrid;
        gridButton.badge = Config.chunkGrid && Config.gridStyle != Config.GRID_DEFAULT ? Theme.ACCENT : 0;
        String gridStyle = GRID_STYLE_KEYS[Config.gridStyle >= 0 && Config.gridStyle < GRID_STYLE_KEYS.length
            ? Config.gridStyle
            : 0];
        gridButton.tooltip = Lang.format("wayfarmap.gui.grid") + ": "
            + Lang.format(
                Config.chunkGrid ? "wayfarmap.option.map.gridStyle." + gridStyle : "wayfarmap.option.map.caveMode.off");
        followButton.active = Config.mapFollowPlayer;
        layoutCenterButtons();
        layers.updateLayerButtons();
        // Mobs: highlighted while some are hidden, dim when none are shown; a dot when only hostile or only
        // peaceful mobs are left.
        boolean peaceful = Config.showPassiveMobs || Config.showAmbientMobs
            || Config.showOtherEntities
            || Config.showPets;
        boolean hostile = Config.showHostileMobs;
        mobsButton.active = !Config.allMobsShown();
        mobsButton.dim = Config.noMobsShown();
        mobsButton.badge = peaceful && !hostile ? Theme.SUCCESS : hostile && !peaceful ? Theme.DANGER : 0;
        mobsButton.tooltip = mobsButtonText();
        if (addonsButton != null) {
            addonsButton.active = MapLayers.prospectingLayerShown() || Config.showClaims && Mods.isClaimsAvailable()
                || MapLayers.powerfailsShown()
                || MapLayers.nodesShown()
                || MapLayers.wirelessShown()
                || MapLayers.chargersShown()
                || MapLayers.dronesShown()
                || MapLayers.guardsShown()
                || MapLayers.pollutionShown()
                || MapLayers.opisShown()
                || MapLayers.flightShown();
        }
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == ID_WAYPOINTS) {
            mc.displayGuiScreen(new GuiWaypointList(this));
        } else if (button.id == ID_STATS) {
            mc.displayGuiScreen(new GuiMapData(this));
        } else if (button.id == ID_TEAM) {
            menus.openTeamMenu();
        } else if (button.id == ID_ADDONS && addonsButton != null) {
            menus.openAddonsMenu();
        } else if (button.id >= ID_LAYER && button.id < ID_LAYER + layers.layerButtons.size()) {
            layers.layerButtons.get(button.id - ID_LAYER).toggle.run();
            updateLightButtons();
        } else if (button.id == ID_FOLLOW) {
            Config.toggleFollowPlayer();
            camera.followPaused = false;
            updateLightButtons();
            if (Config.mapFollowPlayer) {
                // Turned on: show the player now, as the map will be every time it opens.
                camera.showDimension(mc.theWorld.provider.dimensionId);
                camera.flyTo(mc.thePlayer.posX, mc.thePlayer.boundingBox.minY, mc.thePlayer.posZ);
                camera.zooming = false;
            }
        } else if (button.id == ID_GRID) {
            Config.cycleGrid();
            updateLightButtons();
        } else if (button.id == ID_MODES) {
            menus.openModesMenu();
        } else if (button.id == ID_EXPORT) {
            openPictures();
        } else if (button.id == ID_CAVES) {
            Config.cycleCaveMode();
            updateLightButtons();
        } else if (button.id == ID_SETTINGS) {
            mc.displayGuiScreen(new GuiSettings(this));
        } else if (button.id == ID_MOBS) {
            menus.openMobsMenu();
        } else if (button.id == ID_CLOSE) {
            mc.displayGuiScreen(null);
        } else if (button.id == ID_HELP) {
            mc.displayGuiScreen(new GuiHelp(this));
        } else if (button.id == ID_ABOUT) {
            mc.displayGuiScreen(new GuiAbout(this));
        } else if (button.id == ID_LIGHT) {
            // Auto -> day -> night -> auto.
            Config.setMapLightMode(
                Config.mapLightMode == Config.LIGHT_AUTO ? Config.LIGHT_DAY
                    : Config.mapLightMode == Config.LIGHT_DAY ? Config.LIGHT_NIGHT : Config.LIGHT_AUTO);
            updateLightButtons();
        }
    }

    /** Switches between the flat map and the 3D view, keeping the same place in the middle. */
    /**
     * Modes of the map, in the order of the list: flat in block colors, 3D, flat without grass and flowers,
     * topography, biomes.
     */
    static final int MODE_FLAT = 0, MODE_ISO = 1, MODE_BARE = 2, MODE_TOPO = 3, MODE_BIOMES = 4,
        MODE_CHUNKLOAD = 5;
    static final String[] MODE_KEYS = { "flat", "iso", "bare", "topo", "biomes", "chunkload" };
    static final String[][] MODE_ICONS = { Icons.MAP2D, Icons.ISO, Icons.NO_PLANTS, Icons.TOPO, Icons.BIOMES,
        Icons.CHUNKLOAD };
    /** Each mode's color, on its icon in the modes menu and on the modes button. */
    static final int[] MODE_COLORS = { 0xFF5BD6E0, 0xFFE8A040, 0xFFE87AA0, 0xFF4FC3A8, 0xFF8BD450, 0xFFC08CFF };
    /** Colors of the header's icons. */
    private static final int COLOR_ADDONS = 0xFF5BD6E0;
    private static final int COLOR_SETTINGS = 0xFFAAB4C3, COLOR_WAYPOINTS = 0xFFE5534B, COLOR_STATS = 0xFF3FB950,
        COLOR_EXPORT = 0xFFF2C14E, COLOR_CAVES = 0xFFC8A070, COLOR_GRID = 0xFF7FB2FF, COLOR_FOLLOW = 0xFFFF7B72,
        COLOR_MOBS = 0xFF6CC24A, COLOR_TEAM = 0xFF4C9AFF, COLOR_SUN = 0xFFFFD23F, COLOR_MOON = 0xFFB9C7FF,
        COLOR_HELP = 0xFF4C9AFF;
    /**
     * The area loading view: the flat map with the chunks on it, those saved in the world and those picked to be
     * loaded.
     */
    private static boolean chunkloadView;

    static int currentMode() {
        if (Config.mapDisplayMode == Config.DISPLAY_BIOMES) {
            return MODE_BIOMES;
        }
        if (Config.mapDisplayMode == Config.DISPLAY_TOPO) {
            return MODE_TOPO;
        }
        if (Config.isometric) {
            return MODE_ISO;
        }
        return chunkloadView ? MODE_CHUNKLOAD : Config.showPlants ? MODE_FLAT : MODE_BARE;
    }

    /** Switches the map's mode, keeping the point in the middle of the screen there (2D and 3D place it apart). */
    void setMode(int mode) {
        double[] middle = camera.middlePoint();
        int display = mode == MODE_TOPO ? Config.DISPLAY_TOPO
            : mode == MODE_BIOMES ? Config.DISPLAY_BIOMES : Config.DISPLAY_BLOCKS;
        Config.setMapMode(mode == MODE_ISO, display);
        // The map without grass and flowers is kept along with the surface: switching only picks the one drawn.
        Config.setShowPlants(mode != MODE_BARE);
        chunkloadView = mode == MODE_CHUNKLOAD;
        updateSurfaceView();
        camera.centerOn(middle[0], middle[1], middle[2]);
        camera.zooming = false;
        updateLightButtons();
        layers.applySearch();
    }

    // ---------------------------------------------------------------- welcome window

    /**
     * Written when the welcome window is closed, with the mod's version then: the window shows again when the mod
     * is newer than that. Empty when it was written before the version was kept.
     */
    private static final String WELCOME_FILE = "welcome-shown";
    /** The welcome window is open: the map takes no input until it is closed. */
    boolean welcome;
    private WelcomeWindow welcomeWindow;
    /** The welcome window was closed while this map was open: not shown again when the map is laid out again. */
    private boolean welcomeWindowClosed;

    private File welcomeFile() {
        return new File(new File(mc.mcDataDir, "wayfarmap"), WELCOME_FILE);
    }

    /**
     * The version the welcome window was last closed in: null if it never was (the mod was just installed), empty
     * if it was before the version was kept.
     */
    private String seenVersion() {
        File file = welcomeFile();
        if (!file.exists()) {
            return null;
        }
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            WayFarMap.LOG.warn("Could not read " + file, e);
            // Not shown again and again only because the file can't be read.
            return Tags.VERSION;
        }
    }

    /**
     * Opens the welcome window the first time the map is opened after installing the mod, and again after it is
     * updated. The first time, the mod's language is set to the game's if the mod has it.
     */
    private void checkWelcome() {
        if (welcomeWindow != null) {
            welcome = !welcomeWindowClosed;
            return;
        }
        String seen = seenVersion();
        boolean firstRun = seen == null;
        boolean updated = !firstRun && Changelog.compare(seen, Tags.VERSION) < 0;
        welcome = firstRun || updated;
        if (!welcome) {
            return;
        }
        if (firstRun) {
            guessLanguage();
        }
        welcomeWindow = new WelcomeWindow(fontRendererObj, updated ? seen : null);
    }

    /** The mod's language as the game's, if the mod has it and none was chosen yet. */
    private void guessLanguage() {
        if (Config.modLanguage != 0 || mc.gameSettings == null || mc.gameSettings.language == null) {
            return;
        }
        for (int i = 0; i < Lang.CODES.length; i++) {
            if (Lang.CODES[i].equalsIgnoreCase(mc.gameSettings.language)) {
                Config.modLanguage = i;
                Config.save();
                return;
            }
        }
    }

    /** Closes the welcome window and keeps the version, so it isn't shown again until the mod is updated. */
    private void closeWelcome() {
        welcome = false;
        welcomeWindowClosed = true;
        File file = welcomeFile();
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            Files.write(file.toPath(), Tags.VERSION.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            WayFarMap.LOG.warn("Could not write " + file, e);
        }
    }

    /** Acts on what a click or a key did in the welcome window. */
    private void onWelcome(WelcomeWindow.Click click) {
        switch (click) {
            case CLOSE:
                closeWelcome();
                break;
            case FINISH:
                // After the language is chosen, what's new in it: on the first run too, not only after an update.
                closeWelcome();
                mc.displayGuiScreen(new GuiChangelog(this, welcomeWindow.updatedFrom()));
                break;
            case HELP:
                closeWelcome();
                mc.displayGuiScreen(new GuiHelp(this));
                break;
            case CHANGELOG:
                // Over the window, which stays open under it.
                mc.displayGuiScreen(new GuiChangelog(this, welcomeWindow.updatedFrom()));
                break;
            default:
        }
    }

    /** The welcome window over the dimmed map; the help button it points to is outlined meanwhile. */
    private void drawWelcome(int mouseX, int mouseY) {
        Theme.dimScreen(0, 0, width, height);
        if (helpButton != null && helpButton.visible) {
            // Pulsing outline around the help button the window points to.
            float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 250.0);
            int alpha = 0x60 + (int) (0x9F * pulse);
            int x0 = helpButton.xPosition - 2, y0 = helpButton.yPosition - 2;
            int color = alpha << 24 | (Theme.ACCENT & 0xFFFFFF);
            Theme.outline(x0, y0, x0 + helpButton.getWidth() + 4, y0 + 13 + 4, color);
        }
        welcomeWindow.draw(width, height, mouseX, mouseY);
    }

    // ---------------------------------------------------------------- JourneyMap copy notice

    /**
     * What was copied from JourneyMap into this world's map ({@link JourneyMapImport#takeNotice}), shown in a window
     * after the welcome window until closed; null when nothing is shown.
     */
    ImportNoticeWindow importNotice;
    /** The notice was looked for while this map was open (it is told once). */
    private boolean importChecked;

    /** After the welcome window (if it shows), the notice of what was copied from JourneyMap, once. */
    private void checkImportNotice() {
        if (!importChecked && !welcome) {
            importChecked = true;
            Object[] notice = JourneyMapImport.takeNotice(MapManager.INSTANCE.getWorldDirectory());
            if (notice != null) {
                importNotice = new ImportNoticeWindow(
                    fontRendererObj,
                    (Integer) notice[0],
                    (Integer) notice[1],
                    (String) notice[2],
                    JourneyMapImport.GROUP);
            }
        }
    }

    /** Whether the world map is on screen: open, or drawn behind one of the mod's screens opened over it. */
    public static boolean isVisible(Minecraft mc) {
        GuiScreen screen = mc.currentScreen;
        return screen instanceof GuiWorldMap
            || screen instanceof ScaledScreen && ((ScaledScreen) screen).showsBehind(GuiWorldMap.class);
    }

    @Override
    public void drawScaled(int mouseX, int mouseY, float partialTicks) {
        if (builtLayout != Config.mapButtonLayout || builtOpis != Mods.isOpisAllowed()) {
            // Picked in the welcome window over the map, or the server told the rights to Opis: its buttons move at
            // once.
            initGui();
        }
        long perf = Perf.start();
        try {
            drawWindow(mouseX, mouseY, partialTicks);
        } finally {
            Perf.end(Perf.Part.WORLD_MAP, perf);
        }
    }

    private void drawWindow(int mouseX, int mouseY, float partialTicks) {
        if (isDrawnBehind()) {
            // Behind another screen: drawn as when open (the surface view it sets then), and never dragged.
            drag.cancelDrags();
            boolean surface = MapManager.INSTANCE.isSurfaceView();
            updateSurfaceView();
            try {
                // The mouse is on the screen over it: nothing on the map is under it, and no tooltip shows.
                drawMap(NO_MOUSE, NO_MOUSE, partialTicks);
            } finally {
                MapManager.INSTANCE.setSurfaceView(surface);
            }
            return;
        }
        checkImportNotice();
        // Under the welcome window likewise: map tooltips are drawn high and would show through it.
        boolean covered = welcome || importNotice != null;
        if (covered) {
            drag.cancelDrags();
        }
        drawMap(covered ? NO_MOUSE : mouseX, covered ? NO_MOUSE : mouseY, partialTicks);
        if (welcome) {
            drawWelcome(mouseX, mouseY);
        } else if (importNotice != null) {
            importNotice.draw(width, height, mouseX, mouseY);
        }
    }

    /** A mouse position off the screen, for drawing the map with nothing on it hovered. */
    private static final int NO_MOUSE = -10000;

    private void drawMap(int mouseX, int mouseY, float partialTicks) {
        drawRect(0, 0, width, height, 0xFF0C0E11);

        MapDimension dimension = MapManager.INSTANCE.getViewMap();
        if (dimension == null || mc.thePlayer == null) {
            super.drawScaled(mouseX, mouseY, partialTicks);
            return;
        }
        // Teammates come and go while the map is open.
        boolean teammates = teamShown();
        if (teammates != teamButton.visible) {
            teamButton.visible = teammates;
            layoutCenterButtons();
        }
        if (!teamButton.visible && menus.menuKind == MapMenu.MENU_TEAM) {
            menus.menu = null;
        }
        // Layers can also be switched with their keys.
        layers.updateLayerButtons();

        camera.updateView(partialTicks);
        if (bench != null) {
            bench.beforeFrame();
        }
        MapDrawer.clearHoveredItem();
        // The dimension shown: the player's, or another one picked from the title.
        int dimensionId = viewDimension();
        boolean otherDimension = MapManager.INSTANCE.isViewingOtherDimension();
        boolean iso = isoShown();
        boolean live = iso && isoCamera.isoDrawnLive();
        // Drawn from the tiles (not live), turned off the four views or cut: the mobs' and teammates' models can't
        // be hidden behind the map there and are left out.
        boolean free = iso && (IsoCamera.isoFree() || IsoCamera.isoCut != FreeView.NO_CUT);
        double px = mc.thePlayer.prevPosX + (mc.thePlayer.posX - mc.thePlayer.prevPosX) * partialTicks;
        double py = mc.thePlayer.prevPosY + (mc.thePlayer.posY - mc.thePlayer.prevPosY) * partialTicks
            - mc.thePlayer.yOffset;
        double pz = mc.thePlayer.prevPosZ + (mc.thePlayer.posZ - mc.thePlayer.prevPosZ) * partialTicks;
        double[] playerScreen = camera.toScreen(px, py, pz);
        double playerScreenX = playerScreen[0], playerScreenY = playerScreen[1];
        boolean playerOnScreen = !otherDimension && playerScreenX >= 0
            && playerScreenY >= 0
            && playerScreenX <= width
            && playerScreenY <= height;
        // Whether the player was drawn as its 3D model (if not, as the arrow).
        boolean model = false;
        if (live) {
            // The recorded blocks drawn live: at any angle, cut, and the same at the four views.
            FreeView.INSTANCE.draw(dimensionId, IsoCamera.isoProjection(), camera.centerX, camera.centerZ, camera.scale, width, height, IsoCamera.isoCut, true);
            if (!otherDimension) {
                // The mobs in sight and the player as their 3D models, in the map's depth: hidden by the blocks in
                // front of them the same at any angle, zoom and cut.
                model = IsoEntityDrawer.draw(
                    mc,
                    camera::toScreen,
                    camera.scale,
                    IsoCamera.isoProjection(),
                    width,
                    height,
                    partialTicks,
                    true,
                    playerOnScreen && Config.isoPlayerModel && Config.playerMarkerShown,
                    FreeView.INSTANCE.hasDepth() ? FreeView.INSTANCE : null);
            }
            // What is drawn over the map (the panels, the markers) mustn't hide behind it.
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            if (bench != null) {
                bench.afterMap();
                if (bench.done()) {
                    bench = null;
                }
            }
        } else {
            layers.drawFlatLayers(dimension, dimensionId, otherDimension, mouseX, mouseY, partialTicks);
        }
        // Teammates always, also in another dimension being looked at.
        if (!chunkloadShown()) {
            // In 3D the teammates the client has nearby are drawn as their model with the mobs, not as a head.
            MapDrawer.drawTeammates(
                mc,
                dimensionId,
                camera::toScreen,
                camera.scale,
                0,
                0,
                width,
                height,
                partialTicks,
                8f,
                true,
                iso && (live || !free) && !otherDimension && IsoEntityDrawer.drawsPlayers());
            if (!waypointsHidden) {
                drawWaypoints(mouseX, mouseY);
            }
        }

        if (iso && !otherDimension) {
            // The items lying on the ground, over the 3D map.
            MapDrawer.drawItems(mc, camera::toScreen, camera.scale, 0, 0, width, height, 8f, mouseX, mouseY);
        }
        if (playerOnScreen) {
            float yaw = mc.thePlayer.prevRotationYaw
                + (mc.thePlayer.rotationYaw - mc.thePlayer.prevRotationYaw) * partialTicks;
            // Drawn as the player itself, or else as the arrow.
            if (!model && iso) {
                // Where one block ahead of the player lands on the screen gives the arrow's direction.
                double r = Math.toRadians(yaw);
                double[] ahead = camera.toScreen(px - Math.sin(r), py, pz + Math.cos(r));
                yaw = (float) Math.toDegrees(Math.atan2(-(ahead[0] - playerScreenX), ahead[1] - playerScreenY));
            }
            if (!model) {
                MapDrawer.drawPlayerArrow(playerScreenX, playerScreenY, yaw, 5f);
            }
        }
        drawOverlay(mouseX, mouseY, partialTicks, dimension, dimensionId, otherDimension, iso);
    }

    /** Header, footer, menus and tooltips over the map. */
    private void drawOverlay(int mouseX, int mouseY, float partialTicks, MapDimension dimension, int dimensionId,
        boolean otherDimension, boolean iso) {
        boolean prospecting = Mods.isVisualProspectingLoaded();
        // Header and footer.
        Theme.fill(0, 0, width, HEADER_HEIGHT, Theme.PANEL);
        Theme.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, Theme.BORDER);
        drawTitle(mouseX, mouseY, dimensionId, otherDimension);
        if (classic()) {
            // The zoom, left of the close button.
            String zoomText = camera.zoomText();
            Theme.text(
                fontRendererObj,
                zoomText,
                width - 30 - fontRendererObj.getStringWidth(zoomText),
                8,
                Theme.TEXT_MUTED);
        }

        Theme.fill(0, height - FOOTER_HEIGHT, width, height, Theme.PANEL);
        Theme.fill(0, height - FOOTER_HEIGHT, width, height - FOOTER_HEIGHT + 1, Theme.BORDER);
        int[] hovered = camera.blockAt(mouseX, mouseY);
        int hoverX = hovered[0], hoverZ = hovered[2];
        // The bar's parts, left to right: an icon and a text each, set apart by thin lines.
        List<FooterPart> parts = new ArrayList<>();
        Waypoint hoveredWaypoint = waypointAt(mouseX, mouseY);
        if (hoveredWaypoint != null) {
            String where = hoveredWaypoint.x + ", " + hoveredWaypoint.y + ", " + hoveredWaypoint.z;
            String name = hoveredWaypoint.name + "  " + where + WaypointRenderer.ageSuffix(hoveredWaypoint);
            parts.add(new FooterPart(Icons.SMALL_FLAG, name, Theme.TEXT));
            if (hoveredWaypoint.isForeign()) {
                String whose = Lang.format("wayfarmap.gui.shared_by", hoveredWaypoint.ownerName);
                parts.add(new FooterPart(Icons.SMALL_PERSON, whose, Theme.ACCENT));
            } else if (hoveredWaypoint.isShared()) {
                parts.add(new FooterPart(Icons.SMALL_PERSON, Lang.format("wayfarmap.gui.shared"), Theme.ACCENT));
            }
            if (hoveredWaypoint.copyOf != null && !hoveredWaypoint.isForeign()) {
                parts.add(new FooterPart(Icons.SMALL_COPY, GuiWaypointList.copyLabel(hoveredWaypoint), 0xFFF2C14E));
            }
            parts.add(new FooterPart(null, Lang.format("wayfarmap.gui.waypoint_hint"), Theme.TEXT_MUTED));
        } else {
            String cursorText = hovered[1] >= 0 ? "X: " + hoverX + "  Y: " + hovered[1] + "  Z: " + hoverZ
                : "X: " + hoverX + "  Z: " + hoverZ;
            // Not explored there: the coordinates are dimmed, with a question mark.
            boolean unknown = iso ? hovered[1] < 0 : !isExplored(dimension, hoverX, hoverZ);
            if (unknown) {
                cursorText += "  ?";
            }
            parts.add(new FooterPart(Icons.SMALL_CURSOR, cursorText, unknown ? Theme.TEXT_MUTED : Theme.TEXT));
        }
        // Biome view shows biomes of whole columns, so there is no cave layer to pick.
        int caveLayer = layers.columnViewShown() ? -1 : MapManager.INSTANCE.getViewCaveLayer();
        if (caveLayer >= 0 && hoveredWaypoint == null) {
            String layer = Lang.format("wayfarmap.gui.cave_layer", caveLayer * 16, caveLayer * 16 + 15);
            parts.add(new FooterPart(Icons.SMALL_CAVE, layer, Theme.TEXT));
        }
        // The 2D map, with or without plants: the biome under the cursor next to its coordinates. The biome view
        // shows it next to the cursor instead.
        int mode = currentMode();
        if ((mode == MODE_FLAT || mode == MODE_BARE) && hoveredWaypoint == null) {
            BiomeGenBase biome = MapManager.INSTANCE.getViewBiome(hoverX, hoverZ);
            if (biome != null) {
                parts.add(new FooterPart(Icons.SMALL_TREE, biome.biomeName, Theme.TEXT));
            }
        }
        if (chunkloadShown()) {
            // The keys are listed in the toolbar at the top; here only how many chunks wait.
            int queued = ChunkLoadView.pendingCount(dimensionId);
            if (queued > 0) {
                String text = Lang.format("wayfarmap.gui.chunkload_queued", queued);
                parts.add(new FooterPart(Icons.SMALL_QUEUE, text, Theme.ACCENT));
            }
        }
        String exportStatus = MapExport.statusText();
        exportButton.active = exportStatus != null;
        // An area being loaded with /wf chunkload: how far it got, and the time left.
        String loadStatus = ChunkLoadMissing.statusText();
        if (loadStatus == null) {
            loadStatus = ChunkLoadClient.INSTANCE.statusText();
        }
        // On the right, by the help button: what is going on, or a note on the view.
        String right = null;
        int rightColor = Theme.TEXT_MUTED;
        if (exportStatus != null) {
            right = exportStatus;
            rightColor = Theme.ACCENT;
        } else if (loadStatus != null && !chunkloadShown()) {
            // The area loading view has its own progress bar.
            right = loadStatus;
            rightColor = Theme.ACCENT;
        } else if (waypointsHidden) {
            right = Lang.format("wayfarmap.gui.waypoints_hidden");
        } else if (iso && IsoCamera.isoCut != FreeView.NO_CUT) {
            right = Lang.format("wayfarmap.gui.iso_cut_hint", IsoCamera.isoCut);
            rightColor = Theme.ACCENT;
        } else if (iso && IsoCamera.isoFree()) {
            right = Lang.format(
                FreeView.INSTANCE.building() ? "wayfarmap.gui.iso_free_building" : "wayfarmap.gui.iso_free_hint");
        } else if (iso) {
            right = Lang.format("wayfarmap.gui.iso_hint");
        } else if (MapLayers.claimsShown() && !chunkloadShown()) {
            right = ClaimsLayer.countsText();
        } else if (Config.showClaims && Mods.isClaimsAvailable() && otherDimension) {
            // ServerUtilities takes the dimension of every claim change from the player, so claims can only be
            // shown and changed in the dimension the player is in.
            right = Lang.format("wayfarmap.claims.other_dimension");
            rightColor = Theme.DANGER;
        }
        if (MapLayers.opisShown() && !iso && !chunkloadShown() && exportStatus == null && loadStatus == null) {
            OpisLayer.Status opis = OpisLayer.status(dimensionId, Config.showOpisTimes, Config.showOpisLoaded);
            boolean alone = right == null || right.isEmpty();
            right = alone ? opis.text : right + "  ·  " + opis.text;
            rightColor = alone ? opis.color : rightColor;
        }
        int rightEdge = helpButton.visible ? helpButton.xPosition - 8
            : aboutButton.visible ? aboutButton.xPosition - 8 : width - 6;
        if (!classic()) {
            // The zoom, by the buttons in the lower right corner (in the classic layout: in the header).
            String zoomText = camera.zoomText();
            rightEdge -= fontRendererObj.getStringWidth(zoomText);
            Theme.text(fontRendererObj, zoomText, rightEdge, height - 10, Theme.TEXT_MUTED);
            rightEdge -= 12;
        }
        int rightX = rightEdge;
        if (right != null && !right.isEmpty()) {
            // Never more than half the footer, so the left text keeps room too.
            right = Theme.ellipsize(fontRendererObj, right, width / 2);
            rightX = rightEdge - fontRendererObj.getStringWidth(right);
            Theme.text(fontRendererObj, right, rightX, height - 10, rightColor);
        }
        // The parts on the left take the room left, the last one cut short rather than running into the right text.
        drawFooterParts(parts, Math.max(26, rightX - 12));
        if (iso) {
            IsoCompass.draw(fontRendererObj, IsoCamera.isoProjection(), COMPASS_Y);
        }

        GL11.glColor4f(1f, 1f, 1f, 1f);
        super.drawScaled(mouseX, mouseY, partialTicks);

        if (chunkloadShown()) {
            area.drawLoadBar(mouseX, mouseY);
        }
        if (caveLayer >= 0) {
            drawCaveSlider(mouseX, mouseY);
        }
        if (iso) {
            isoCamera.drawCameraPanel(mouseX, mouseY);
            isoCamera.drawQualitySlider(mouseX, mouseY);
            if (!Config.record3d) {
                // Nothing new comes onto the 3D map: chunks without copied blocks stay empty.
                String warning = Lang.format("wayfarmap.gui.iso_not_recording");
                int w = fontRendererObj.getStringWidth(warning);
                int x = (width - w) / 2, y = height - FOOTER_HEIGHT - 16;
                Theme.label(x - 4, y - 3, x + w + 4, y + 11);
                Theme.text(fontRendererObj, warning, x, y, Theme.DANGER);
            }
        }
        if (layers.searchAvailable()) {
            searchField.drawTextBox();
        }
        IconButton hoveredIcon = null;
        for (Object o : buttonList) {
            if (o instanceof IconButton && ((IconButton) o).isMouseOver(mouseX, mouseY)) {
                hoveredIcon = (IconButton) o;
            }
        }
        if (menus.dimensionList != null) {
            menus.drawDimensionList(mouseX, mouseY);
        } else if (menus.menu != null) {
            menus.drawMenu(mouseX, mouseY);
        } else if (hoveredIcon != null && !hoveredIcon.tooltip.isEmpty()) {
            drawHoveringText(Collections.singletonList(hoveredIcon.tooltip), mouseX, mouseY, fontRendererObj);
        } else if ((!iso || MapDrawer.hoveredItemTooltip() != null && !IsoCompass.contains(mouseX, mouseY, COMPASS_Y))
            && !chunkloadShown()
            && mouseY > HEADER_HEIGHT
            && mouseY < height - FOOTER_HEIGHT
            && drag.claimButton < 0) {
                // Items of the item radar are drawn over the layers (also in 3D), so their tooltip comes first; then
                // power failures, drawn on top of the rest.
                List<String> tooltip = MapDrawer.hoveredItemTooltip();
                if (tooltip == null && MapLayers.powerfailsShown()) {
                    tooltip = Mods.get(Mods.Addon.POWERFAILS, () -> PowerfailLayer.getHoveredTooltip());
                }
                if (tooltip == null && MapLayers.nodesShown()) {
                    tooltip = Mods.get(Mods.Addon.THAUMCRAFT_NODES, () -> ThaumcraftNodes.getHoveredTooltip());
                }
                // Marks of every coverage layer first: a circle of one layer must not hide a mark of another.
                for (boolean area : new boolean[] { false, true }) {
                    if (tooltip == null && MapLayers.wirelessShown()) {
                        tooltip = Mods.get(Mods.Addon.AE2_WIRELESS, () -> WirelessLayer.getHoveredTooltip(area));
                    }
                    if (tooltip == null && MapLayers.chargersShown()) {
                        tooltip = Mods.get(Mods.Addon.CHARGERS, () -> ChargersLayer.getHoveredTooltip(area));
                    }
                    if (tooltip == null && MapLayers.dronesShown()) {
                        tooltip = Mods.get(Mods.Addon.DRONES, () -> DronesLayer.getHoveredTooltip(area));
                    }
                    if (tooltip == null && MapLayers.guardsShown()) {
                        tooltip = Mods.get(Mods.Addon.GUARDS, () -> GuardsLayer.getHoveredTooltip(area));
                    }
                    if (tooltip == null && MapLayers.flightShown()) {
                        tooltip = Mods.get(Mods.Addon.FLIGHT, () -> FlightLayer.getHoveredTooltip(area));
                    }
                }
                if (tooltip == null && prospecting && Config.showOreVeins) {
                    tooltip = Mods.get(Mods.Addon.VISUAL_PROSPECTING, () -> ProspectingLayer.getHoveredTooltip());
                }
                if (tooltip == null && MapLayers.pollutionShown()) {
                    tooltip = Mods.get(Mods.Addon.POLLUTION, () -> PollutionLayer.tooltip(dimensionId, hoverX >> 4, hoverZ >> 4));
                }
                List<String> opis = tooltip != null || !MapLayers.opisShown() ? null
                    : Mods.get(Mods.Addon.OPIS, () -> OpisLayer.tooltip(dimensionId, hoverX >> 4, hoverZ >> 4, Config.showOpisTimes, Config.showOpisLoaded));
                if (opis != null) {
                    tooltip = opis;
                }
                if ((tooltip == null || opis != null) && MapLayers.claimsShown()) {
                    List<String> claim = Mods.get(Mods.Addon.CLAIMS, () -> ClaimsLayer.tooltip(hoverX >> 4, hoverZ >> 4, dimensionId));
                    if (opis != null && claim != null) {
                        // Both are about the chunk.
                        opis.addAll(claim);
                    } else if (claim != null) {
                        tooltip = claim;
                    }
                }
                if (tooltip == null && layers.biomeViewShown() && waypointAt(mouseX, mouseY) == null) {
                    // Biome view: the biome's name by the cursor, where the eye already is.
                    BiomeGenBase biome = MapManager.INSTANCE.getViewBiome(hoverX, hoverZ);
                    if (biome != null) {
                        tooltip = Collections.singletonList(biome.biomeName);
                    }
                }
                if (tooltip != null) {
                    drawHoveringText(tooltip, mouseX, mouseY, fontRendererObj);
                }
            }
    }

    /** A part of the bar at the bottom of the map: a small icon (or none) and a text. */
    private static final class FooterPart {

        final String[] icon;
        final String text;
        final int color;

        FooterPart(String[] icon, String text, int color) {
            this.icon = icon;
            this.text = text;
            this.color = color;
        }
    }

    /** The bottom bar's parts from the left, set apart by thin lines, ending before {@code right}. */
    private void drawFooterParts(List<FooterPart> parts, int right) {
        int x = 6, y = height - 10;
        for (int i = 0; i < parts.size() && x < right - 10; i++) {
            FooterPart part = parts.get(i);
            if (i > 0) {
                Theme.fill(x, height - FOOTER_HEIGHT + 4, x + 1, height - 3, Theme.BORDER);
                x += 7;
            }
            if (part.icon != null) {
                Icons.draw(part.icon, x, height - FOOTER_HEIGHT / 2 - part.icon.length / 2, Theme.TEXT_MUTED);
                x += Icons.width(part.icon) + 4;
            }
            String text = Theme.ellipsize(fontRendererObj, part.text, Math.max(0, right - x));
            Theme.text(fontRendererObj, text, x, y, part.color);
            x += fontRendererObj.getStringWidth(text) + 7;
        }
    }

    // ---------------------------------------------------------------- cave layer slider

    int sliderX() {
        return width - SLIDER_WIDTH - 6;
    }

    private int sliderAutoTop() {
        return HEADER_HEIGHT + 6;
    }

    private int sliderTop() {
        return sliderAutoTop() + 18;
    }

    private int sliderBottom() {
        return height - FOOTER_HEIGHT - 8;
    }

    /** Layer (0-15) at the height of the mouse on the slider track; the top is the highest layer. */
    private int sliderLayerAt(int mouseY) {
        double t = (mouseY - sliderTop()) / (double) Math.max(1, sliderBottom() - sliderTop());
        return 15 - Math.max(0, Math.min(15, (int) Math.floor(t * 16)));
    }

    private boolean onCaveSlider(int mouseX, int mouseY) {
        return MapManager.INSTANCE.getViewCaveLayer() >= 0 && !layers.columnViewShown()
            && Theme
                .inside(mouseX, mouseY, sliderX() - 4, sliderAutoTop(), sliderX() + SLIDER_WIDTH + 4, sliderBottom());
    }

    private void drawCaveSlider(int mouseX, int mouseY) {
        if (draggingCaveSlider) {
            if (Mouse.isButtonDown(0)) {
                MapManager.INSTANCE.setCaveLayerOverride(sliderLayerAt(mouseY));
            } else {
                draggingCaveSlider = false;
            }
        }
        int x = sliderX();
        int top = sliderTop(), bottom = sliderBottom();
        int override = MapManager.INSTANCE.getCaveLayerOverride();
        int layer = MapManager.INSTANCE.getViewCaveLayer();

        // "Auto" follows the player's height.
        int autoTop = sliderAutoTop();
        boolean autoHovered = Theme.inside(mouseX, mouseY, x - 4, autoTop, x + SLIDER_WIDTH + 4, autoTop + 14);
        Theme.fill(x - 4, autoTop, x + SLIDER_WIDTH + 4, autoTop + 14, override < 0 ? Theme.ACCENT_DIM : Theme.CONTROL);
        Theme.outline(x - 4, autoTop, x + SLIDER_WIDTH + 4, autoTop + 14, autoHovered ? Theme.ACCENT : Theme.BORDER);
        Theme.centered(fontRendererObj, "A", x + SLIDER_WIDTH / 2, autoTop + 3, Theme.TEXT);

        Theme.fill(x - 1, top - 1, x + SLIDER_WIDTH + 1, bottom + 1, Theme.BORDER);
        Theme.fill(x, top, x + SLIDER_WIDTH, bottom, Theme.PANEL);
        double step = (bottom - top) / 16.0;
        for (int i = 1; i < 16; i++) {
            int y = top + (int) Math.round(i * step);
            Theme.fill(x + 2, y, x + SLIDER_WIDTH - 2, y + 1, Theme.CONTROL_HOVER);
        }
        int knobTop = top + (int) Math.round((15 - layer) * step);
        int knobBottom = top + (int) Math.round((16 - layer) * step);
        Theme.fill(x, knobTop, x + SLIDER_WIDTH, knobBottom, override >= 0 ? Theme.ACCENT : Theme.TEXT_MUTED);

        boolean hovered = onCaveSlider(mouseX, mouseY) || draggingCaveSlider;
        String label = "Y " + layer * 16 + "-" + (layer * 16 + 15);
        int labelWidth = fontRendererObj.getStringWidth(label);
        int labelY = (knobTop + knobBottom) / 2 - 4;
        Theme.label(x - labelWidth - 10, labelY - 2, x - 4, labelY + 10);
        Theme.text(fontRendererObj, label, x - labelWidth - 7, labelY, hovered ? Theme.TEXT : Theme.TEXT_MUTED);
    }

    // ---------------------------------------------------------------- dimension picker

    /** "[id] Name ▼" on the left of the header; it opens the list of saved dimensions. */
    private void drawTitle(int mouseX, int mouseY, int dimensionId, boolean otherDimension) {
        String title = "[" + dimensionId + "] " + MapManager.INSTANCE.getViewedDimensionName() + " \u25BE";
        int titleWidth = fontRendererObj.getStringWidth(title);
        boolean classic = classic();
        // Modern: on the left; classic: in the middle, between the buttons on the left and those on the right.
        int x0 = classic ? width / 2 - titleWidth / 2 : 10;
        boolean noRoom = classic ? x0 <= headerLeftEnd() + 8 || x0 + titleWidth >= headerCenterStart - 8
            : x0 + titleWidth >= headerCenterStart - 8;
        if (noRoom) {
            // No room for the name: the id alone still opens the list.
            title = "[" + dimensionId + "] \u25BE";
            titleWidth = fontRendererObj.getStringWidth(title);
            if (classic) {
                x0 = width / 2 - titleWidth / 2;
            }
        }
        menus.titleX0 = x0;
        menus.titleX1 = menus.titleX0 + titleWidth;
        boolean hovered = menus.dimensionList != null || Theme.inside(mouseX, mouseY, menus.titleX0 - 4, 4, menus.titleX1 + 4, 20);
        if (hovered) {
            Theme.fill(menus.titleX0 - 4, 4, menus.titleX1 + 4, 20, Theme.CONTROL_HOVER);
        }
        // Accent while looking at another dimension than the player's.
        int color = otherDimension ? Theme.ACCENT : hovered ? Theme.TEXT : Theme.TEXT_MUTED;
        Theme.text(fontRendererObj, title, menus.titleX0, 8, color);
    }

    /** Marker size in GUI pixels: markers shrink when zooming out so nearby waypoints don't pile up. */
    private float markerSize() {
        return (float) Math.max(MIN_MARKER_SIZE, Math.min(MARKER_SIZE, MARKER_SIZE * Math.pow(camera.scale, 0.4)));
    }

    /** Waypoint under the mouse last frame, and how far its hover effect has grown (0 to 1). */
    private Waypoint hoverEffectWaypoint;
    private float hoverEffect;
    private long hoverEffectNanos;
    /** How much bigger a hovered waypoint is drawn. */
    private static final float HOVER_GROWTH = 0.3f;
    /** Time for the hover effect to grow in, in seconds. */
    private static final float HOVER_SECONDS = 0.12f;
    /** Time of one pulse of the frame around a hovered waypoint, in milliseconds. */
    private static final long HOVER_PULSE_MS = 1200;

    /** Grows the hover effect while the same waypoint stays under the mouse; starts over on another one. */
    private float updateHoverEffect(Waypoint hovered) {
        long now = System.nanoTime();
        float seconds = hoverEffectNanos == 0 ? 0f : Math.min(0.1f, (now - hoverEffectNanos) / 1.0e9f);
        hoverEffectNanos = now;
        if (hovered != hoverEffectWaypoint) {
            hoverEffectWaypoint = hovered;
            hoverEffect = 0f;
        } else if (hovered != null) {
            hoverEffect = Math.min(1f, hoverEffect + seconds / HOVER_SECONDS);
        }
        // Eased, so it pops out and settles.
        float t = hoverEffect;
        return 1f - (1f - t) * (1f - t);
    }

    /**
     * Frame around the hovered waypoint, in its color, pulsing gently: shows it can be clicked (right click: its
     * menu). Drawn under the marker.
     */
    private static void drawHoverFrame(Waypoint waypoint, double sx, double sy, float size, float effect) {
        long cx = Math.round(sx), cy = Math.round(sy);
        GL11.glPushMatrix();
        GL11.glTranslated(sx - cx, sy - cy, 0);
        double pulse = 0.5 + 0.5 * Math.sin(System.currentTimeMillis() % HOVER_PULSE_MS * 2 * Math.PI / HOVER_PULSE_MS);
        int rgb = waypoint.outlineColor != null ? waypoint.outlineColor & 0xFFFFFF : Theme.ACCENT & 0xFFFFFF;
        int half = Math.round(size / 2f) + 3 + Math.round(effect * (float) pulse);
        int x0 = (int) cx - half, y0 = (int) cy - half, x1 = (int) cx + half, y1 = (int) cy + half;
        // A soft glow inside, a bright frame, and a dark line around it so it shows on any ground.
        int glow = (int) (effect * (40 + 40 * pulse));
        Theme.fill(x0, y0, x1, y1, glow << 24 | rgb);
        Theme.outline(x0 - 1, y0 - 1, x1 + 1, y1 + 1, (int) (effect * 160) << 24);
        Theme.outline(x0, y0, x1, y1, (int) (effect * (170 + 85 * pulse)) << 24 | rgb);
        GL11.glPopMatrix();
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    private void drawWaypoints(int mouseX, int mouseY) {
        float size = markerSize();
        Waypoint hovered = waypointAt(mouseX, mouseY);
        float effect = updateHoverEffect(hovered);
        List<Waypoint> onScreen = new ArrayList<>();
        for (Waypoint waypoint : WaypointManager.INSTANCE.getMapWaypoints(viewDimension())) {
            double[] at = waypointScreen(waypoint);
            double wx = at[0], wy = at[1];
            if (wx > -size && wy > -size && wx < width + size && wy < height + size && waypoint != hovered) {
                onScreen.add(waypoint);
            }
        }
        if (hovered != null) {
            // Drawn last so it is on top, and its label always wins.
            onScreen.add(hovered);
        }

        for (Waypoint waypoint : onScreen) {
            if (waypoint == hovered) {
                // Hovered: a pulsing frame, and the marker a little bigger.
                float hoveredSize = size * (1f + HOVER_GROWTH * effect);
                drawHoverFrame(waypoint, screenX(waypoint), screenY(waypoint), hoveredSize, effect);
                WaypointRenderer.drawMapMarker(waypoint, screenX(waypoint), screenY(waypoint), hoveredSize, false);
            } else {
                WaypointRenderer.drawMapMarker(waypoint, screenX(waypoint), screenY(waypoint), size, false);
            }
        }

        // Labels shrink with the markers when zooming out and stop growing at normal size when zooming in.
        float textScale = size / MARKER_SIZE;
        // Labels: skip any that would overlap a label already placed, starting with the hovered one.
        List<Waypoint> labelled = new ArrayList<>();
        List<int[]> rects = new ArrayList<>();
        for (int i = onScreen.size() - 1; i >= 0; i--) {
            Waypoint waypoint = onScreen.get(i);
            // The hovered one's label moves down out of the way of its bigger marker and frame.
            float labelSize = waypoint == hovered ? size * (1f + HOVER_GROWTH * effect) + 8 * effect : size;
            int[] rect = WaypointRenderer
                .getLabelRect(waypoint, screenX(waypoint), screenY(waypoint), labelSize, textScale);
            if (rect == null || (waypoint != hovered && overlapsAny(rect, rects))) {
                continue;
            }
            if (waypoint != hovered && Config.waypointMapLabels == Config.LABELS_HOVER) {
                // Names only under the mouse.
                continue;
            }
            labelled.add(waypoint);
            rects.add(rect);
        }
        for (int i = labelled.size() - 1; i >= 0; i--) {
            // Moved by the same sub-pixel remainder as its marker, so the two glide together.
            Waypoint waypoint = labelled.get(i);
            double sx = screenX(waypoint), sy = screenY(waypoint);
            GL11.glPushMatrix();
            GL11.glTranslated(sx - Math.round(sx), sy - Math.round(sy), 0);
            WaypointRenderer.drawMapLabel(waypoint, rects.get(i), textScale);
            GL11.glPopMatrix();
        }
    }

    private static boolean overlapsAny(int[] rect, List<int[]> others) {
        for (int[] other : others) {
            if (rect[0] < other[2] && other[0] < rect[2] && rect[1] < other[3] && other[1] < rect[3]) {
                return true;
            }
        }
        return false;
    }

    /** Screen position of the waypoint's marker; in 3D at its height. */
    private double[] waypointScreen(Waypoint waypoint) {
        return camera.toScreen(waypoint.x + 0.5, waypoint.y, waypoint.z + 0.5);
    }

    private double screenX(Waypoint waypoint) {
        return waypointScreen(waypoint)[0];
    }

    private double screenY(Waypoint waypoint) {
        return waypointScreen(waypoint)[1];
    }

    Waypoint waypointAt(int mouseX, int mouseY) {
        if (chunkloadShown() || waypointsHidden) {
            // The chunk loading view shows no waypoints, nor the map with them hidden by H.
            return null;
        }
        Waypoint best = null;
        double bestDistance = markerSize() / 2 + 2;
        for (Waypoint waypoint : WaypointManager.INSTANCE.getMapWaypoints(viewDimension())) {
            double[] at = waypointScreen(waypoint);
            double wx = at[0], wy = at[1];
            double distance = Math.max(Math.abs(wx - mouseX), Math.abs(wy - mouseY));
            if (distance <= bestDistance) {
                best = waypoint;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** Id of the dimension the map shows: the player's, or another one picked from the title. */
    static int viewDimension() {
        return MapManager.INSTANCE.getViewedDimensionId();
    }

    /** Height for a new waypoint: the ground if known, in another dimension from its saved map. */
    int waypointY(int x, int z) {
        if (!MapManager.INSTANCE.isViewingOtherDimension()) {
            return surfaceY(x, z);
        }
        int y = MapManager.INSTANCE.getViewSurfaceHeight(x, z);
        return y > 0 ? y : 64;
    }

    /** Height of the ground at the column if its chunk is loaded, otherwise the player's height. */
    private int surfaceY(int x, int z) {
        int playerY = MathHelper.floor_double(mc.thePlayer.boundingBox.minY);
        if (mc.theWorld.provider.hasNoSky || mc.theWorld.getChunkFromBlockCoords(x, z)
            .isEmpty()) {
            return playerY;
        }
        int y = mc.theWorld.getHeightValue(x, z);
        return y > 0 ? y : playerY;
    }

    private static boolean isExplored(MapDimension dimension, int x, int z) {
        return (dimension.peekPixel(x, z) >>> 24) != 0;
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0 && welcome) {
            welcomeWindow.scroll(wheel);
            return;
        }
        if (importNotice != null) {
            return;
        }
        if (wheel == 0) {
            return;
        }
        if (menus.dimensionList != null) {
            int max = menus.dimensionList.size() - menus.dimensionRows();
            menus.dimensionOffset = Math.max(0, Math.min(max, menus.dimensionOffset - Integer.signum(wheel)));
            return;
        }
        if (isoShown() && IsoCamera.isoCut != FreeView.NO_CUT && isShiftKeyDown()) {
            // Shift and the wheel: the cut one block at a time.
            isoCamera.moveCut(wheel > 0 ? 1 : -1);
            return;
        }
        camera.zoomBy(
            wheel > 0 ? 1 : -1,
            Mouse.getEventX() * (double) width / mc.displayWidth,
            height - Mouse.getEventY() * (double) height / mc.displayHeight);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        if (welcome) {
            // Only its buttons close it; the map waits.
            if (button == 0) {
                onWelcome(welcomeWindow.click(mouseX, mouseY));
            }
            return;
        }
        if (importNotice != null) {
            if (button == 0 && importNotice.click(width, height, mouseX, mouseY)) {
                importNotice = null;
            }
            return;
        }
        if (menus.clickDimensionList(mouseX, mouseY)) {
            return;
        }
        if (button != 0 && menus.menu != null && menus.menuKind == MapMenu.MENU_CONFIRM) {
            menus.menu = null;
            return;
        }
        if (menus.clickMenu(mouseX, mouseY)) {
            return;
        }
        if (button == 0 && menus.titleX1 > menus.titleX0 && Theme.inside(mouseX, mouseY, menus.titleX0 - 4, 4, menus.titleX1 + 4, 20)) {
            menus.openDimensionList();
            return;
        }
        if (layers.searchAvailable()) {
            searchField.mouseClicked(mouseX, mouseY, button);
            if (searchField.isMouseOver(mouseX, mouseY)) {
                return;
            }
        }
        super.mouseClicked(mouseX, mouseY, button);
        if (mouseY < HEADER_HEIGHT || mouseY >= height - FOOTER_HEIGHT || mc.currentScreen != this) {
            return;
        }
        for (MapLayers.LayerButton layer : layers.layerButtons) {
            if (layer.button.visible && layer.button.isMouseOver(mouseX, mouseY)) {
                // The bar of mod layers on the map: its switches, not the map under them.
                return;
            }
        }
        if (chunkloadShown() && button == 0 && area.overLoadHintToggle(mouseX, mouseY)) {
            Config.setChunkloadHints(!Config.chunkloadHints);
            return;
        }
        if (chunkloadShown() && button == 0 && area.loadBarSegment(mouseX, mouseY) >= 0) {
            area.clickLoadBar(area.loadBarSegment(mouseX, mouseY), mouseX, mouseY);
            return;
        }
        if (chunkloadShown() && area.overLoadPanel(mouseX, mouseY)) {
            return;
        }
        if (chunkloadShown() && (button == 0 || button == 1) && drag.startPick(mouseX, mouseY, button)) {
            return;
        }
        if (!isoShown() && !chunkloadShown()
            && MapLayers.claimsShown()
            && (button == 0 || button == 1)
            && drag.startClaimPaint(mouseX, mouseY, button)) {
            return;
        }
        if (isoShown() && IsoCompass.contains(mouseX, mouseY, COMPASS_Y)) {
            if (button == 0) {
                isoCamera.glideNorth();
            }
            return;
        }
        if (button == 0 && isoShown() && isoCamera.clickCameraPanel(mouseX, mouseY)) {
            return;
        }
        if (button == 0 && isoShown() && isoCamera.qualityAt(mouseX, mouseY) >= 0) {
            Config.setIsoQuality(isoCamera.qualityAt(mouseX, mouseY));
            return;
        }
        if (button == 0 && isoShown() && isoCamera.onRecordSwitch(mouseX, mouseY)) {
            Config.toggleRecord3d();
            return;
        }
        if (button == 0 && onCaveSlider(mouseX, mouseY)) {
            if (mouseY < sliderTop()) {
                MapManager.INSTANCE.setCaveLayerOverride(-1);
            } else {
                draggingCaveSlider = true;
                MapManager.INSTANCE.setCaveLayerOverride(sliderLayerAt(mouseY));
            }
            return;
        }
        if (button == 1) {
            // Right click on a waypoint: its menu (share, teleport, edit, remove, disable); elsewhere the map's menu.
            Waypoint hovered = waypointAt(mouseX, mouseY);
            if (hovered != null) {
                menus.openWaypointMenu(hovered, mouseX, mouseY);
            } else {
                menus.openMenu(mouseX, mouseY);
            }
            return;
        }
        if (button == 0 && doubleClicked(mouseX, mouseY)) {
            // Double click: on a waypoint its editor, on an ore vein tracking it (or no longer), elsewhere a new
            // waypoint at the block under the mouse.
            camera.dragging = false;
            Waypoint hovered = waypointAt(mouseX, mouseY);
            Object vein = hovered == null && !isoShown()
                && !chunkloadShown()
                && Mods.isVisualProspectingLoaded()
                && Config.showOreVeins ? ProspectingLayer.getHoveredVein() : null;
            if (vein != null) {
                ProspectingLayer.toggleTracked(vein);
            } else if (hovered == null) {
                menus.newWaypointAtMouse(mouseX, mouseY);
            } else if (!hovered.isForeign()) {
                mc.displayGuiScreen(GuiEditWaypoint.edit(this, hovered));
            }
            return;
        }
        if (button == 0) {
            camera.dragging = true;
            // Grabbing the map stops a glide where it is, and following the player until centered on them again.
            camera.flightStart = 0;
            camera.followPaused = Config.mapFollowPlayer;
            camera.lastRawMouseX = Mouse.getX();
            camera.lastRawMouseY = Mouse.getY();
        }
    }

    /** The last left click on the map: when, and where. */
    private long lastClickAt;
    private int lastClickX, lastClickY;
    /** Two clicks this close in time and place are a double click. */
    private static final long DOUBLE_CLICK_MS = 300;
    private static final int DOUBLE_CLICK_DISTANCE = 3;

    /** Whether this left click is the second of a double click (and if so, the next one starts anew). */
    private boolean doubleClicked(int mouseX, int mouseY) {
        long now = System.currentTimeMillis();
        boolean twice = now - lastClickAt <= DOUBLE_CLICK_MS && Math.abs(mouseX - lastClickX) <= DOUBLE_CLICK_DISTANCE
            && Math.abs(mouseY - lastClickY) <= DOUBLE_CLICK_DISTANCE;
        lastClickAt = twice ? 0 : now;
        lastClickX = mouseX;
        lastClickY = mouseY;
        return twice;
    }

    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int button) {
        super.mouseMovedOrUp(mouseX, mouseY, button);
        if (button == 0) {
            camera.dragging = false;
        }
        if (button == drag.claimButton) {
            drag.finishClaimPaint();
        }
        if (button == drag.pickButton) {
            drag.finishPick();
        }
    }

    /**
     * The 3D view and the chunk and region loading views always show the surface, as with the cave mode off: the
     * cave mode is for the flat map only.
     */
    private static void updateSurfaceView() {
        MapManager.INSTANCE.setSurfaceView(Config.isometric || chunkloadView);
    }

    /** The area loading view: the flat map of the player's own dimension. */
    boolean chunkloadShown() {
        if (chunkloadView && !ChunkLoadView.isAllowed()) {
            // No longer allowed (or another server): back to the flat map.
            chunkloadView = false;
            updateSurfaceView();
        }
        // The surface even in caves (MapManager's surface view): only another dimension or 3D leave it out.
        return chunkloadView && !isoShown() && !MapManager.INSTANCE.isViewingOtherDimension();
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (welcome) {
            onWelcome(welcomeWindow.key(keyCode));
            return;
        }
        if (importNotice != null) {
            if (keyCode == Keyboard.KEY_ESCAPE || keyCode == Keyboard.KEY_RETURN
                || keyCode == Keyboard.KEY_NUMPADENTER) {
                importNotice = null;
            }
            return;
        }
        if (menus.dimensionList != null && keyCode == Keyboard.KEY_ESCAPE) {
            menus.dimensionList = null;
            return;
        }
        if (menus.menu != null && keyCode == Keyboard.KEY_ESCAPE) {
            menus.menu = null;
            return;
        }
        if (drag.pickButton >= 0 && keyCode == Keyboard.KEY_ESCAPE) {
            // A drag of the area loading view is let go without doing anything.
            drag.pickButton = -1;
            drag.pickMode = -1;
            drag.pickSelection.clear();
            return;
        }
        if (keyCode == Keyboard.KEY_F && isCtrlKeyDown()) {
            // Ctrl+F: into the search, its text selected, to type over it at once (only where the field shows).
            if (layers.searchAvailable()) {
                menus.menu = null;
                searchField.setFocused(true);
                searchField.setCursorPositionEnd();
                searchField.setSelectionPos(0);
            }
            return;
        }
        if (layers.searchAvailable() && searchField.isFocused()) {
            // Typing goes to the search; Esc clears it (or leaves the field when empty), Enter leaves the field.
            if (keyCode == Keyboard.KEY_ESCAPE && !searchField.getText()
                .isEmpty()) {
                searchField.setText("");
            } else if (keyCode == Keyboard.KEY_ESCAPE || keyCode == Keyboard.KEY_RETURN
                || keyCode == Keyboard.KEY_NUMPADENTER) {
                    searchField.setFocused(false);
                } else {
                    searchField.textboxKeyTyped(typedChar, keyCode);
                }
            if (!searchField.getText()
                .equals(searchText)) {
                searchText = searchField.getText();
                layers.applySearch();
            }
            return;
        }
        if ((keyCode == Keyboard.KEY_C || keyCode == Keyboard.KEY_V) && isCtrlKeyDown()) {
            int mouseX = Mouse.getX() * width / mc.displayWidth;
            int mouseY = height - Mouse.getY() * height / mc.displayHeight - 1;
            menus.menu = null;
            if (keyCode == Keyboard.KEY_C) {
                menus.copyAtMouse(mouseX, mouseY);
            } else {
                menus.pasteAtMouse(mouseX, mouseY);
            }
            return;
        }
        if (keyCode == KeyHandler.OPEN_MAP.getKeyCode()) {
            mc.displayGuiScreen(null);
            return;
        }
        // The mod's keys work on the map too: the waypoint list over it, and a new waypoint under the mouse.
        if (keyCode != Keyboard.KEY_NONE && keyCode == KeyHandler.WAYPOINT_LIST.getKeyCode()) {
            menus.menu = null;
            mc.displayGuiScreen(new GuiWaypointList(this));
            return;
        }
        if (keyCode != Keyboard.KEY_NONE && keyCode == KeyHandler.NEW_WAYPOINT.getKeyCode()) {
            menus.menu = null;
            menus.newWaypointAtMouse(
                Mouse.getX() * width / mc.displayWidth,
                height - Mouse.getY() * height / mc.displayHeight - 1);
            return;
        }
        // MacBook Delete sends KEY_BACK; Fn+Delete and a PC Delete key send KEY_DELETE.
        if ((keyCode == Keyboard.KEY_DELETE || keyCode == Keyboard.KEY_BACK) && !isoShown()
            && !chunkloadShown()
            && Mods.isVisualProspectingLoaded()
            && Config.showOreVeins) {
            // Text editing above still receives repeats; a held Del must toggle a vein only once.
            if (Keyboard.isRepeatEvent() || menus.menu != null || menus.dimensionList != null) {
                return;
            }
            int mouseX = Mouse.getX() * width / mc.displayWidth;
            int mouseY = height - Mouse.getY() * height / mc.displayHeight - 1;
            Object vein = ProspectingLayer
                .getVeinAt(viewDimension(), camera.centerX, camera.centerZ, camera.scale, width, height, mouseX, mouseY);
            if (vein != null) {
                menus.menu = null;
                ProspectingLayer.toggleDepleted(vein);
            }
            return;
        }
        boolean zoomIn = keyCode == Keyboard.KEY_EQUALS || keyCode == Keyboard.KEY_ADD
            || typedChar == '+'
            || keyCode != Keyboard.KEY_NONE && keyCode == KeyHandler.ZOOM_IN.getKeyCode();
        boolean zoomOut = keyCode == Keyboard.KEY_MINUS || keyCode == Keyboard.KEY_SUBTRACT
            || typedChar == '-'
            || keyCode != Keyboard.KEY_NONE && keyCode == KeyHandler.ZOOM_OUT.getKeyCode();
        if (zoomIn || zoomOut) {
            // + and - (and the minimap's zoom keys) zoom as the wheel does: towards the cursor, else the middle.
            double x = Mouse.getX() * (double) width / mc.displayWidth;
            double y = height - Mouse.getY() * (double) height / mc.displayHeight;
            if (x < 0 || y < 0 || x > width || y > height) {
                x = width / 2.0;
                y = height / 2.0;
            }
            camera.zoomBy(zoomIn ? 1 : -1, x, y);
            return;
        }
        if (keyCode == Keyboard.KEY_H) {
            // Hides the waypoints from this map, or shows them again.
            waypointsHidden = !waypointsHidden;
            menus.menu = null;
            return;
        }
        if (isoShown() && (keyCode == Keyboard.KEY_Q || keyCode == Keyboard.KEY_E
            || keyCode == Keyboard.KEY_W
            || keyCode == Keyboard.KEY_S)) {
            // Held, they turn the 3D camera (each frame, in updateIsoTurn): E clockwise, Q the other way, W up, S down.
            return;
        }
        if (isoShown() && keyCode == Keyboard.KEY_R) {
            // Back to the nearest of the four views the map is drawn at.
            if (IsoCamera.isoFree()) {
                isoCamera.glideToStandard();
            }
            return;
        }
        if (IsoBench.ENABLED && isoShown() && keyCode == Keyboard.KEY_F9) {
            bench = bench == null ? new IsoBench(benchCamera(), mc.mcDataDir) : null;
            return;
        }
        if (isoShown() && keyCode == Keyboard.KEY_N) {
            isoCamera.glideNorth();
            return;
        }
        if (isoShown() && isoCamera.isoDrawnLive()
            && Config.logView3d
            && keyCode >= Keyboard.KEY_1
            && keyCode <= Keyboard.KEY_5) {
            // Layers of the drawing hidden and shown, to see which one draws something wrong.
            int number = keyCode - Keyboard.KEY_1 + 1;
            int layer = 1 << (number - 1);
            boolean shown = FreeView.toggleLayer(layer);
            String[] names = { "blocks and models", "see-through", "the game's renderers", "from afar",
                "models with their own textures" };
            mc.ingameGUI.getChatGUI()
                .printChatMessage(
                    new net.minecraft.util.ChatComponentText(
                        "WayFarMap 3D layer " + number
                            + " ("
                            + names[number - 1]
                            + "): "
                            + (shown ? "shown" : "hidden")));
            return;
        }
        if (isoShown() && isoCamera.isoDrawnLive() && Config.logView3d && keyCode == Keyboard.KEY_8) {
            // The next frame checked against the recorded blocks: holes, to the log.
            FreeView.INSTANCE.askCheck();
            mc.ingameGUI.getChatGUI()
                .printChatMessage(
                    new net.minecraft.util.ChatComponentText("WayFarMap 3D: the drawing checked, see the log"));
            return;
        }
        if (isoShown() && isoCamera.isoDrawnLive()
            && Config.logView3d
            && (keyCode == Keyboard.KEY_6 || keyCode == Keyboard.KEY_7)) {
            // The kind of block drawing a wrong thing up close, found by halves: half the suspected kinds left out,
            // 6 if the wrong thing went away with them, 7 if not.
            String say = FreeView.INSTANCE.searchKinds(keyCode == Keyboard.KEY_6);
            mc.ingameGUI.getChatGUI()
                .printChatMessage(new net.minecraft.util.ChatComponentText("WayFarMap 3D: " + say));
            return;
        }
        if (isoShown() && isoCamera.isoDrawnLive() && keyCode == Keyboard.KEY_I && Config.logView3d) {
            // The block under the mouse, as the map has it and as the game does: written to the 3D view log.
            int mouseX = Mouse.getX() * width / mc.displayWidth;
            int mouseY = height - Mouse.getY() * height / mc.displayHeight - 1;
            int[] block = camera.blockAt(mouseX, mouseY);
            if (block != null && block[1] >= 0) {
                FreeView.INSTANCE.inspect(viewDimension(), block[0], block[1], block[2]);
                mc.ingameGUI.getChatGUI()
                    .printChatMessage(
                        new net.minecraft.util.ChatComponentText(
                            "WayFarMap: " + block[0] + " " + block[1] + " " + block[2] + " -> view3d log (PICK)"));
            }
            return;
        }
        if (isoShown() && keyCode == Keyboard.KEY_T) {
            isoCamera.glideTopDown();
            return;
        }
        if (isoShown() && keyCode == Keyboard.KEY_C) {
            isoCamera.toggleCut();
            return;
        }
        if (isoShown() && (keyCode == Keyboard.KEY_PRIOR || keyCode == Keyboard.KEY_NEXT)) {
            // The cut one block up or down.
            isoCamera.moveCut(keyCode == Keyboard.KEY_PRIOR ? 1 : -1);
            return;
        }
        if (keyCode == Keyboard.KEY_SPACE && mc.thePlayer != null) {
            MapManager.INSTANCE.stopViewing();
            layers.applySearch();
            // At the zoom it settles on, so the glide is measured at the scale it ends at.
            camera.zooming = false;
            camera.scale = Config.MAP_ZOOMS[MapCamera.zoomIndex];
            camera.flyTo(mc.thePlayer.posX, mc.thePlayer.boundingBox.minY, mc.thePlayer.posZ);
            camera.followPaused = false;
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void onGuiClosed() {
        drag.cancelDrags();
        super.onGuiClosed();
        FreeView.showAllLayers();
        MapManager.INSTANCE.setSurfaceView(false);
        Keyboard.enableRepeatEvents(false);
        // The map's search stays on: the minimap highlights the same biomes, veins, fluids, power failures and nodes.
        // With the search empty, veins follow NEI's search, as VisualProspecting's own map does.
        views.saveView();
        if (!ScaledScreen.isBeingCovered(this)) {
            // Only when really closed: under a screen opened over it, it is still shown.
            MapManager.INSTANCE.trimAroundPlayer(mc.thePlayer);
        }
    }

    @Override
    public void updateScreen() {
        if (searchField != null) {
            searchField.updateCursorCounter();
        }
        if (isoShown()) {
            // The live 3D view goes on filling in (or is drawn ahead), also while the frame rate is low.
            FreeView.INSTANCE.tick();
        }
        // Twice a second: free the regions scrolled away from, so a long look around doesn't fill the memory.
        if (++ticks % 10 == 0 && mc.thePlayer != null) {
            double[] box = camera.visibleWorldBox();
            MapManager.INSTANCE.trimForView(
                mc.thePlayer,
                (MathHelper.floor_double(box[0]) >> MapRegion.SHIFT) - 1,
                (MathHelper.floor_double(box[1]) >> MapRegion.SHIFT) - 1,
                (MathHelper.floor_double(box[2]) >> MapRegion.SHIFT) + 1,
                (MathHelper.floor_double(box[3]) >> MapRegion.SHIFT) + 1);
        }
    }

    /** The map fills the window: it is there at once. */
    @Override
    protected boolean slidesIn() {
        return false;
    }

    /** The map fills the window: nothing behind it would show. */
    @Override
    protected boolean showsScreenBehind() {
        return false;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
