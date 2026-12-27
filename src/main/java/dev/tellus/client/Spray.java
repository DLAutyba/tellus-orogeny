package dev.tellus.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.ArrayList;
import java.util.List;

/** Drops and mist where a waterfall comes down. (Only for the eyes: found by looking at columns around the player, a few each tick.) */
public final class Spray {
    private Spray() {}

    private static final int REACH = 32, LOOKS = 48, MOST = 64;
    /** From how many blocks of falling water on it splashes. */
    private static final int LEAST = 4;

    /** The water at the foot of a fall, and how high the water comes down on it. */
    private record Foot(BlockPos at, int high) {}

    private static final List<Foot> FEET = new ArrayList<>();
    private static ClientLevel of;

    static void onTick(ClientTickEvent.Post event) {
        Minecraft game = Minecraft.getInstance();
        ClientLevel level = game.level;
        if (level != of) {
            FEET.clear();
            of = level;
        }
        if (level == null || game.player == null || game.isPaused()) return;
        RandomSource random = level.random;
        BlockPos eye = game.player.blockPosition();
        for (int i = 0; i < LOOKS; i++) look(level, eye.getX() + random.nextInt(2 * REACH + 1) - REACH, eye.getZ() + random.nextInt(2 * REACH + 1) - REACH);
        for (int i = FEET.size() - 1; i >= 0; i--) {
            Foot f = FEET.get(i);
            if (f.at.distSqr(eye) > 2.5 * REACH * REACH || !falling(level.getFluidState(f.at.above()))) FEET.remove(i);
            else splash(level, random, f);
        }
    }

    private static void look(ClientLevel level, int x, int z) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1, z);
        int high = 0;
        while (high < 90 && running(level.getFluidState(at))) {
            high++;
            at.move(0, -1, 0);
        }
        if (high < LEAST || !level.getFluidState(at).is(FluidTags.WATER)) return;
        for (Foot f : FEET) if (f.at.equals(at)) return;
        if (FEET.size() >= MOST) FEET.removeFirst();
        FEET.add(new Foot(at.immutable(), high));
    }

    private static void splash(ClientLevel level, RandomSource random, Foot f) {
        double much = Math.min(1, f.high / 14.0), y = f.at.getY() + 1.05;
        for (int i = 1 + random.nextInt(4); i > 0; i--) {
            level.addParticle(ParticleTypes.SPLASH, f.at.getX() + random.nextDouble() * 2 - 0.5, y, f.at.getZ() + random.nextDouble() * 2 - 0.5,
                    0.1 * (random.nextDouble() - 0.5), 0.1 + 0.15 * much, 0.1 * (random.nextDouble() - 0.5));
        }
        if (random.nextFloat() < 0.12 + 0.3 * much) {
            level.addParticle(ParticleTypes.CLOUD, f.at.getX() + random.nextDouble() * 2 - 0.5, y + 0.3 * random.nextDouble(), f.at.getZ() + random.nextDouble() * 2 - 0.5,
                    0.05 * (random.nextDouble() - 0.5), 0.02 + 0.04 * much, 0.05 * (random.nextDouble() - 0.5));
        }
    }

    private static boolean running(FluidState s) {
        return s.is(FluidTags.WATER) && !s.isSource();
    }

    private static boolean falling(FluidState s) {
        return running(s);
    }
}
