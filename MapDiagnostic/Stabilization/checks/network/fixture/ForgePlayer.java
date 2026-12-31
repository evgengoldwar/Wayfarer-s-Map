package serverutils.lib.data;
import java.util.UUID;
public class ForgePlayer {
    public ForgeTeam team;
    public ForgePlayer(String id) {team=id==null?null:new ForgeTeam(id);}
    public boolean hasTeam(){return team!=null;}
    public UUID getId(){return new UUID(0,0);}
}
