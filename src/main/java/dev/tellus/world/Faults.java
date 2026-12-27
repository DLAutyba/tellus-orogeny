package dev.tellus.world;

import dev.tellus.Tellus;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Failures of single plants, ores and buildings while a chunk is made: each one once in the log, with its name, and the world goes on. */
public final class Faults {
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private Faults() {}

    public static void feature(WorldGenLevel level, PlacedFeature feature, BlockPos pos, Throwable e) {
        // (By value: a placed feature is a record, and its own key tells whose it is.)
        String name = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getResourceKey(TellusChunkGenerator.original(feature)).map(k -> k.location().toString()).orElseGet(feature::toString);
        tell("Feature", name, "chunk " + new ChunkPos(pos), e);
    }

    public static void structure(RegistryAccess registries, Structure structure, ChunkPos chunk, Throwable e) {
        var id = registries.registryOrThrow(Registries.STRUCTURE).getKey(structure);
        tell("Structure", String.valueOf(id), "chunk " + chunk, e);
    }

    private static void tell(String kind, String name, String where, Throwable e) {
        if (SEEN.add(kind + name)) Tellus.LOGGER.error("{} {} failed in {} and was left out; the world goes on. Further failures of it are not logged. Please tell the mod it belongs to.", kind, name, where, e);
    }
}
