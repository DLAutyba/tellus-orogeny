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

    /** Opens the geographer's page. */
    static final net.minecraft.client.KeyMapping PAGE = new net.minecraft.client.KeyMapping("key.tellus_orogeny.page", org.lwjgl.glfw.GLFW.GLFW_KEY_N, "key.categories.tellus_orogeny");

    @SubscribeEvent
    public static void registerKeys(net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent event) {
        event.register(PAGE);
    }

    private static void onTick(net.neoforged.neoforge.client.event.ClientTickEvent.Post event) {
        boolean asked = false;
        while (PAGE.consumeClick()) asked = true;
        var player = net.minecraft.client.Minecraft.getInstance().player;
        // (Only where the server knows the command.)
        if (asked && player != null && player.connection.getCommands().getRoot().getChild("tellus") != null) player.connection.sendCommand("tellus");
    }

    @SubscribeEvent
    public static void setUp(FMLClientSetupEvent event) {
        NeoForge.EVENT_BUS.addListener(ClientCurrent::onTick);
        NeoForge.EVENT_BUS.addListener(Spray::onTick);
        NeoForge.EVENT_BUS.addListener(ClientCurrent::onLeave);
        NeoForge.EVENT_BUS.addListener(TellusClient::onTick);
    }

    @SubscribeEvent
    public static void registerPresetEditors(RegisterPresetEditorsEvent event) {
        event.register(ResourceKey.create(Registries.WORLD_PRESET, Tellus.id("tellus")), (parent, context) ->
                context.selectedDimensions().overworld() instanceof TellusChunkGenerator gen
                        ? new TellusSettingsScreen(parent, context, gen) : parent);
    }
}
