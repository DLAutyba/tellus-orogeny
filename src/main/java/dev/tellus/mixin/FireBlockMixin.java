package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Rain puts out fire where it falls (see {@link LocalWeather}). */
@Mixin(FireBlock.class)
abstract class FireBlockMixin {
    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean tellus$rainOnFire(ServerLevel level, Operation<Boolean> raining, BlockState state, ServerLevel same, BlockPos pos, RandomSource random) {
        return LocalWeather.raining(level, pos.getX(), pos.getZ(), raining.call(level));
    }
}
