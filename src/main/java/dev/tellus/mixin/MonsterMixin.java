package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ServerLevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Monsters come out by day in a thunderstorm over the place (see {@link LocalWeather}). */
@Mixin(Monster.class)
abstract class MonsterMixin {
    @WrapOperation(method = "isDarkEnoughToSpawn", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private static boolean tellus$stormHere(ServerLevel level, Operation<Boolean> thundering, ServerLevelAccessor world, BlockPos pos, RandomSource random) {
        return LocalWeather.thundering(level, pos.getX(), pos.getZ(), thundering.call(level));
    }
}
