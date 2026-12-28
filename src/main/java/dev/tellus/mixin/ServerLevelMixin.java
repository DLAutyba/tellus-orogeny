package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Lightning strikes, snow lies down and cauldrons fill where it rains or snows (see {@link LocalWeather}). */
@Mixin(ServerLevel.class)
abstract class ServerLevelMixin {
    @WrapOperation(method = "tickChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean tellus$rainHere(ServerLevel level, Operation<Boolean> raining, LevelChunk chunk, int speed) {
        return LocalWeather.raining(level, chunk.getPos().getMiddleBlockX(), chunk.getPos().getMiddleBlockZ(), raining.call(level));
    }

    @WrapOperation(method = "tickChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private boolean tellus$thunderHere(ServerLevel level, Operation<Boolean> thundering, LevelChunk chunk, int speed) {
        return LocalWeather.thundering(level, chunk.getPos().getMiddleBlockX(), chunk.getPos().getMiddleBlockZ(), thundering.call(level));
    }

    @WrapOperation(method = "tickPrecipitation", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean tellus$fallsHere(ServerLevel level, Operation<Boolean> raining, BlockPos pos) {
        return LocalWeather.raining(level, pos.getX(), pos.getZ(), raining.call(level));
    }
}
