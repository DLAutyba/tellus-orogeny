package dev.tellus;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import dev.tellus.feature.CliffVinesFeature;
import dev.tellus.feature.DryShrubsFeature;
import dev.tellus.feature.AgedTreeFeature;
import dev.tellus.feature.EdgeTreesFeature;
import dev.tellus.feature.OwnTreesFeature;
import dev.tellus.feature.RiversideFeature;
import dev.tellus.world.PlacePage;
import dev.tellus.world.Pregen;
import dev.tellus.world.RiverCurrent;
import dev.tellus.world.SpawnFinder;
import dev.tellus.world.TellusBiomeSource;
import dev.tellus.world.TellusChunkGenerator;
import dev.tellus.world.Tidy;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

/** Entry point of Tellus Orogeny. */
@Mod(Tellus.MOD_ID)
public final class Tellus {
    public static final String MOD_ID = "tellus_orogeny";
    public static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, MOD_ID);
    public static final DeferredHolder<Feature<?>, CliffVinesFeature> CLIFF_VINES =
            FEATURES.register("cliff_vines", CliffVinesFeature::new);
    public static final DeferredHolder<Feature<?>, RiversideFeature> RIVERSIDE =
            FEATURES.register("riverside", RiversideFeature::new);
    public static final DeferredHolder<Feature<?>, EdgeTreesFeature> EDGE_TREES =
            FEATURES.register("edge_trees", EdgeTreesFeature::new);
    public static final DeferredHolder<Feature<?>, AgedTreeFeature> AGED_TREE =
            FEATURES.register("aged_tree", AgedTreeFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.BogPoolsFeature> BOG_POOLS =
            FEATURES.register("bog_pools", dev.tellus.feature.BogPoolsFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.SeaRocksFeature> SEA_ROCKS =
            FEATURES.register("sea_rocks", dev.tellus.feature.SeaRocksFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.SeaLifeFeature> SEA_LIFE =
            FEATURES.register("sea_life", dev.tellus.feature.SeaLifeFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.PeatPlantsFeature> PEAT_PLANTS =
            FEATURES.register("peat_plants", dev.tellus.feature.PeatPlantsFeature::new);
    public static final DeferredHolder<Feature<?>, OwnTreesFeature> OWN_TREES =
            FEATURES.register("own_trees", OwnTreesFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.SmallThingsFeature> SMALL_THINGS =
            FEATURES.register("small_things", dev.tellus.feature.SmallThingsFeature::new);
    public static final DeferredHolder<Feature<?>, dev.tellus.feature.SmallBuildingsFeature> SMALL_BUILDINGS =
            FEATURES.register("small_buildings", dev.tellus.feature.SmallBuildingsFeature::new);
    public static final DeferredHolder<Feature<?>, DryShrubsFeature> DRY_SHRUBS =
            FEATURES.register("dry_shrubs", DryShrubsFeature::new);

    public static final DeferredRegister<MapCodec<? extends ChunkGenerator>> CHUNK_GENERATORS =
            DeferredRegister.create(Registries.CHUNK_GENERATOR, MOD_ID);
    public static final DeferredHolder<MapCodec<? extends ChunkGenerator>, MapCodec<TellusChunkGenerator>> ENGINE =
            CHUNK_GENERATORS.register("engine", () -> TellusChunkGenerator.CODEC);

    public static final DeferredRegister<MapCodec<? extends BiomeSource>> BIOME_SOURCES =
            DeferredRegister.create(Registries.BIOME_SOURCE, MOD_ID);
    public static final DeferredHolder<MapCodec<? extends BiomeSource>, MapCodec<TellusBiomeSource>> ENGINE_BIOMES =
            BIOME_SOURCES.register("engine", () -> TellusBiomeSource.CODEC);

    public Tellus(IEventBus modBus, net.neoforged.fml.ModContainer mod) {
        dev.tellus.block.Branches.BLOCKS.register(modBus);
        dev.tellus.block.Branches.ITEMS.register(modBus);
        modBus.addListener(dev.tellus.block.Branches::show);
        FEATURES.register(modBus);
        CHUNK_GENERATORS.register(modBus);
        BIOME_SOURCES.register(modBus);
        modBus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(() -> {
            RiverCurrent.addRule();
            PlacePage.addRule();
            dev.tellus.world.LocalWeather.addRule();
        }));
        mod.registerConfig(net.neoforged.fml.config.ModConfig.Type.COMMON, dev.tellus.world.WorldOptions.SPEC);
        if (FMLEnvironment.dist.isClient()) {
            mod.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, dev.tellus.client.Palette.SPEC);
            dev.tellus.client.Palette.screen(mod);
        }
        // (Optional: they do not decide who may join. The branch blocks do: since 0.8.16 both sides need the mod.)
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar("1").optional().playToClient(PlacePage.Page.TYPE, PlacePage.Page.CODEC, (page, context) -> {
                    if (FMLEnvironment.dist.isClient()) dev.tellus.client.PageScreen.open(page);
                }).playToClient(RiverCurrent.Push.TYPE, RiverCurrent.Push.CODEC,
                (push, context) -> {
                    if (FMLEnvironment.dist.isClient()) dev.tellus.client.ClientCurrent.told(push);
                }));
        NeoForge.EVENT_BUS.addListener(RiverCurrent::onEntityTick);
        dev.tellus.world.LocalWeather.listen(NeoForge.EVENT_BUS);
        NeoForge.EVENT_BUS.addListener(PlacePage::onCommands);
        NeoForge.EVENT_BUS.addListener(PlacePage::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(PlacePage::onLeave);
        NeoForge.EVENT_BUS.addListener(PlacePage::onStopped);
        NeoForge.EVENT_BUS.addListener(SpawnFinder::onCreateSpawn);
        NeoForge.EVENT_BUS.addListener(Pregen::onServerStarted);
        NeoForge.EVENT_BUS.addListener(Pregen::onServerTick);
        NeoForge.EVENT_BUS.addListener(Pregen::onServerStopping);
        NeoForge.EVENT_BUS.addListener(Tidy::onServerTick);
        NeoForge.EVENT_BUS.addListener(Tidy::onServerStopped);
        if (net.neoforged.fml.ModList.get().isLoaded("distanthorizons")) farLand();
        LOGGER.info("Tellus Orogeny loaded");
    }

    private static void farLand() {
        try {
            dev.tellus.world.FarLand.listen();
        } catch (LinkageError e) {
            LOGGER.warn("This version of Distant Horizons is not known to Tellus; it builds the distance from chunks", e);
        }
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }
}
