package serverutils.lib.data;
import java.util.*;
import net.minecraft.entity.player.EntityPlayerMP;
public class ForgeTeam {
    private final String team;
    public ForgeTeam(String team){this.team=team;}
    public boolean isValid(){return true;}
    public String getUIDCode(){return team;}
    public List<EntityPlayerMP> getOnlineMembers(){return Collections.emptyList();}
    public List<ForgePlayer> getMembers(){return Collections.emptyList();}
}
