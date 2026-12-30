package WayFarMap.share;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import WayFarMap.WayFarMap;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * Server side of the wireless chargers, drone centres, mob protection and flight layers. The server tells only about
 * machines
 * the client has
 * seen itself: the client sends where they are ({@link ShareNetwork.MachineAsk}) and gets, every couple of seconds,
 * what only the server knows about those of them in loaded chunks: a GregTech charger's mode and whether it charges
 * this player, the drone level on GregTech versions that don't send it, a Monster Repellator's or MagLev Pylon's
 * range in force, the energy, a Thaumostatic Spire's Aer boost. Nothing else is looked at, so no
 * machine the player hasn't found is revealed, and no pass over all tile entities is needed.
 * <p>
 * A client that says {@link ShareNetwork#MACHINES_PROTOCOL} in its hello gets an empty list of each layer the server
 * can answer: that is its sign to start asking.
 */
public final class MachineServer {

    public static final MachineServer INSTANCE = new MachineServer();

    private static final int INTERVAL_TICKS = 40;
    private static final long REFRESH_MS = 3000L;

    public static boolean isActive() {
        return chargers() || drones()
            || MobGuards.isRepellatorAvailable()
            || FlightZones.isAvailable()
            || GtPollution.isAvailable();
    }

    private static boolean chargers() {
        return Chargers.isGtAvailable() || Chargers.isEnderIoAvailable();
    }

    private static boolean drones() {
        return DroneCentres.isAvailable();
    }

    private final Queue<Object[]> inbox = new ConcurrentLinkedQueue<>();
    /** Per player, per layer: the positions asked about. */
    private final Map<UUID, List<int[]>[]> asked = new HashMap<>();
    private final Map<UUID, ShareNetwork.MachineList[]> sent = new HashMap<>();
    private final Map<UUID, long[]> refresh = new HashMap<>();
    private long nextRefresh = Long.MAX_VALUE;
    private final Set<UUID> due = new HashSet<>();
    private final Map<UUID, Long> nextPollution = new HashMap<>();
    private volatile boolean broken;
    private int tick;

    private MachineServer() {}

    public void stop() {
        reset(false);
    }

    /** Serialize the failure transition with receive so a late request cannot retain a player or world. */
    private synchronized void reset(boolean disabled) {
        tick = 0;
        broken = disabled;
        inbox.clear();
        asked.clear();
        sent.clear();
        refresh.clear();
        nextRefresh = Long.MAX_VALUE;
        nextPollution.clear();
        due.clear();
    }

    /** Queued by the message handler for the next tick. */
    synchronized void receive(EntityPlayerMP player, ShareNetwork.Hello hello) {
        if (!broken && player != null && hello.protocol >= ShareNetwork.MACHINES_PROTOCOL && isActive()) {
            inbox.add(new Object[] { player, hello });
        }
    }

    /** Queued by the message handler for the next tick. */
    synchronized void receive(EntityPlayerMP player, ShareNetwork.MachineAsk ask) {
        if (!broken && player != null && isActive()) {
            inbox.add(new Object[] { player, ask });
        }
    }

    @SuppressWarnings("unchecked")
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || broken) {
            return;
        }
        Object[] entry;
        while ((entry = inbox.poll()) != null) {
            EntityPlayerMP player = (EntityPlayerMP) entry[0];
            if (!TeamMapServer.isOnline(player)) {
                continue;
            }
            UUID id = player.getUniqueID();
            if (entry[1] instanceof ShareNetwork.Hello) {
                asked.put(id, new List[ShareNetwork.MachineList.LAYERS]);
                sent.remove(id);
                refresh.remove(id);
                if (chargers()) {
                    ShareNetwork.sendTo(new ShareNetwork.MachineList(ShareNetwork.MachineList.CHARGERS), player);
                }
                if (drones()) {
                    ShareNetwork.sendTo(new ShareNetwork.MachineList(ShareNetwork.MachineList.DRONES), player);
                }
                if (MobGuards.isRepellatorAvailable()) {
                    ShareNetwork.sendTo(new ShareNetwork.MachineList(ShareNetwork.MachineList.GUARDS), player);
                }
                if (FlightZones.isAvailable()) {
                    ShareNetwork.sendTo(new ShareNetwork.MachineList(ShareNetwork.MachineList.FLIGHT), player);
                }
                if (GtPollution.isAvailable()) {
                    ShareNetwork.sendTo(new ShareNetwork.MachineList(ShareNetwork.MachineList.POLLUTION), player);
                }
            } else {
                ShareNetwork.MachineAsk ask = (ShareNetwork.MachineAsk) entry[1];
                List<int[]>[] layers = asked.get(id);
                if (layers != null) {
                    if (ask.layer == ShareNetwork.MachineList.POLLUTION
                        && System.currentTimeMillis() < nextPollution.getOrDefault(id, 0L)) continue;
                    layers[ask.layer] = ask.positions;
                    due.add(id);
                }
            }
        }
        long now = System.currentTimeMillis();
        boolean round = ++tick >= INTERVAL_TICKS || now >= nextRefresh;
        if (round) {
            nextRefresh = Long.MAX_VALUE;
            tick = 0;
        } else if (due.isEmpty()) {
            return;
        }
        Set<UUID> online = new HashSet<>();
        try {
            for (Object o : MinecraftServer.getServer()
                .getConfigurationManager().playerEntityList) {
                EntityPlayerMP player = (EntityPlayerMP) o;
                UUID id = player.getUniqueID();
                online.add(id);
                List<int[]>[] layers = asked.get(id);
                if (layers != null && (round || due.contains(id))) {
                    for (int layer = 0; layer < layers.length; layer++) {
                        if (layer == ShareNetwork.MachineList.POLLUTION) {
                            // One scan per player per second, even across repeated handshakes.
                            if (layers[layer] != null && due.contains(id)) {
                                nextPollution.put(id, System.currentTimeMillis() + 1000L);
                                pollution(player, layers[layer]);
                                layers[layer] = null;
                            }
                        } else if (layers[layer] != null) {
                            answer(player, layer, layers[layer], now);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            reset(true);
            WayFarMap.LOG.error("Machine and pollution layers failed and are turned off until restart", t);
            return;
        }
        due.clear();
        asked.keySet()
            .retainAll(online);
        sent.keySet()
            .retainAll(online);
        refresh.keySet()
            .retainAll(online);
        nextPollution.keySet()
            .retainAll(online);
    }

    /** Pollution asked around the player at most this far, in chunks. */
    private static final int MAX_POLLUTION_RADIUS = 64;

    /**
     * The pollution of the loaded chunks around the player, in the player's dimension (the ask says which and how
     * far): only loaded chunks, none is loaded for it.
     */
    private static void pollution(EntityPlayerMP player, List<int[]> ask) {
        if (ask.isEmpty() || !GtPollution.isAvailable() || ask.get(0)[0] != player.dimension) {
            return;
        }
        WorldServer world = DimensionManager.getWorld(player.dimension);
        if (world == null) {
            return;
        }
        int radius = Math.max(1, Math.min(MAX_POLLUTION_RADIUS, ask.get(0)[1]));
        int cx = (int) Math.floor(player.posX) >> 4, cz = (int) Math.floor(player.posZ) >> 4;
        int side = 2 * radius + 1;
        short[] dx = new short[side * side], dz = new short[side * side];
        int[] values = new int[side * side];
        int count = 0;
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                int value = GtPollution.get(world, cx + x, cz + z);
                if (value >= 0) {
                    dx[count] = (short) x;
                    dz[count] = (short) z;
                    values[count] = value;
                    count++;
                }
            }
        }
        ShareNetwork.PollutionData data = new ShareNetwork.PollutionData();
        data.dimension = player.dimension;
        data.chunkX = cx;
        data.chunkZ = cz;
        data.dx = java.util.Arrays.copyOf(dx, count);
        data.dz = java.util.Arrays.copyOf(dz, count);
        data.values = java.util.Arrays.copyOf(values, count);
        ShareNetwork.sendTo(data, player);
    }

    private void answer(EntityPlayerMP player, int layer, List<int[]> positions, long now) {
        ShareNetwork.MachineList list = new ShareNetwork.MachineList(layer);
        double enderIoRange = layer == ShareNetwork.MachineList.CHARGERS && Chargers.isEnderIoAvailable()
            ? Chargers.enderIoRange()
            : 0;
        for (int[] p : positions) {
            TileEntity tile = loadedTile(p[0], p[1], p[2], p[3]);
            if (tile == null) {
                continue;
            }
            if (layer == ShareNetwork.MachineList.CHARGERS) {
                charger(list, player, tile, p[0], enderIoRange);
            } else if (layer == ShareNetwork.MachineList.FLIGHT) {
                flight(list, tile, p[0]);
            } else if (layer == ShareNetwork.MachineList.GUARDS) {
                Object repellator = MobGuards.repellator(tile);
                if (repellator != null) {
                    int tier = MobGuards.tier(repellator), range = MobGuards.rangeInForce(repellator);
                    boolean powered = range > 0 && range == MobGuards.repellatorRange(tier, true);
                    list.points.add(
                        new MachinePoint(
                            MobGuards.KIND_REPELLATOR,
                            p[0],
                            tile.xCoord,
                            tile.yCoord,
                            tile.zCoord,
                            tier,
                            powered ? 1 : 0,
                            Math.max(0, range),
                            range > 0));
                }
            } else {
                Object centre = DroneCentres.centre(tile);
                if (centre != null) {
                    list.points.add(
                        new MachinePoint(
                            DroneCentres.KIND,
                            p[0],
                            tile.xCoord,
                            tile.yCoord,
                            tile.zCoord,
                            DroneCentres.level(centre),
                            0,
                            DroneCentres.range(centre),
                            DroneCentres.isActive(tile)));
                }
            }
        }
        ShareNetwork.MachineList[] last = sent
            .computeIfAbsent(player.getUniqueID(), k -> new ShareNetwork.MachineList[ShareNetwork.MachineList.LAYERS]);
        long[] deadlines = refresh
            .computeIfAbsent(player.getUniqueID(), k -> new long[ShareNetwork.MachineList.LAYERS]);
        // Clients discard answers after five seconds, even when the machines have not changed.
        if (now >= deadlines[layer] || !list.equals(last[layer])) {
            ShareNetwork.sendTo(list, player);
            last[layer] = list;
            deadlines[layer] = now + REFRESH_MS;
        }
        nextRefresh = Math.min(nextRefresh, deadlines[layer]);
    }

    private static void charger(ShareNetwork.MachineList list, EntityPlayerMP player, TileEntity tile, int dimension,
        double enderIoRange) {
        Object gt = Chargers.gtCharger(tile);
        if (gt != null) {
            int tier = Chargers.gtTier(gt);
            int mode = Chargers.gtMode(gt);
            double range = mode == Chargers.MODE_UNKNOWN ? Chargers.gtMinRange(tier) : Chargers.gtRange(tier, mode);
            MachinePoint point = new MachinePoint(
                Chargers.KIND_GT,
                dimension,
                tile.xCoord,
                tile.yCoord,
                tile.zCoord,
                tier,
                mode,
                (float) range,
                Chargers.gtAllowedToWork(tile) && Chargers.gtHasEnergy(tile));
            (Chargers.gtChargesPlayer(tile, gt, player) ? list.points : list.foreign).add(point);
        } else if (Chargers.isEnderIoCharger(tile)) {
            list.points.add(
                new MachinePoint(
                    Chargers.KIND_ENDERIO,
                    dimension,
                    tile.xCoord,
                    tile.yCoord,
                    tile.zCoord,
                    0,
                    Chargers.MODE_UNKNOWN,
                    (float) enderIoRange,
                    Chargers.enderIoActive(tile)));
        }
    }

    /**
     * A MagLev Pylon: tier, powered (0/1) as mode, the range in force. A Thaumostatic Spire's controller: the pylons as
     * tier, boosted by Aer (0/1) as mode, its range, and whether it refuels.
     */
    private static void flight(ShareNetwork.MachineList list, TileEntity tile, int dimension) {
        Object pylon = FlightZones.magLev(tile);
        if (pylon != null) {
            int tier = FlightZones.magLevTier(pylon), range = FlightZones.magLevRangeInForce(pylon);
            boolean powered = range > 0 && range == FlightZones.magLevRange(tier, true);
            list.points.add(
                new MachinePoint(
                    FlightZones.KIND_MAGLEV,
                    dimension,
                    tile.xCoord,
                    tile.yCoord,
                    tile.zCoord,
                    tier,
                    powered ? 1 : 0,
                    Math.max(0, range),
                    range > 0));
        } else if (FlightZones.isController(tile)) {
            int pylons = FlightZones.pylons(tile);
            boolean boosted = FlightZones.boostTicks(tile) > 0;
            list.points.add(
                new MachinePoint(
                    FlightZones.KIND_SPIRE,
                    dimension,
                    tile.xCoord,
                    tile.yCoord,
                    tile.zCoord,
                    pylons,
                    boosted ? 1 : 0,
                    FlightZones.spireRange(pylons, boosted),
                    FlightZones.controllerActive(tile) && FlightZones.spirePowered(tile)
                        && FlightZones.potentia(tile) > 0));
        }
    }

    /** The tile entity there if its chunk is loaded; never loads one. */
    private static TileEntity loadedTile(int dimension, int x, int y, int z) {
        WorldServer world = DimensionManager.getWorld(dimension);
        if (world == null || y < 0
            || y > 255
            || !world.getChunkProvider()
                .chunkExists(x >> 4, z >> 4)) {
            return null;
        }
        TileEntity tile = world.getTileEntity(x, y, z);
        return tile == null || tile.isInvalid() ? null : tile;
    }
}
