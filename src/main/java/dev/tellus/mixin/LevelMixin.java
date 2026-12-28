package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Whether rain falls on a block goes by the weather of that place: crops, fishing and whoever stands there (see {@link LocalWeather}). */
@Mixin(Level.class)
abstract class LevelMixin {
    @WrapOperation(method = "isRainingAt", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isRaining()Z"))
    private boolean tellus$here(Level level, Operation<Boolean> raining, BlockPos pos) {
        boolean world = raining.call(level);
        return level instanceof ServerLevel server ? LocalWeather.raining(server, pos.getX(), pos.getZ(), world) : world;
    }
}
