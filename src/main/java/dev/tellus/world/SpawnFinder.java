package dev.tellus.world;

import dev.tellus.Tellus;
import dev.tellus.engine.SpawnSearch;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.level.LevelEvent;

/**
 * Sets the world spawn on dry, fairly flat land near the origin ({@link SpawnSearch}), so a new
 * world never starts in the sea, on the bed of a lake or on a peak.
 */
public final class SpawnFinder {
    private SpawnFinder() {}

    public static void onCreateSpawn(LevelEvent.CreateSpawnPosition event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator gen)) return;

        TerrainEngine engine = gen.engine(level.getChunkSource().randomState());
        int[] at = SpawnSearch.find(engine);
        if (at == null) {
            Tellus.LOGGER.warn("No good spawn found within {} blocks; using vanilla spawn search", SpawnSearch.MAX_RADIUS);
            return;
        }
        BlockPos spawn = new BlockPos(at[0], at[1], at[2]);
        event.getSettings().setSpawn(spawn, 0.0F);
        event.setCanceled(true);
        Tellus.LOGGER.info("World spawn set to {}", spawn);
    }
}
