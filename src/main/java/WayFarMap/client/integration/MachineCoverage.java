package WayFarMap.client.integration;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import WayFarMap.share.ShareNetwork;

/** Coverage layers whose server replies use MachineList. AE2 uses its own protocol. */
abstract class MachineCoverage<P extends CoverageLayer.Point> extends CoverageLayer<P> {

    static final long SERVER_FRESH_MS = 5000;

    private final int layer;
    private final Queue<ShareNetwork.MachineList> inbox = new ConcurrentLinkedQueue<>();
    boolean serverAnswers;
    private String asked;

    MachineCoverage(String fileName, String threadName, Mods.Addon addon, BooleanSupplier available, int layer) {
        super(fileName, threadName, addon, available);
        this.layer = layer;
    }

    public final void receive(ShareNetwork.MachineList message) {
        inbox.add(message);
    }

    @Override
    void clearSession() {
        serverAnswers = false;
        asked = null;
        inbox.clear();
    }

    @Override
    final void update(Minecraft mc) {
        try {
            ShareNetwork.MachineList message;
            while ((message = inbox.poll()) != null) {
                boolean first = !serverAnswers;
                serverAnswers = true;
                apply(message);
                if (first) {
                    ask(mc);
                }
            }
            afterMessages();
        } catch (Throwable t) {
            Mods.fail(addon(), t);
        }
    }

    abstract void apply(ShareNetwork.MachineList message);

    void afterMessages() {}

    @Override
    public void sweepEnd(World world, int dimension) {
        super.sweepEnd(world, dimension);
        ask(Minecraft.getMinecraft());
    }

    boolean askAbout(P point) {
        return true;
    }

    private void ask(Minecraft mc) {
        if (!serverAnswers || mc.theWorld == null || mc.thePlayer == null) {
            return;
        }
        NearbyMachines query = new NearbyMachines(
            mc.theWorld.provider.dimensionId,
            mc.thePlayer.posX,
            mc.thePlayer.posY,
            mc.thePlayer.posZ,
            ShareNetwork.MachineAsk.MAX);
        for (Map.Entry<Integer, Map<Long, P>> dimension : seen.entrySet()) {
            for (P p : dimension.getValue()
                .values()) {
                if (askAbout(p)) {
                    query.add(dimension.getKey(), p.x, p.y, p.z);
                }
            }
        }
        String key = query.key();
        if (!key.equals(asked)) {
            asked = key;
            ShareNetwork.sendToServer(new ShareNetwork.MachineAsk(layer, query.positions()));
        }
    }
}
