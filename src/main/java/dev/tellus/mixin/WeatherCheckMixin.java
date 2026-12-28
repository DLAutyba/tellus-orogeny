package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Channeling on a trident, loot and data packs ask for the weather of the place where it happens (see {@link LocalWeather}). */
@Mixin(WeatherCheck.class)
abstract class WeatherCheckMixin {
    @WrapOperation(method = "test(Lnet/minecraft/world/level/storage/loot/LootContext;)Z", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean tellus$rainThere(ServerLevel level, Operation<Boolean> raining, LootContext context) {
        var at = context.getParamOrNull(LootContextParams.ORIGIN);
        boolean world = raining.call(level);
        return at == null ? world : LocalWeather.raining(level, (int) Math.floor(at.x), (int) Math.floor(at.z), world);
    }

    @WrapOperation(method = "test(Lnet/minecraft/world/level/storage/loot/LootContext;)Z", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private boolean tellus$thunderThere(ServerLevel level, Operation<Boolean> thundering, LootContext context) {
        var at = context.getParamOrNull(LootContextParams.ORIGIN);
        boolean world = thundering.call(level);
        return at == null ? world : LocalWeather.thundering(level, (int) Math.floor(at.x), (int) Math.floor(at.z), world);
    }
}
