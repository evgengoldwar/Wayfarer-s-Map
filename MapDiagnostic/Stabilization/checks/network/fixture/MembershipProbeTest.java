package WayFarMap.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import WayFarMap.Config;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;

/** Controlled game objects, real mod classes and real server ticks. Run only in the networkProbe JVM. */
class MembershipProbeTest {

    @TempDir
    File root;

    private final EntityPlayerMP player = new EntityPlayerMP();
    private final UUID id = player.getUniqueID();
    private final SimpleNetworkWrapper channel = new SimpleNetworkWrapper();
    private final TeamMapServer server = TeamMapServer.INSTANCE;
    private final TickEvent.ServerTickEvent end = new TickEvent.ServerTickEvent(TickEvent.Phase.END);

    private static Field field(Object owner, String name) throws ReflectiveOperationException {
        Class<?> type = owner instanceof Class ? (Class<?>) owner : owner.getClass();
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object value(Object owner, String name) throws ReflectiveOperationException {
        return field(owner, name).get(owner);
    }

    @BeforeEach
    void join() throws Exception {
        MinecraftServer.server = new MinecraftServer();
        MinecraftServer.server.getConfigurationManager().playerEntityList.add(player);
        field(ShareNetwork.class, "channel").set(null, channel);
        server.reset();
        field(server, "active").set(null, true);
        field(server, "root").set(server, root);
        ((Map) value(server, "knownTeams")).put(id, "red");
        ((Set) value(server, "capable")).add(id);
        ((Set) value(server, "waypointCapable")).add(id);
        Config.shareMapWithEveryone = false;
    }

    @AfterEach
    void leave() throws Exception {
        server.stop();
        field(server, "active").set(null, null);
        MachineServer.INSTANCE.stop();
        WirelessServer.INSTANCE.stop();
    }

    @Test
    void noWaypointBroadcastAfterTeamChange() throws Exception {
        server.sendToTeam("red", null, new ShareNetwork.Waypoints());
        assertEquals(1, channel.delivered.size());
        for (String team : new String[] { "blue", null }) {
            player.team = team;
            server.sendToTeam("red", null, new ShareNetwork.Waypoints());
        }
        assertEquals(1, channel.delivered.size());
    }

    @Test
    void noStaleCatchupAfterTeamChange() throws Exception {
        TeamMapServer.TeamStore store = new TeamMapServer.TeamStore(new File(root, "red"));
        ((Map) value(server, "teams")).put("red", store);
        Class<?> type = Class.forName("WayFarMap.share.TeamMapServer$Sync");
        Constructor<?> constructor = type.getDeclaredConstructor(
            TeamMapServer.class, EntityPlayerMP.class, TeamMapServer.TeamStore.class);
        constructor.setAccessible(true);
        Object sync = constructor.newInstance(server, player, store);
        ((Future<?>) value(sync, "listing")).get(5, TimeUnit.SECONDS);
        field(sync, "listing").set(sync, null);
        Queue pending = (Queue) value(sync, "pending");
        pending.add(new ChunkRecord());
        player.team = "blue";
        Method step = type.getDeclaredMethod("step");
        step.setAccessible(true);
        step.invoke(sync);
        assertEquals(0, channel.delivered.size());
        assertEquals(1, pending.size());
        assertTrue(((Map) value(sync, "completed")).isEmpty());
    }

    @Test
    void noIncomingWaypointsAfterTeamChange() throws Exception {
        player.team = "blue";
        ShareNetwork.Waypoints message = new ShareNetwork.Waypoints();
        SharedWaypoint point = new SharedWaypoint();
        point.id = UUID.randomUUID();
        message.puts.add(point);
        ((Queue) value(server, "inbox")).add(new Object[] { player, message });
        server.onServerTick(end);
        assertEquals(0, ((Map) value(value(server, "waypoints"), "stores")).size());
    }

    private EntityPlayerMP addMember(String team) throws Exception {
        EntityPlayerMP other = new EntityPlayerMP();
        other.team = team;
        MinecraftServer.server.getConfigurationManager().playerEntityList.add(other);
        ((Set) value(server, "capable")).add(other.getUniqueID());
        ((Map) value(server, "knownTeams")).put(other.getUniqueID(), team);
        return other;
    }

    private void waitForWrites() throws Exception {
        ((ExecutorService) value(server, "WRITER")).submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private ShareNetwork.Chunks upload(int dimension, boolean backfill) {
        ChunkRecord record = new ChunkRecord();
        record.layer = -1;
        record.time = 123;
        record.colors[9] = 0xff55aaff;
        ShareNetwork.Chunks chunks = new ShareNetwork.Chunks(dimension, Collections.singletonList(record), backfill);
        chunks.receipt = 99;
        return chunks;
    }

    @Test
    void senderLeavesBeforeBroadcastAndOnlyCurrentTeammatesReceiveData() throws Exception {
        EntityPlayerMP recipient = addMember("red");
        EntityPlayerMP departed = addMember("red");
        addMember("blue");
        ((Set) value(server, "ackCapable")).add(id);
        TeamMapServer.receive(player, upload(0, false));
        server.onServerTick(end);
        waitForWrites();
        MinecraftServer.server.getConfigurationManager().playerEntityList.remove(player);
        server.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
        departed.team = "blue";
        server.onServerTick(end);
        assertEquals(Collections.singletonList(recipient), channel.recipients);
        assertTrue(channel.delivered.get(0) instanceof ShareNetwork.Chunks);
        assertEquals(0xff55aaff, ((ShareNetwork.Chunks) channel.delivered.get(0)).records.get(0).colors[9]);
    }

    @Test
    void backfillAcrossDimensionsSurvivesLostReceiptAndServerRestart() throws Exception {
        ((Set) value(server, "ackCapable")).add(id);
        TeamMapServer.receive(player, upload(-1, false));
        TeamMapServer.receive(player, upload(42, true));
        server.onServerTick(end);
        waitForWrites();
        assertTrue(((Map) value(server, "uploads")).isEmpty());
        for (int attempt = 1; attempt <= 2; attempt++) {
            // Suppress the scheduled save until we have observed the accepted, still unacknowledged packet.
            long now = System.currentTimeMillis();
            field(server, "lastSave").set(server, now);
            field(server, "lastFlush").set(server, now);
            TeamMapServer.receive(player, upload(-1, true));
            server.onServerTick(end);
            waitForWrites();
            TeamMapServer.TeamStore store = (TeamMapServer.TeamStore) ((Map) value(server, "teams")).get("red");
            File file = store.file(new TeamMapServer.RegionKey(-1, -1, 0, 0));
            if (attempt == 1) {
                server.onServerTick(end);
                assertTrue(channel.delivered.isEmpty());
                assertTrue(!file.exists());
            }
            field(server, "lastFlush").set(server, 0L);
            server.onServerTick(end);
            waitForWrites();
            server.onServerTick(end);
            assertEquals(attempt, channel.delivered.size());
            assertEquals(player, channel.recipients.get(attempt - 1));
            assertEquals(99, ((ShareNetwork.UploadAck) channel.delivered.get(attempt - 1)).receipt);
            assertEquals(1, TeamFiles.readRegion(file).chunks.size());
            assertEquals(0xff55aaff, TeamFiles.readRegion(file).chunks.get(0).record.colors[9]);
            if (attempt == 1) {
                // Drop the ACK and re-send the same packet to the restarted server.
                server.stop();
                field(server, "root").set(server, root);
                ((Map) value(server, "knownTeams")).put(id, "red");
                ((Set) value(server, "capable")).add(id);
                ((Set) value(server, "ackCapable")).add(id);
            }
        }
    }

    @Test
    void disabledTeamSupportDoesNotQueueData() throws Exception {
        field(server, "active").set(null, false);
        TeamMapServer.receive(player, new ShareNetwork.Hello());
        TeamMapServer.receive(player, upload(0, false));
        assertTrue(((Queue) value(server, "inbox")).isEmpty());
        server.onServerTick(end);
        assertTrue(channel.delivered.isEmpty());
    }

    @Test
    void machinesDoNotQueueMoreAfterFailure() throws Exception {
        MachineServer service = MachineServer.INSTANCE;
        field(Chargers.class, "gt").set(null, true);
        field(service, "tick").set(service, 39);
        MinecraftServer.server = null;
        service.onServerTick(end);
        assertTrue((Boolean) value(service, "broken"));
        service.receive(player, new ShareNetwork.Hello());
        service.receive(player, new ShareNetwork.MachineAsk());
        assertEquals(0, ((Queue) value(service, "inbox")).size());
        service.stop();
        service.receive(player, new ShareNetwork.Hello());
        assertEquals(1, ((Queue) value(service, "inbox")).size());
    }

    @Test
    void wirelessDoesNotQueueMoreAfterFailure() throws Exception {
        WirelessServer service = WirelessServer.INSTANCE;
        field(WirelessServer.class, "active").set(null, true);
        field(service, "tick").set(service, 39);
        ((Set) value(service, "capable")).add(id);
        MinecraftServer.server = null;
        service.onServerTick(end);
        assertTrue((Boolean) value(service, "broken"));
        service.receive(player, new ShareNetwork.Hello());
        assertEquals(0, ((Queue) value(service, "inbox")).size());
        service.stop();
        service.receive(player, new ShareNetwork.Hello());
        assertEquals(1, ((Queue) value(service, "inbox")).size());
    }

    @Test
    void partialIndexDoesNotAdvanceTheCursorAndRetriesOnlyOnce() throws Exception {
        File team = new File(root, "red");
        File dim = new File(team, "dim0");
        java.nio.file.Files.createDirectories(dim.toPath());
        File surface = new File(dim, "surface");
        java.nio.file.Files.createFile(surface.toPath());
        TeamMapServer.TeamStore store = new TeamMapServer.TeamStore(team);
        ((Map) value(server, "teams")).put("red", store);
        Class<?> type = Class.forName("WayFarMap.share.TeamMapServer$Sync");
        Constructor<?> constructor = type.getDeclaredConstructor(
            TeamMapServer.class, EntityPlayerMP.class, TeamMapServer.TeamStore.class);
        constructor.setAccessible(true);
        Object sync = constructor.newInstance(server, player, store);
        Method step = type.getDeclaredMethod("step");
        step.setAccessible(true);
        for (int i = 0; i < 4; i++) {
            waitForWrites();
            step.invoke(sync);
        }
        waitForWrites();
        assertTrue(((Map) value(sync, "completed")).isEmpty());
        assertEquals(0L, store.lastSync(id, null, 0));
        assertTrue((Long) value(sync, "retryAt") > 0);
        // Advance the deadline, not the clock. A persistent failure ends without marking the dimension delivered.
        field(sync, "retryAt").set(sync, 1L);
        for (int i = 0; i < 4; i++) {
            waitForWrites();
            step.invoke(sync);
        }
        waitForWrites();
        assertEquals(true, value(sync, "done"));
        assertTrue(((Map) value(sync, "completed")).isEmpty());
        assertEquals(0L, store.lastSync(id, null, 0));
    }
}
