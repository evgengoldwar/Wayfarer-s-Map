package net.minecraft.entity.player;
import java.util.UUID;
public class EntityPlayer implements net.minecraft.command.ICommandSender {
    final UUID id = UUID.randomUUID();
    public UUID getUniqueID() {return id;}
    public String getCommandSenderName(){return "player";}
    public String team="red";
    public int dimension;
    public double posX,posY,posZ;
    public float rotationYaw;
}
