package dev.tellus.mixin;

import dev.tellus.world.Sinks;
import java.util.List;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** An ocean monument always stands at the same height, made for a sea floor at 30 to 40. Moving it left its rooms behind. */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces$MonumentBuilding")
abstract class MonumentMixin implements Sinks {
    @Shadow
    @Final
    private List<StructurePiece> childPieces;

    @Override
    public void tellus$sink(int blocks) {
        ((StructurePiece) (Object) this).move(0, -blocks, 0);
        for (StructurePiece room : childPieces) room.move(0, -blocks, 0);
    }
}
