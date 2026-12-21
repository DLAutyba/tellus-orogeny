package dev.tellus.world;

import dev.tellus.Tellus;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.level.LevelEvent;

/**
 * Picks the world spawn on dry, fairly flat land near the origin, so a new world never starts in
 * the ocean or on a peak. Searches a growing spiral using only the engine (no chunk generation).
 */
public final class SpawnFinder {
    private static final int STEP = 64;
    private static final int MAX_RADIUS = 40_000;

    private SpawnFinder() {}

    public static void onCreateSpawn(LevelEvent.CreateSpawnPosition event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator gen)) return;

        TerrainEngine engine = gen.engine(level.getChunkSource().randomState());
        BlockPos spawn = find(engine);
        if (spawn == null) {
            Tellus.LOGGER.warn("No good spawn found within {} blocks; using vanilla spawn search", MAX_RADIUS);
            return;
        }
        event.getSettings().setSpawn(spawn, 0.0F);
        event.setCanceled(true);
        Tellus.LOGGER.info("World spawn set to {}", spawn);
    }

    /** Nearest good column to (0, 0) on a square spiral, or null. */
    static BlockPos find(TerrainEngine engine) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int x = 0, z = 0, dx = STEP, dz = 0, legLength = 1, legStep = 0, legsDone = 0;
        while (Math.abs(x) <= MAX_RADIUS && Math.abs(z) <= MAX_RADIUS) {
            if (good(engine, c, x, z)) {
                return new BlockPos(x, (int) Math.floor(c.height) + 1, z);
            }
            x += dx;
            z += dz;
            if (++legStep == legLength) {
                legStep = 0;
                int t = dx;
                dx = -dz;
                dz = t;
                if (++legsDone % 2 == 0) legLength++;
            }
        }
        return null;
    }

    private static boolean good(TerrainEngine engine, TerrainEngine.Column c, int x, int z) {
        double h0 = sample(engine, c, x + 8, z);
        double h1 = sample(engine, c, x - 8, z);
        double h2 = sample(engine, c, x, z + 8);
        double h3 = sample(engine, c, x, z - 8);
        engine.sample(x, z, c);
        double h = c.height;
        double min = Math.min(Math.min(h0, h1), Math.min(h2, h3));
        double max = Math.max(Math.max(h0, h1), Math.max(h2, h3));
        return min > EngineSettings.SEA_LEVEL + 2 // dry, also around
                && h < 140 // not on a mountain
                && max - min < 6; // gentle ground
    }

    private static double sample(TerrainEngine engine, TerrainEngine.Column c, int x, int z) {
        engine.sample(x, z, c);
        return c.height;
    }
}
