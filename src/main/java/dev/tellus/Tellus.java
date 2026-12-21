package dev.tellus;

import com.mojang.logging.LogUtils;
import dev.tellus.feature.CliffVinesFeature;
import dev.tellus.feature.GorgeBridgeFeature;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

/** Entry point of Tellus Orogeny. */
@Mod(Tellus.MOD_ID)
public final class Tellus {
    public static final String MOD_ID = "tellus";
    public static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, MOD_ID);
    public static final DeferredHolder<Feature<?>, GorgeBridgeFeature> GORGE_BRIDGE =
            FEATURES.register("gorge_bridge", GorgeBridgeFeature::new);
    public static final DeferredHolder<Feature<?>, CliffVinesFeature> CLIFF_VINES =
            FEATURES.register("cliff_vines", CliffVinesFeature::new);

    public Tellus(IEventBus modBus) {
        FEATURES.register(modBus);
        LOGGER.info("Tellus Orogeny loaded");
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }
}
