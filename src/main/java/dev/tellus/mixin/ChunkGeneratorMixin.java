package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.Faults;
import dev.tellus.world.TellusChunkGenerator;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** In a world of this mod a plant or an ore that fails, of whatever mod, is written to the log and left out: it closed the whole world, and again at every start. */
@Mixin(ChunkGenerator.class)
abstract class ChunkGeneratorMixin {
    @WrapOperation(method = "applyBiomeDecoration", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean tellus$goOnWithoutIt(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos, Operation<Boolean> place) {
        if (!(generator instanceof TellusChunkGenerator)) return place.call(feature, level, generator, random, pos);
        try {
            return place.call(feature, level, generator, random, pos);
        } catch (Exception | LinkageError | AssertionError | StackOverflowError e) {
            Faults.feature(level, feature, pos, e);
            return false;
        }
    }

    /** The same while it is worked out where a building stands. */
    @WrapOperation(method = "tryGenerateStructure", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/Structure;generate(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/biome/BiomeSource;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/ChunkPos;ILnet/minecraft/world/level/LevelHeightAccessor;Ljava/util/function/Predicate;)Lnet/minecraft/world/level/levelgen/structure/StructureStart;"))
    private StructureStart tellus$goOnWithoutThatBuilding(Structure structure, RegistryAccess registries, ChunkGenerator generator, BiomeSource biomes, RandomState random,
                                                          StructureTemplateManager templates, long seed, ChunkPos chunk, int references, LevelHeightAccessor heights,
                                                          Predicate<Holder<Biome>> fits, Operation<StructureStart> generate) {
        if (!(generator instanceof TellusChunkGenerator)) return generate.call(structure, registries, generator, biomes, random, templates, seed, chunk, references, heights, fits);
        try {
            return generate.call(structure, registries, generator, biomes, random, templates, seed, chunk, references, heights, fits);
        } catch (Exception | LinkageError | AssertionError | StackOverflowError e) {
            Faults.structure(registries, structure, chunk, e);
            return StructureStart.INVALID_START;
        }
    }
}
