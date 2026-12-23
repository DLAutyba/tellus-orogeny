package dev.tellus.world;

import net.minecraft.world.level.levelgen.XoroshiroRandomSource;

/**
 * The engine seed of a world seed, as {@link TellusChunkGenerator#engine} derives it from the
 * world's RandomState. For the preview tools, so they can show the world typed into the game.
 */
public final class EngineSeed {
    /** Part of the terrain itself: stays as it is, or every seed would give another world. */
    static final String NAME = "tellus:terrain";

    private EngineSeed() {}

    public static long of(long worldSeed) {
        // The game makes the RandomState of a non-noise generator from "dummy" settings, which
        // use the Xoroshiro random source.
        return new XoroshiroRandomSource(worldSeed).forkPositional()
                .fromHashOf(NAME).forkPositional().at(0, 0, 0).nextLong();
    }
}
