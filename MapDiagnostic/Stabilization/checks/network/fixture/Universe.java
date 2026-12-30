package serverutils.lib.data;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.command.ICommandSender;
public class Universe {
    public static Universe getNullable(){return new Universe();}
    public ForgeTeam getTeam(String id){return null;}
    public ForgePlayer getPlayer(ICommandSender p){return new ForgePlayer(((EntityPlayerMP)p).team);}
}
