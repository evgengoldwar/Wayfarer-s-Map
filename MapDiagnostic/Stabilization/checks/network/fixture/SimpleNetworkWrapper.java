package cpw.mods.fml.common.network.simpleimpl;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.entity.player.EntityPlayerMP;

public class SimpleNetworkWrapper {
    public final List<IMessage> delivered = new ArrayList<>();
    public final List<EntityPlayerMP> recipients = new ArrayList<>();

    public void sendTo(IMessage message, EntityPlayerMP player) {
        delivered.add(message);
        recipients.add(player);
    }
}
