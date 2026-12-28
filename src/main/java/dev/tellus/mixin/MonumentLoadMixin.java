package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.Sinks;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The game makes a monument anew when its chunk is loaded, at its usual height again: it is put back to where it was saved. */
@Mixin(StructureStart.class)
abstract class MonumentLoadMixin {
    @WrapOperation(method = "loadStaticStart", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/structures/OceanMonumentStructure;regeneratePiecesAfterLoad(Lnet/minecraft/world/level/ChunkPos;JLnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;"))
    private static PiecesContainer tellus$keepItsHeight(ChunkPos chunk, long seed, PiecesContainer saved, Operation<PiecesContainer> make) {
        PiecesContainer made = make.call(chunk, seed, saved);
        if (!saved.isEmpty() && !made.isEmpty() && made.pieces().get(0) instanceof Sinks monument) {
            int blocks = made.pieces().get(0).getBoundingBox().minY() - saved.pieces().get(0).getBoundingBox().minY();
            if (blocks != 0) monument.tellus$sink(blocks);
        }
        return made;
    }
}
