package dev.tellus.client;

import dev.tellus.world.RiverCurrent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.Boat;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** The current of a river on the player's own computer, where they and the boat they row are moved: see {@link RiverCurrent}. */
public final class ClientCurrent {
    private ClientCurrent() {}

    private static RiverCurrent.Push push = new RiverCurrent.Push(0, 0);

    public static void told(RiverCurrent.Push now) {
        push = now;
    }

    static void onLeave(ClientPlayerNetworkEvent.LoggingOut event) {
        push = new RiverCurrent.Push(0, 0);
    }

    static void onTick(ClientTickEvent.Post event) {
        if (push.x() == 0 && push.z() == 0) return;
        Minecraft game = Minecraft.getInstance();
        LocalPlayer player = game.player;
        if (player == null || game.isPaused() || player.isSpectator() || player.getVehicle() == null && player.getAbilities().flying) return;
        Entity moves = player.getVehicle() == null ? player : player.getVehicle() instanceof Boat b && b.getControllingPassenger() == player ? b : null;
        if (moves == null || !moves.isInWater()) return;
        moves.setDeltaMovement(moves.getDeltaMovement().add(push.x(), 0, push.z()));
        if (moves instanceof Boat b) BoatSlope.follow(b);
    }
}
