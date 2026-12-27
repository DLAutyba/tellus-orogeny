package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.TemplateCut;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Large buildings of other mods (When Dungeons Arise) all but stopped the making of chunks: for every chunk the game
 * worked through all blocks of the building, though it sets only those within the chunk. See {@link TemplateCut}.
 */
@Mixin(StructureTemplate.class)
abstract class StructureTemplateMixin {
    @WrapOperation(method = "placeInWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;processBlockInfos(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;)Ljava/util/List;"))
    private List<StructureTemplate.StructureBlockInfo> tellus$onlyWhatIsPlaced(ServerLevelAccessor level, BlockPos offset, BlockPos pos, StructurePlaceSettings settings,
                                                                               List<StructureTemplate.StructureBlockInfo> blocks, StructureTemplate template,
                                                                               Operation<List<StructureTemplate.StructureBlockInfo>> process) {
        return process.call(level, offset, pos, settings, TemplateCut.within(settings, offset, blocks), template);
    }
}
