package net.minecraft.client;

import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Session;

/** Only client session and address are needed. No graphics, connection or integrated server. */
public class Minecraft {
    private final ServerData server;
    private final Session session;

    public Minecraft(String address, String account) {
        server = new ServerData("Same display name", address);
        session = new Session("Same user name", account, "", "mojang");
    }

    public Session getSession() {
        return session;
    }

    public IntegratedServer getIntegratedServer() {
        return null;
    }

    public boolean isSingleplayer() {
        return false;
    }

    public ServerData func_147104_D() {
        return server;
    }
}
