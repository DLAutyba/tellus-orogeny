package dev.tellus.client;

import dev.tellus.Tellus;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterPresetEditorsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/** Client only: the "Customize" button of the Tellus world type. */
@EventBusSubscriber(modid = Tellus.MOD_ID, value = Dist.CLIENT)
public final class TellusClient {
    private TellusClient() {}

    @SubscribeEvent
    public static void setUp(FMLClientSetupEvent event) {
        NeoForge.EVENT_BUS.addListener(ClientCurrent::onTick);
        NeoForge.EVENT_BUS.addListener(ClientCurrent::onLeave);
    }

    @SubscribeEvent
    public static void registerPresetEditors(RegisterPresetEditorsEvent event) {
        event.register(ResourceKey.create(Registries.WORLD_PRESET, Tellus.id("tellus")), (parent, context) ->
                context.selectedDimensions().overworld() instanceof TellusChunkGenerator gen
                        ? new TellusSettingsScreen(parent, context, gen) : parent);
    }
}
