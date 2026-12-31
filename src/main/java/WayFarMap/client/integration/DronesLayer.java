package WayFarMap.client.integration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import WayFarMap.Config;
import WayFarMap.client.ClientJson;
import WayFarMap.client.Lang;
import WayFarMap.client.gui.ui.Icons;
import WayFarMap.share.DroneCentres;
import WayFarMap.share.GtMeta;
import WayFarMap.share.MachinePoint;
import WayFarMap.share.ShareNetwork;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * GregTech's Drone Centre: a circle around each, where a drone downlink module connects to it, drawn like the AE2
 * coverage ({@link CoverageDrawer}).
 * <p>
 * The range follows from the drone level, which the client reads itself where GregTech tells it (5.09.52.615 on,
 * see {@link DroneCentres}). On older GregTech the client can't know it: such a centre gets only its mark, no circle.
 * Only centres the client has seen are shown; they are kept in {@code drones.json} of the world's map folder.
 * <p>
 * A server with this mod is asked about the centres seen ({@code share.MachineServer}) and tells the level and the
 * state of those in its loaded chunks; its word stands over the client's own look for a few seconds.
 */
public final class DronesLayer extends MachineCoverage<DronesLayer.Seen> {

    public static final DronesLayer INSTANCE = new DronesLayer();

    private static final int ACTIVE_COLOR = 0x1DE9B6;
    private static final int INACTIVE_COLOR = 0xFF3030;
    private static final int UNKNOWN_COLOR = 0xB0BEC5;

    private DronesLayer() {
        super(
            "drones.json",
            "WayFarMap drone centres saver",
            Mods.Addon.DRONES,
            Mods::isDronesAvailable,
            ShareNetwork.MachineList.DRONES);
    }

    /** A centre the client saw itself; {@code known} when this GregTech told it the drone level. */
    static final class Seen extends CoverageLayer.Point {

        int level, range;
        boolean known, active;
        /** When the server last told about it. */
        long serverAt;

        Seen(int kind, int x, int y, int z) {
            super(kind, x, y, z);
        }
    }

    // ---------------------------------------------------------------- client tick

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        tick(event);
    }

    // ---------------------------------------------------------------- MachineScanner

    @Override
    public void see(int dimension, TileEntity tile, Object gtMachine) {
        Object centre = DroneCentres.centreOf(gtMachine);
        if (centre == null) {
            return;
        }
        present.add(pack(tile.xCoord, tile.yCoord, tile.zCoord));
        Seen point = seenAt(dimension, 0, tile.xCoord, tile.yCoord, tile.zCoord);
        if (System.currentTimeMillis() - point.serverAt < SERVER_FRESH_MS) {
            return;
        }
        boolean known = DroneCentres.clientKnowsLevel();
        int level = known ? DroneCentres.level(centre) : 0;
        int range = known ? DroneCentres.range(centre) : 0;
        boolean active = DroneCentres.isActive(tile);
        if (point.level != level || point.range != range || point.known != known || point.active != active) {
            point.level = level;
            point.range = range;
            point.known = known;
            point.active = active;
            markDirty();
        }
    }

    @Override
    boolean missing(World world, Seen point) {
        TileEntity tile = world.getTileEntity(point.x, point.y, point.z);
        return DroneCentres.centre(tile) == null && !GtMeta.isPending(tile);
    }

    @Override
    Seen createPoint(int kind, int x, int y, int z) {
        return new Seen(kind, x, y, z);
    }

    // ---------------------------------------------------------------- the server

    /** What the server says about the centres seen; it is told only about those. */
    @Override
    void apply(ShareNetwork.MachineList message) {
        long now = System.currentTimeMillis();
        for (MachinePoint p : message.points) {
            Seen point = seenAt(p.dimension, 0, p.x, p.y, p.z);
            int range = (int) p.range;
            if (point.level != p.tier || point.range != range || !point.known || point.active != p.active) {
                point.level = p.tier;
                point.range = range;
                point.known = true;
                point.active = p.active;
                markDirty();
            }
            point.serverAt = now;
        }
    }

    // ---------------------------------------------------------------- storage

    /** The file: {@code {"centres": [{dimension, x, y, z, level, range, known, active}, ...]}}. */
    private static final class Saved {

        List<Entry> centres = new ArrayList<>();

        static final class Entry {

            int dimension, x, y, z, level, range;
            boolean known, active;
        }
    }

    @Override
    void load(ClientJson store) {
        Saved saved = store.load(Saved.class);
        if (saved != null && saved.centres != null) {
            for (Saved.Entry e : saved.centres) {
                if (e == null) {
                    continue;
                }
                Seen point = seenAt(e.dimension, 0, e.x, e.y, e.z);
                point.level = e.level;
                point.range = Math.max(0, e.range);
                point.known = e.known;
                point.active = e.active;
            }
        }
    }

    @Override
    Saved snapshot() {
        Saved saved = new Saved();
        for (Map.Entry<Integer, Map<Long, Seen>> dimension : seen.entrySet()) {
            for (Seen p : dimension.getValue()
                .values()) {
                Saved.Entry e = new Saved.Entry();
                e.dimension = dimension.getKey();
                e.x = p.x;
                e.y = p.y;
                e.z = p.z;
                e.level = p.level;
                e.range = p.range;
                e.known = p.known;
                e.active = p.active;
                saved.centres.add(e);
            }
        }
        return saved;
    }

    // ---------------------------------------------------------------- what is shown

    /** One centre to draw. {@code known}: its drone level is known (0 means no drone). */
    private static final class Shown {

        final int x, y, z, level;
        final double range;
        final boolean known, active;

        Shown(int x, int y, int z, int level, double range, boolean known, boolean active) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.level = level;
            this.range = range;
            this.known = known;
            this.active = active;
        }
    }

    private List<Shown> shown(int dimension) {
        List<Shown> result = new ArrayList<>();
        Map<Long, Seen> points = seen.get(dimension);
        if (points == null) {
            return Collections.emptyList();
        }
        for (Seen p : points.values()) {
            result.add(new Shown(p.x, p.y, p.z, p.level, p.range, p.known, p.active));
        }
        return result;
    }

    // ---------------------------------------------------------------- drawing

    private static Shown hovered;
    /** The machine whose circle the mouse is in (the smallest one, across the layers), and that circle. */
    private static Shown areaHovered;
    private static double[] areaCircle;
    private static int hoveredDimension;

    /**
     * Draws the drone centres of the dimension into the map rectangle, centered on (centerX, centerZ) at
     * {@code scale} pixels per block, and remembers the centre under the mouse (world map only).
     */
    public static void draw(int dimension, double centerX, double centerZ, double scale, int x, int y, int width,
        int height, boolean minimap, int mouseX, int mouseY) {
        if (!minimap) {
            hovered = null;
            areaHovered = null;
            areaCircle = null;
        }
        List<Shown> points = INSTANCE.shown(dimension);
        if (points.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        boolean here = mc.theWorld != null && mc.thePlayer != null && mc.theWorld.provider.dimensionId == dimension;
        double feet = here ? mc.thePlayer.boundingBox.minY : 0;
        double left = centerX - width / 2.0 / scale;
        double top = centerZ - height / 2.0 / scale;

        List<CoverageDrawer.Circle> coverage = new ArrayList<>();
        List<Shown> marked = new ArrayList<>();
        List<double[]> marks = new ArrayList<>();
        for (Shown p : points) {
            double sx = x + (p.x - left) * scale;
            double sy = y + (p.z - top) * scale;
            double full = p.range * scale;
            if (sx + full + 4 < x || sy + full + 4 < y || sx - full - 4 > x + width || sy - full - 4 > y + height) {
                continue;
            }
            if (p.range > 0) {
                double slice = here ? Math.sqrt(Math.max(0, p.range * p.range - sq(p.y - feet))) * scale : full;
                coverage.add(
                    new CoverageDrawer.Circle(sx, sy, full, slice, color(p), p.active ? 48 : 40, p.active ? 1 : 0));
                if (!minimap && CoverageHover.track(
                    "drone:" + dimension + ":" + p.x + ":" + p.y + ":" + p.z,
                    sx,
                    sy,
                    Config.dronesFullRange ? full : slice,
                    mouseX,
                    mouseY)) {
                    areaHovered = p;
                    areaCircle = new double[] { sx, sy, full, slice };
                }
            }
            marked.add(p);
            marks.add(new double[] { sx, sy });
            if (!minimap && Math.abs(mouseX - sx) <= 6 && Math.abs(mouseY - sy) <= 6) {
                hovered = p;
                hoveredDimension = dimension;
            }
        }
        if (marked.isEmpty()) {
            return;
        }
        CoverageDrawer.draw(coverage, minimap, Config.dronesFullRange);
        if (!minimap && areaCircle != null) {
            CoverageDrawer.highlight(
                areaCircle[0],
                areaCircle[1],
                areaCircle[2],
                areaCircle[3],
                color(areaHovered),
                Config.dronesFullRange,
                minimap);
        }

        for (int i = 0; i < marked.size(); i++) {
            double[] c = marks.get(i);
            Shown p = marked.get(i);
            boolean broken = !p.active || p.known && p.range <= 0;
            CoverageDrawer.mark(
                c[0],
                c[1],
                Icons.DRONE,
                p.known ? ACTIVE_COLOR : UNKNOWN_COLOR,
                broken,
                !minimap && (p == hovered || p == areaHovered),
                minimap);
        }
    }

    private static int color(Shown p) {
        return !p.known ? UNKNOWN_COLOR : p.active && p.range > 0 ? ACTIVE_COLOR : INACTIVE_COLOR;
    }

    private static double sq(double v) {
        return v * v;
    }

    // ---------------------------------------------------------------- tooltip

    /**
     * Tooltip of the centre under the mouse on the world map, or null: of its mark, or with {@code area} of its circle
     * (only what it is).
     */
    public static List<String> getHoveredTooltip(boolean area) {
        Shown p = area ? areaHovered : hovered;
        if (area || p == null) {
            // In its circle, not on its mark: only what it is.
            return p == null ? null : Collections.singletonList("§3" + Lang.format("wayfarmap.drones.title"));
        }
        List<String> lines = new ArrayList<>();
        lines.add("§3" + Lang.format("wayfarmap.drones.title"));
        lines.add("§7" + p.x + ", " + p.y + ", " + p.z);
        if (!p.known) {
            lines.add("§7" + Lang.format("wayfarmap.drones.range_unknown"));
        } else if (p.level <= 0 || p.range <= 0) {
            lines.add("§7" + Lang.format("wayfarmap.drones.no_drone"));
        } else {
            lines.add("§7" + Lang.format("wayfarmap.drones.level", p.level));
            lines.add("§7" + Lang.format("wayfarmap.wireless.range", blocks(p.range)));
            if (p.level >= 4) {
                lines.add("§7" + Lang.format("wayfarmap.drones.key"));
            }
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.theWorld != null && mc.thePlayer != null && mc.theWorld.provider.dimensionId == hoveredDimension) {
                double dy = p.y - mc.thePlayer.boundingBox.minY;
                double slice = Math.sqrt(Math.max(0, p.range * p.range - dy * dy));
                lines.add(
                    "§7" + (slice > 0 ? Lang.format("wayfarmap.wireless.at_height", blocks(slice))
                        : Lang.format("wayfarmap.wireless.out_of_height")));
            }
        }
        lines.add(
            p.active ? "§a" + Lang.format("wayfarmap.wireless.active")
                : "§c" + Lang.format("wayfarmap.drones.inactive"));
        if (!INSTANCE.serverAnswers) {
            lines.add("§8" + Lang.format("wayfarmap.drones.local"));
        }
        return lines;
    }

    private static String blocks(double range) {
        return String.format(Locale.ROOT, "%,d", (long) Math.rint(range))
            .replace(',', ' ');
    }
}
