package WayFarMap.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import WayFarMap.Config;
import WayFarMap.client.KeyHandler;
import WayFarMap.client.Lang;
import WayFarMap.client.MapDrawer;
import WayFarMap.client.PlayerTrail;
import WayFarMap.client.gui.ui.IconButton;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.client.gui.ui.Theme;
import WayFarMap.client.integration.ChargersLayer;
import WayFarMap.client.integration.ClaimsLayer;
import WayFarMap.client.integration.CoverageDrawer;
import WayFarMap.client.integration.CoverageHover;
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
import WayFarMap.client.map.BiomeHighlight;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.MapDimension;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.Topography;

/** Layer switches, search visibility and rendering of the flat overlays. */
final class MapLayers {

    private final GuiWorldMap screen;

    MapLayers(GuiWorldMap screen) {
        this.screen = screen;
    }

    // ---------------------------------------------------------------- mod layers bar

    /** A switch of the bar of mod layers on the left: its button, whether the layer is on, and turning it. */
    static final class LayerButton {

        final IconButton button;
        final BooleanSupplier shown;
        final Runnable toggle;
        final String name;
        final String binding;

        LayerButton(IconButton button, BooleanSupplier shown, Runnable toggle, String name, String binding) {
            this.button = button;
            this.shown = shown;
            this.toggle = toggle;
            this.name = name;
            this.binding = binding;
        }
    }

    /** Mod layers (ores, fluids, claims, power failures, nodes), one switch each; empty when none is installed. */
    final List<LayerButton> layerButtons = new ArrayList<>();

    /** The bar of mod layers on the left of the map, centered on its height. */
    void addLayerButtons() {
        layerButtons.clear();
        if (!Config.isMapButtonShown("addons")) {
            return;
        }
        if (Mods.isVisualProspectingLoaded()) {
            addLayer(
                Icons.ORE,
                0xFF5BD6E0,
                "wayfarmap.gui.ores",
                "ores",
                () -> Config.showOreVeins,
                Config::toggleOreVeins);
            addLayer(
                Icons.SMALL_DROP,
                0xFF3F8FE8,
                "wayfarmap.gui.fluids",
                "fluids",
                () -> Config.showUndergroundFluids,
                Config::toggleUndergroundFluids);
        }
        if (Mods.isClaimsAvailable()) {
            addLayer(Icons.CLAIM, 0xFFF2C14E, "wayfarmap.gui.claims", "claims", () -> Config.showClaims, () -> {
                Config.toggleClaims();
                if (Config.showClaims) {
                    ClaimsLayer.onShow();
                }
            });
        }
        if (Mods.isPowerfailsAvailable()) {
            addLayer(
                Icons.POWER,
                0xFFFFD23F,
                "wayfarmap.gui.powerfails",
                "powerfails",
                () -> Config.showPowerfails,
                Config::togglePowerfails);
        }
        if (Mods.isThaumcraftNodesAvailable()) {
            addLayer(
                Icons.NODE,
                0xFFC08CFF,
                "wayfarmap.gui.nodes",
                "nodes",
                () -> Config.showThaumcraftNodes,
                Config::toggleThaumcraftNodes);
        }
        if (Mods.isAe2Loaded()) {
            addLayer(
                Icons.WIRELESS,
                0xFF4FC3F7,
                "wayfarmap.gui.wireless",
                "wireless",
                () -> Config.showWireless,
                Config::toggleWireless);
        }
        if (Mods.isChargersAvailable()) {
            addLayer(
                Icons.CHARGER,
                0xFFFFB300,
                "wayfarmap.gui.chargers",
                "chargers",
                () -> Config.showChargers,
                Config::toggleChargers);
        }
        if (Mods.isDronesAvailable()) {
            addLayer(
                Icons.DRONE,
                0xFF1DE9B6,
                "wayfarmap.gui.drones",
                "drones",
                () -> Config.showDrones,
                Config::toggleDrones);
        }
        if (Mods.isGuardsAvailable()) {
            addLayer(
                Icons.REPELLATOR,
                0xFF76FF03,
                "wayfarmap.gui.guards",
                "guards",
                () -> Config.showGuards,
                Config::toggleGuards);
        }
        if (Mods.isPollutionAvailable()) {
            addLayer(
                Icons.SMOG,
                0xFFFF8F00,
                "wayfarmap.gui.pollution",
                "pollution",
                () -> Config.showPollution,
                Config::togglePollution);
        }
        if (screen.builtOpis) {
            addLayer(
                Icons.CHUNK_TIME,
                0xFFFF7043,
                "wayfarmap.gui.opis_times",
                "opis_times",
                () -> Config.showOpisTimes,
                MapLayers::toggleOpisTimes);
            addLayer(
                Icons.CHUNK_LOADED,
                0xFF66BB6A,
                "wayfarmap.gui.opis_loaded",
                "opis_loaded",
                () -> Config.showOpisLoaded,
                MapLayers::toggleOpisLoaded);
        }
        if (Mods.isFlightAvailable()) {
            addLayer(
                Icons.FLIGHT,
                0xFFE040FB,
                "wayfarmap.gui.flight",
                "flight",
                () -> Config.showFlight,
                Config::toggleFlight);
        }
        int step = 19;
        int y = (GuiWorldMap.HEADER_HEIGHT + screen.height - GuiWorldMap.FOOTER_HEIGHT) / 2 - (layerButtons.size() * step - 3) / 2;
        for (LayerButton layer : layerButtons) {
            layer.button.xPosition = 4;
            layer.button.yPosition = y;
            y += step;
            screen.addLayerButton(layer.button);
        }
    }

    private void addLayer(String[] icon, int color, String name, String binding, BooleanSupplier shown,
        Runnable toggle) {
        IconButton button = new IconButton(GuiWorldMap.ID_LAYER + layerButtons.size(), 0, 0, icon, "");
        button.iconColor = color;
        layerButtons.add(new LayerButton(button, shown, toggle, Lang.format(name), binding));
    }

    /**
     * Lights the switches of the layers shown; their tooltips name the layer and its key. Hidden in the 3D view and
     * the area loading view, which draw no mod layers.
     */
    void updateLayerButtons() {
        boolean visible = !screen.isoShown() && !screen.chunkloadShown();
        for (LayerButton layer : layerButtons) {
            layer.button.visible = visible;
            boolean on = layer.shown.getAsBoolean();
            layer.button.active = on;
            layer.button.dim = !on;
            String key = KeyHandler.keyName(layer.binding);
            layer.button.tooltip = layer.name + ": "
                + Lang.format(on ? "wayfarmap.option.map.caveMode.on" : "wayfarmap.option.map.caveMode.off")
                + (key == null ? "" : "  [" + key + "]");
        }
    }

    /** The search field shows up in biome view and with the ore vein or fluid layer (not in 3D). */
    boolean searchAvailable() {
        // Not in the area loading view: it shows no layers, and its switch is where the field would be.
        return !screen.isoShown() && !screen.chunkloadShown()
            && (biomeViewShown() || prospectingLayerShown() || powerfailsShown() || nodesShown());
    }

    static boolean nodesShown() {
        return Config.showThaumcraftNodes && Mods.isThaumcraftNodesAvailable();
    }

    static boolean dronesShown() {
        return Config.showDrones && Mods.isDronesAvailable();
    }

    static boolean guardsShown() {
        return Config.showGuards && Mods.isGuardsAvailable();
    }

    static boolean pollutionShown() {
        return Config.showPollution && Mods.isPollutionAvailable();
    }

    static boolean opisShown() {
        return (Config.showOpisTimes || Config.showOpisLoaded) && Mods.isOpisAllowed();
    }

    static void toggleOpisTimes() {
        Config.toggleOpisTimes();
        OpisLayer.onShow();
    }

    static void toggleOpisLoaded() {
        Config.toggleOpisLoaded();
        OpisLayer.onShow();
    }

    static boolean flightShown() {
        return Config.showFlight && Mods.isFlightAvailable();
    }

    static boolean chargersShown() {
        return Config.showChargers && Mods.isChargersAvailable();
    }

    static boolean wirelessShown() {
        return Config.showWireless && Mods.isAe2Loaded();
    }

    static boolean powerfailsShown() {
        return Config.showPowerfails && Mods.isPowerfailsAvailable();
    }

    boolean biomeViewShown() {
        return Config.mapDisplayMode == Config.DISPLAY_BIOMES;
    }

    /** Biomes or topography: drawn for whole columns from the surface, so without cave layers and not in 3D. */
    boolean columnViewShown() {
        return biomeViewShown() || Topography.isShown();
    }

    static boolean prospectingLayerShown() {
        return Mods.isVisualProspectingLoaded() && (Config.showOreVeins || Config.showUndergroundFluids);
    }

    /** Sends the search text to the layers that are shown; the others search for nothing. */
    void applySearch() {
        String query = searchAvailable() ? GuiWorldMap.searchText : "";
        BiomeHighlight.setQuery(biomeViewShown() ? query : "");
        if (Mods.isVisualProspectingLoaded()) {
            ProspectingLayer.setSearch(prospectingLayerShown() ? query : "");
        }
        if (Mods.isPowerfailsAvailable()) {
            PowerfailLayer.setSearch(powerfailsShown() ? query : "");
        }
        if (Mods.isThaumcraftNodesAvailable()) {
            ThaumcraftNodes.setSearch(nodesShown() ? query : "");
        }
    }

    /** The flat map and everything drawn on it (not in 3D). */
    void drawFlatLayers(MapDimension dimension, int dimensionId, boolean otherDimension, int mouseX, int mouseY,
        float partialTicks) {
        MapDrawer.drawMap(dimension, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height);
        if (screen.chunkloadShown()) {
            // Only the map and its chunks (and the grid when it is on, as on the other 2D maps): no layers or mobs.
            screen.drag.updatePick(mouseX, mouseY);
            ChunkLoadView.draw(
                MapManager.INSTANCE.getViewMap(),
                dimensionId,
                screen.camera.centerX,
                screen.camera.centerZ,
                screen.camera.scale,
                0,
                0,
                screen.width,
                screen.height,
                screen.drag.pickSelection,
                screen.drag.pickMode == MapDrag.PICK_DELETE,
                true,
                screen.drag.pickMode == MapDrag.PICK_GENERATE_CAVES,
                screen.drag.pickMode == MapDrag.PICK_SAVED,
                screen.drag.pickMode == MapDrag.PICK_CANCEL);
            if (Config.chunkGrid) {
                MapDrawer.drawChunkGrid(screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height);
            }
            return;
        }
        // Drawn with the view off too: it fades out.
        Topography.draw(dimension, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false);
        boolean prospecting = Mods.isVisualProspectingLoaded();
        // Search: gray over everything that doesn't match; matching biomes keep their color and get an outline.
        if (biomeViewShown() && BiomeHighlight.isActive()) {
            BiomeHighlight.draw(MapManager.INSTANCE.getViewBiomeMap(), screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height);
        } else if (prospecting && prospectingLayerShown() && ProspectingLayer.isSearchActive()) {
            Theme.fill(0, 0, screen.width, screen.height, 0xB0202428);
        }
        if (Config.chunkGrid) {
            MapDrawer.drawChunkGrid(screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height);
        }
        if (claimsShown()) {
            screen.drag.updateClaimPaint(mouseX, mouseY);
            Mods.draw(
                Mods.Addon.CLAIMS,
                () -> ClaimsLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, screen.drag.claimSelection, screen.drag.claimAction));
        }
        if (pollutionShown()) {
            Mods.draw(
                Mods.Addon.POLLUTION,
                () -> PollutionLayer.draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height));
        }
        if (opisShown()) {
            Mods.draw(
                Mods.Addon.OPIS,
                () -> OpisLayer.draw(
                    dimensionId,
                    Config.showOpisTimes,
                    Config.showOpisLoaded,
                    screen.camera.centerX,
                    screen.camera.centerZ,
                    screen.camera.scale,
                    0,
                    0,
                    screen.width,
                    screen.height));
        }
        if (prospecting && Config.showUndergroundFluids) {
            Mods.draw(
                Mods.Addon.VISUAL_PROSPECTING,
                () -> ProspectingLayer.drawFluids(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false));
        }
        if (prospecting && Config.showOreVeins && Mods.isVisualProspectingLoaded()) {
            Mods.draw(
                Mods.Addon.VISUAL_PROSPECTING,
                () -> ProspectingLayer
                    .drawOreVeins(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (nodesShown()) {
            Mods.draw(
                Mods.Addon.THAUMCRAFT_NODES,
                () -> ThaumcraftNodes
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (flightShown()) {
            Mods.draw(
                Mods.Addon.FLIGHT,
                () -> FlightLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (guardsShown()) {
            Mods.draw(
                Mods.Addon.GUARDS,
                () -> GuardsLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (dronesShown()) {
            Mods.draw(
                Mods.Addon.DRONES,
                () -> DronesLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (chargersShown()) {
            Mods.draw(
                Mods.Addon.CHARGERS,
                () -> ChargersLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (wirelessShown()) {
            Mods.draw(
                Mods.Addon.AE2_WIRELESS,
                () -> WirelessLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        if (powerfailsShown()) {
            Mods.draw(
                Mods.Addon.POWERFAILS,
                () -> PowerfailLayer
                    .draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, false, mouseX, mouseY));
        }
        // The coverage circle under the mouse, of the circles the layers offered.
        CoverageDrawer.flush();
        CoverageHover.endFrame();
        if (!otherDimension) {
            double px = screen.client().thePlayer.prevPosX + (screen.client().thePlayer.posX - screen.client().thePlayer.prevPosX) * partialTicks;
            double pz = screen.client().thePlayer.prevPosZ + (screen.client().thePlayer.posZ - screen.client().thePlayer.prevPosZ) * partialTicks;
            PlayerTrail.draw(dimensionId, screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, px, pz);
            // Items under the mobs.
            MapDrawer.drawItems(screen.client(), screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, 8f, mouseX, mouseY);
            MapDrawer.drawEntities(screen.client(), screen.camera.centerX, screen.camera.centerZ, screen.camera.scale, 0, 0, screen.width, screen.height, partialTicks, 8f, true);
        }
    }

    // ---------------------------------------------------------------- claims painting

    /** Claims come from the server for the player's dimension only, so other dimensions don't show them. */
    static boolean claimsShown() {
        return Config.showClaims && Mods.isClaimsAvailable() && !MapManager.INSTANCE.isViewingOtherDimension();
    }
}
