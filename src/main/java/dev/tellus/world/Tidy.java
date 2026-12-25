package dev.tellus.world;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Cleans up after the terrain engine while the game runs: what it remembers about rivers, climate and mountains of
 * places where nobody has been for some minutes goes, and with the end of a world all of it.
 */
public final class Tidy {
    /** Once a minute. */
    private static final int EVERY = 1200;

    private Tidy() {}

    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % EVERY == EVERY - 1) all(event.getServer(), false);
    }

    public static void onServerStopped(ServerStoppedEvent event) {
        all(event.getServer(), true);
    }

    private static void all(MinecraftServer server, boolean everything) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.getChunkSource().getGenerator() instanceof TellusChunkGenerator generator) generator.tidy(everything);
        }
    }
}
