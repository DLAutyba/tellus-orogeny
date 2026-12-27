package dev.tellus.client;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Lets a boat follow the water where a river comes down block by block. By the game's own rules it tips off every step and
 * sinks in water that runs, and does not come up a rapid at all.
 */
final class BoatSlope {
    private BoatSlope() {}

    /** How deep a boat lies in still water, how far before and behind its middle the water counts, and how much a single step may be. */
    private static final double DRAUGHT = 0.36, LENGTH = 0.9, STEP = 1.35;
    private static final double FASTEST = 0.17;
    private static final int OVER = 8;

    static void follow(Boat boat) {
        Level level = boat.level();
        double yaw = Math.toRadians(boat.getYRot()), ax = -Math.sin(yaw) * LENGTH, az = Math.cos(yaw) * LENGTH;
        double here = surface(level, boat.getX(), boat.getY(), boat.getZ());
        double bow = surface(level, boat.getX() + ax, boat.getY(), boat.getZ() + az), stern = surface(level, boat.getX() - ax, boat.getY(), boat.getZ() - az);
        if (Double.isNaN(here)) return;
        if (Double.isNaN(bow)) bow = here;
        if (Double.isNaN(stern)) stern = here;
        double most = Math.max(here, Math.max(bow, stern)), least = Math.min(here, Math.min(bow, stern));
        double off = 0.4 * here + 0.4 * bow + 0.2 * stern - DRAUGHT - boat.getY();
        // (A boat that lies on level water needs no help, one that has sunk in running water does; over the edge of a waterfall it falls.)
        if (most - least < 0.1 && off < 0.12 || most - least > STEP) return;
        Vec3 now = boat.getDeltaMovement();
        boat.setDeltaMovement(now.x, Math.max(-FASTEST, Math.min(FASTEST, 0.45 * off)), now.z);
    }

    /** Where the water ends above a place: up through the water a boat is in, or down to it by three blocks at most; not a number where there is none or it goes on higher. */
    private static double surface(Level level, double x, double y, double z) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        int dy = 1;
        while (dy > -3 && !level.getFluidState(at.set(x, y + dy, z)).is(FluidTags.WATER)) dy--;
        if (dy < 1) {
            FluidState s = level.getFluidState(at.set(x, y + dy, z));
            return s.is(FluidTags.WATER) ? at.getY() + s.getHeight(level, at) : Double.NaN;
        }
        while (dy < OVER && level.getFluidState(at.set(x, y + dy + 1, z)).is(FluidTags.WATER)) dy++;
        FluidState s = level.getFluidState(at.set(x, y + dy, z));
        return dy == OVER ? Double.NaN : at.getY() + s.getHeight(level, at);
    }
}
