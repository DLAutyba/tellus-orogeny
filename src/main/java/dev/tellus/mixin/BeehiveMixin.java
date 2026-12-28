package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Bees stay in their hive while it rains on it (see {@link LocalWeather}). */
@Mixin(BeehiveBlockEntity.class)
abstract class BeehiveMixin {
    @WrapOperation(method = "releaseOccupant", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isRaining()Z"))
    private static boolean tellus$rainOnHive(Level level, Operation<Boolean> raining, @com.llamalad7.mixinextras.sugar.Local(argsOnly = true, ordinal = 0) BlockPos pos) {
        boolean world = raining.call(level);
        return level instanceof ServerLevel server ? LocalWeather.raining(server, pos.getX(), pos.getZ(), world) : world;
    }
}
