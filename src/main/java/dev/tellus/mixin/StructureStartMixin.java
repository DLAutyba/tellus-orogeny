package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.Faults;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The same for a part of a building. */
@Mixin(StructureStart.class)
abstract class StructureStartMixin {
    @WrapOperation(method = "placeInChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"))
    private void tellus$goOnWithoutIt(StructurePiece piece, WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                      BlockPos pos, Operation<Void> place) {
        if (!(generator instanceof TellusChunkGenerator)) {
            place.call(piece, level, structures, generator, random, box, chunk, pos);
            return;
        }
        try {
            place.call(piece, level, structures, generator, random, box, chunk, pos);
        } catch (Exception | LinkageError | AssertionError | StackOverflowError e) {
            Faults.structure(level.registryAccess(), ((StructureStart) (Object) this).getStructure(), chunk, e);
        }
    }
}
