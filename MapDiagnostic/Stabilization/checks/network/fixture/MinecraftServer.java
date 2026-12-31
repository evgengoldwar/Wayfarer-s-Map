package net.minecraft.server;
import net.minecraft.server.management.ServerConfigurationManager;
public class MinecraftServer {
    public static MinecraftServer server = new MinecraftServer();
    private ServerConfigurationManager config = new ServerConfigurationManager();
    public static MinecraftServer getServer() {return server;}
    public ServerConfigurationManager getConfigurationManager(){return config;}
}
