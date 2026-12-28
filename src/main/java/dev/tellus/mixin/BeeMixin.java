package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tellus.world.LocalWeather;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Bees fly home from the rain where they are (see {@link LocalWeather}). */
@Mixin(Bee.class)
abstract class BeeMixin {
    @WrapOperation(method = "wantsToEnterHive", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isRaining()Z"))
    private boolean tellus$rainOnBee(Level level, Operation<Boolean> raining) {
        boolean world = raining.call(level);
        Entity bee = (Entity) (Object) this;
        return level instanceof ServerLevel server ? LocalWeather.raining(server, bee.getBlockX(), bee.getBlockZ(), world) : world;
    }
}
