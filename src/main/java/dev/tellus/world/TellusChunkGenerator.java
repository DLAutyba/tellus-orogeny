package dev.tellus.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.tellus.Tellus;
import dev.tellus.engine.Crumbs;
import dev.tellus.engine.Caves;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.Grotto;
import dev.tellus.engine.Hash;
import dev.tellus.engine.Strata;
import dev.tellus.engine.Surface;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.placement.MiscOverworldPlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GrowingPlantHeadBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.NaturalSpawner;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minecraft side of the Tellus engine: turns {@link TerrainEngine} columns into chunk blocks and
 * answers height queries for structures, spawn and LOD mods. All terrain logic lives in the engine.
 */
public final class TellusChunkGenerator extends ChunkGenerator {
    /** Largest pregeneration radius, in chunks. */
    public static final int MAX_PREGEN_RADIUS = 256;

    private static final Codec<EngineSettings.Rivers> RIVERS_CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.optionalFieldOf("width", 1.0).forGetter(EngineSettings.Rivers::width),
            Codec.DOUBLE.optionalFieldOf("brooks", 1.0).forGetter(EngineSettings.Rivers::brooks),
            Codec.DOUBLE.optionalFieldOf("falls", 1.0).forGetter(EngineSettings.Rivers::falls),
            Codec.DOUBLE.optionalFieldOf("fall_height", 1.0).forGetter(EngineSettings.Rivers::fallHeight)
    ).apply(i, EngineSettings.Rivers::new));
    private static final Codec<EngineSettings.Country> COUNTRY_CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.optionalFieldOf("merge", 0.0).forGetter(EngineSettings.Country::merge),
            Codec.DOUBLE.optionalFieldOf("canyons", 1.0).forGetter(EngineSettings.Country::canyons),
            Codec.DOUBLE.optionalFieldOf("scale", 1.0).forGetter(EngineSettings.Country::scale),
            Codec.DOUBLE.optionalFieldOf("fjords", 0.0).forGetter(EngineSettings.Country::fjords)
    ).apply(i, EngineSettings.Country::new));
    public static final Codec<EngineSettings> SETTINGS_CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.optionalFieldOf("plate_size", EngineSettings.unwritten().plateSize()).forGetter(EngineSettings::plateSize),
            Codec.DOUBLE.optionalFieldOf("land_fraction", EngineSettings.unwritten().landFraction()).forGetter(EngineSettings::landFraction),
            Codec.DOUBLE.optionalFieldOf("belt_width", EngineSettings.unwritten().beltWidth()).forGetter(EngineSettings::beltWidth),
            Codec.DOUBLE.optionalFieldOf("mountain_height", EngineSettings.unwritten().mountainHeight()).forGetter(EngineSettings::mountainHeight),
            Codec.DOUBLE.optionalFieldOf("titan_height", EngineSettings.unwritten().titanHeight()).forGetter(EngineSettings::titanHeight),
            Codec.DOUBLE.optionalFieldOf("hill_height", EngineSettings.unwritten().hillHeight()).forGetter(EngineSettings::hillHeight),
            Codec.DOUBLE.optionalFieldOf("plateau_height", EngineSettings.unwritten().plateauHeight()).forGetter(EngineSettings::plateauHeight),
            Codec.DOUBLE.optionalFieldOf("coast_noise", EngineSettings.unwritten().coastNoise()).forGetter(EngineSettings::coastNoise),
            Codec.STRING.xmap(EngineSettings.Room::of, EngineSettings.Room::id).optionalFieldOf("room", EngineSettings.Room.STANDARD).forGetter(EngineSettings::room),
            RIVERS_CODEC.optionalFieldOf("rivers", EngineSettings.Rivers.USUAL).forGetter(EngineSettings::rivers),
            COUNTRY_CODEC.optionalFieldOf("country", EngineSettings.Country.UNWRITTEN).forGetter(EngineSettings::country)
    ).apply(i, EngineSettings::new));

    public static final MapCodec<TellusChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(g -> g.biomeSource),
            SETTINGS_CODEC.optionalFieldOf("settings", EngineSettings.unwritten()).forGetter(g -> g.settings),
            Codec.INT.optionalFieldOf("algorithm_version", TerrainEngine.ALGORITHM_VERSION).forGetter(g -> g.algorithmVersion),
            Codec.intRange(0, MAX_PREGEN_RADIUS).optionalFieldOf("pregen_radius", 0).forGetter(g -> g.pregenRadius)
    ).apply(i, i.stable(TellusChunkGenerator::new)));

    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private static final BlockState GRASS = Blocks.GRASS_BLOCK.defaultBlockState();
    private static final BlockState SAND = Blocks.SAND.defaultBlockState();
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
    private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState SNOW_LAYER = Blocks.SNOW.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    /** Water flowing over an edge (amount 7) and falling water below it. */
    private static final BlockState WATER_FALLING = WATER.setValue(LiquidBlock.LEVEL, 8);
    /** Running water by how full its block is, 1..7. */
    private static final BlockState[] SLIDE = new BlockState[8];

    static {
        for (int i = 1; i < 8; i++) SLIDE[i] = WATER.setValue(LiquidBlock.LEVEL, 8 - i);
    }
    private static final BlockState CLAY = Blocks.CLAY.defaultBlockState();
    private static final BlockState MUD = Blocks.MUD.defaultBlockState();
    private static final BlockState MOSSY = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
    private static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    // (Plain air: moss, azaleas and glowing vines of the game grow in no other, and lush caves stood bare.)
    private static final BlockState CAVE_AIR = Blocks.AIR.defaultBlockState(), FROZEN = Blocks.ICE.defaultBlockState(), LAVA = Blocks.LAVA.defaultBlockState();
    private static final BlockState VINE = Blocks.CAVE_VINES_PLANT.defaultBlockState();
    private static final BlockState VINE_END = Blocks.CAVE_VINES.defaultBlockState().setValue(BlockStateProperties.BERRIES, true).setValue(GrowingPlantHeadBlock.AGE, 25); // (does not grow on)
    /** Blocks by {@link Surface} material id. */
    private static final BlockState COARSE = Blocks.COARSE_DIRT.defaultBlockState();
    private static final BlockState COBBLE = Blocks.COBBLESTONE.defaultBlockState();
    private static final BlockState SEAGRASS = Blocks.SEAGRASS.defaultBlockState();
    private static final BlockState LILY_PAD = Blocks.LILY_PAD.defaultBlockState();
    private static final BlockState TALL_SEAGRASS_LOW = Blocks.TALL_SEAGRASS.defaultBlockState()
            .setValue(net.minecraft.world.level.block.TallSeagrassBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER);
    private static final BlockState TALL_SEAGRASS_HIGH = TALL_SEAGRASS_LOW
            .setValue(net.minecraft.world.level.block.TallSeagrassBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
    private static final BlockState[] BLOCKS = {GRASS, DIRT, SAND, GRAVEL, STONE, SNOW, CLAY, MUD, MOSSY, COARSE, COBBLE,
            Blocks.SANDSTONE.defaultBlockState(), Blocks.RED_SAND.defaultBlockState(), Blocks.PODZOL.defaultBlockState(),
            Blocks.PACKED_ICE.defaultBlockState(), Blocks.ANDESITE.defaultBlockState(), Blocks.GRANITE.defaultBlockState(),
            Blocks.DIORITE.defaultBlockState(), Blocks.CALCITE.defaultBlockState(), Blocks.TUFF.defaultBlockState(),
            Blocks.TERRACOTTA.defaultBlockState(), Blocks.ORANGE_TERRACOTTA.defaultBlockState(),
            Blocks.YELLOW_TERRACOTTA.defaultBlockState(), Blocks.WHITE_TERRACOTTA.defaultBlockState(),
            Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(), Blocks.RED_TERRACOTTA.defaultBlockState(),
            Blocks.BROWN_TERRACOTTA.defaultBlockState(), Blocks.MOSS_BLOCK.defaultBlockState(),
            Blocks.ROOTED_DIRT.defaultBlockState(), Blocks.PACKED_MUD.defaultBlockState(), Blocks.BASALT.defaultBlockState(),
            Blocks.SMOOTH_BASALT.defaultBlockState(), Blocks.MAGMA_BLOCK.defaultBlockState(), Blocks.LAVA.defaultBlockState(),
            Blocks.DEEPSLATE.defaultBlockState()};

    /** The block for a number of {@link Surface}. */
    static BlockState block(int number) {
        return BLOCKS[number];
    }

    private final EngineSettings settings;
    private final int algorithmVersion;
    /** Chunks around spawn to generate when the world first starts (0: none). Shapes nothing. */
    private final int pregenRadius;
    /** One engine per world seed. The seed is read from the world's RandomState. */
    private final Map<Long, TerrainEngine> engines = new ConcurrentHashMap<>();
    /** See {@link RiverCurrent}. */
    final RiverCurrent.Fields currents = new RiverCurrent.Fields();
    final LocalWeather.Sky sky = new LocalWeather.Sky();
    /** (One for all generators: the game's threads live on after a world is closed, and each kept a piece of every world.) */
    private static final ThreadLocal<TerrainEngine.Column> scratch = ThreadLocal.withInitial(TerrainEngine.Column::new);
    /** The engine that was asked for last: this is asked for every plant. */
    private volatile Bound bound;

    private record Bound(RandomState random, TerrainEngine engine) {}

    private final ChunkEdges edges = new ChunkEdges();

    public TellusChunkGenerator(BiomeSource biomeSource, EngineSettings settings, int algorithmVersion, int pregenRadius) {
        super(biomeSource, TellusChunkGenerator::features);
        this.settings = settings;
        this.algorithmVersion = algorithmVersion;
        this.pregenRadius = pregenRadius;
        if (algorithmVersion > TerrainEngine.ALGORITHM_VERSION) {
            throw new IllegalStateException("This world was made by a newer Tellus Orogeny (terrain algorithm v"
                    + algorithmVersion + "); this version knows up to v" + TerrainEngine.ALGORITHM_VERSION
                    + ". Update the mod to open it.");
        }
    }

    public EngineSettings settings() {
        return settings;
    }

    public int pregenRadius() {
        return pregenRadius;
    }

    /** The same generator with other settings: for a new world, made by the settings screen. */
    public TellusChunkGenerator with(EngineSettings settings, int pregenRadius) {
        return new TellusChunkGenerator(biomeSource, settings, TerrainEngine.ALGORITHM_VERSION, pregenRadius);
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    /** How wet a place is, 0 desert .. 1 rain forest, with what rivers and lakes add: for the plants. */
    public double humidity(WorldGenLevel level, int x, int z) {
        TerrainEngine.Column c = scratch.get();
        TerrainEngine engine = engine(level.getLevel().getChunkSource().randomState());
        engine.sampleFar(x, z, c);
        engine.biome(x, z, c);
        return c.humidity;
    }

    /** Whether the water there is a lake and no river. */
    public boolean lake(WorldGenLevel level, int x, int z) {
        TerrainEngine.Column c = scratch.get();
        engine(level.getLevel().getChunkSource().randomState()).sample(x, z, c);
        return c.lake;
    }

    /** Which way the wind blows there (see {@link TerrainEngine#windAngle}). */
    public double wind(WorldGenLevel level, int x, int z) {
        return engine(level.getLevel().getChunkSource().randomState()).windAngle(x, z);
    }

    public TerrainEngine engine(RandomState random) {
        Bound last = bound;
        if (last != null && last.random == random) {
            if (biomeSource instanceof TellusBiomeSource own) own.bind(last.engine);
            return last.engine;
        }
        // Every world seed gives a different RandomState; derive a stable engine seed from it.
        long seed = random.getOrCreateRandomFactory(ResourceLocation.parse(EngineSeed.NAME)).at(0, 0, 0).nextLong();
        TerrainEngine engine = engines.computeIfAbsent(seed, s -> {
            Tellus.LOGGER.info("Tellus engine seed {}", s);
            return new TerrainEngine(s, settings);
        });
        if (biomeSource instanceof TellusBiomeSource own) own.bind(engine);
        bound = new Bound(random, engine);
        return engine;
    }

    /** Lets go of what the engine remembers: of the places nobody was at for some minutes, or of everything. */
    void tidy(boolean everything) {
        for (TerrainEngine engine : engines.values()) {
            if (everything) {
                engine.release();
                sky.clear();
            }
            if (everything || engine.tidy(4)) {
                currents.clear();
                edges.clear();
            }
        }
        // (What is made from the biomes of a world points back at them, so it never went away by itself: every world opened in one game stayed in memory.)
        if (everything) {
            FEATURES.clear();
            MADE.clear();
            QUICK.clear();
            bound = null;
            engines.clear();
        }
    }

    @Override
    public void createStructures(net.minecraft.core.RegistryAccess registries,
                                 net.minecraft.world.level.chunk.ChunkGeneratorStructureState state,
                                 StructureManager structures, ChunkAccess chunk,
                                 net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates) {
        TerrainEngine engine = engine(state.randomState()); // biomes come from the engine: bind it before structures look
        super.createStructures(registries, state, structures, chunk, templates);
        StructureGround.keepDry(chunk, engine, (structure, pos) -> structure.generate(registries, this, biomeSource, state.randomState(), templates,
                state.getLevelSeed(), pos, 0, chunk, structure.biomes()::contains));
    }

    /** By the biome's own settings; the values hold no reference to their keys. */
    private static final Map<BiomeGenerationSettings, BiomeGenerationSettings> FEATURES = Collections.synchronizedMap(new WeakHashMap<>());
    /** Ores with {@link OreReach}, trees and cane with {@link ShoreRoom}, one and the same for all biomes: the game sorts features by what they equal. */
    private static final Map<PlacedFeature, Holder<PlacedFeature>> MADE = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<ResourceKey<PlacedFeature>> LEFT_OUT = Set.of(MiscOverworldPlacements.DISK_SAND,
            MiscOverworldPlacements.DISK_CLAY, MiscOverworldPlacements.DISK_GRAVEL, MiscOverworldPlacements.LAKE_LAVA_SURFACE,
            // (A pool of lava hung on a green slope, and pockets of soil were brown blots in bare cliffs.)
            net.minecraft.data.worldgen.placement.OrePlacements.ORE_DIRT);

    private static final Set<ResourceKey<PlacedFeature>> LAVA_BELOW = Set.of(MiscOverworldPlacements.SPRING_LAVA,
            MiscOverworldPlacements.SPRING_LAVA_FROZEN, MiscOverworldPlacements.LAKE_LAVA_UNDERGROUND);

    /** The game's own feature behind one that is altered here, which has no name. */
    static PlacedFeature original(PlacedFeature made) {
        synchronized (MADE) {
            for (Map.Entry<PlacedFeature, Holder<PlacedFeature>> e : MADE.entrySet()) if (e.getValue().value() == made) return e.getKey();
        }
        return made;
    }

    /**
     * What a biome grows, without the game's round patches of sand, gravel and clay: they are made
     * for wide rivers, and around a brook they lay on the meadow. Tellus makes its own river and
     * lake beds. (The sea floor keeps them.) The game's springs stay in the caves, see {@link DeepSpring}. Trees keep away from the water, except in swamps.
     */
    private static BiomeGenerationSettings features(Holder<Biome> biome) {
        BiomeGenerationSettings own = biome.value().getGenerationSettings();
        BiomeGenerationSettings made = FEATURES.get(own);
        if (made != null) return made;
        boolean ocean = biome.is(BiomeTags.IS_OCEAN), swamp = biome.is(net.minecraft.world.level.biome.Biomes.SWAMP) || biome.is(ResourceKey.create(net.minecraft.core.registries.Registries.BIOME, dev.tellus.Tellus.id("wet_meadow"))) || biome.is(net.minecraft.world.level.biome.Biomes.MANGROVE_SWAMP);
        // (The game has emeralds only in the mountains; here a few lie everywhere. Last of their step in every land, so that the order stays one.)
        Holder<PlacedFeature> emerald = emeralds(biome, own);
        return FEATURES.computeIfAbsent(own, all -> {
            BiomeGenerationSettings.PlainBuilder b = new BiomeGenerationSettings.PlainBuilder();
            for (GenerationStep.Carving step : all.getCarvingStages()) all.getCarvers(step).forEach(c -> b.addCarver(step, c));
            for (int step = 0; step < all.features().size(); step++) {
                for (Holder<PlacedFeature> f : all.features().get(step)) {
                    if (ocean || f.unwrapKey().filter(LEFT_OUT::contains).isEmpty()) {
                        b.addFeature(step, quick(OreReach.isOre(f.value()) ? MADE.computeIfAbsent(f.value(), OreReach::on)
                                : SeaLight.isPlant(f.value()) ? MADE.computeIfAbsent(f.value(), SeaLight::on)
                                : DeepGeode.isGeode(f.value()) ? MADE.computeIfAbsent(f.value(), DeepGeode::on)
                                : f.is(MiscOverworldPlacements.SPRING_WATER) ? MADE.computeIfAbsent(f.value(), DeepSpring::water)
                                : f.unwrapKey().filter(LAVA_BELOW::contains).isPresent() ? MADE.computeIfAbsent(f.value(), DeepSpring::lava)
                                : f.is(net.minecraft.data.worldgen.placement.CavePlacements.LARGE_DRIPSTONE) ? MADE.computeIfAbsent(f.value(), DeepSpring::pillar)
                            : f.is(net.minecraft.data.worldgen.placement.CavePlacements.SCULK_PATCH_DEEP_DARK) ? MADE.computeIfAbsent(f.value(), TellusChunkGenerator::lessSculk)
                                : f.is(net.minecraft.data.worldgen.placement.AquaticPlacements.WARM_OCEAN_VEGETATION) ? MADE.computeIfAbsent(f.value(), TellusChunkGenerator::fewCorals)
                                : ShoreRoom.isCane(f) ? MADE.computeIfAbsent(f.value(), ShoreRoom::cane)
                                : ShoreRoom.isTree(f.value()) ? MADE.computeIfAbsent(f.value(), swamp ? ShoreRoom::swampTree : ShoreRoom::tree) : f));
                    }
                }
                if (emerald != null && step == GenerationStep.Decoration.UNDERGROUND_ORES.ordinal()) b.addFeature(step, quick(emerald));
            }
            return b.build();
        });
    }

    private static final Map<PlacedFeature, Holder<PlacedFeature>> QUICK = Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    private static Holder<PlacedFeature> quick(Holder<PlacedFeature> f) {
        return QuickBiome.fits(f.value()) ? QUICK.computeIfAbsent(f.value(), QuickBiome::on) : f;
    }

    private static volatile Holder<PlacedFeature> fewEmeralds;

    /** A few emeralds for a land without any; null if it has them or is not of the ordinary world. */
    private static Holder<PlacedFeature> emeralds(Holder<Biome> biome, BiomeGenerationSettings own) {
        boolean ores = false;
        for (var step : own.features()) {
            for (Holder<PlacedFeature> f : step) {
                if (f.is(net.minecraft.data.worldgen.placement.OrePlacements.ORE_EMERALD)) return null;
                ores |= f.is(net.minecraft.data.worldgen.placement.OrePlacements.ORE_DIAMOND);
            }
        }
        if (!ores) return null;
        Holder<PlacedFeature> made = fewEmeralds;
        if (made != null) return made;
        synchronized (MADE) {
            if (fewEmeralds != null) return fewEmeralds;
            var ore = new net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration(List.of(
                    net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration.target(new net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest(net.minecraft.tags.BlockTags.STONE_ORE_REPLACEABLES), net.minecraft.world.level.block.Blocks.EMERALD_ORE.defaultBlockState()),
                    net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration.target(new net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest(net.minecraft.tags.BlockTags.DEEPSLATE_ORE_REPLACEABLES), net.minecraft.world.level.block.Blocks.DEEPSLATE_EMERALD_ORE.defaultBlockState())), 3);
            var plain = new PlacedFeature(Holder.direct(new net.minecraft.world.level.levelgen.feature.ConfiguredFeature<>(net.minecraft.world.level.levelgen.feature.Feature.ORE, ore)), List.of(
                    net.minecraft.world.level.levelgen.placement.CountPlacement.of(3), net.minecraft.world.level.levelgen.placement.InSquarePlacement.spread(),
                    net.minecraft.world.level.levelgen.placement.HeightRangePlacement.uniform(net.minecraft.world.level.levelgen.VerticalAnchor.absolute(-40), net.minecraft.world.level.levelgen.VerticalAnchor.absolute(200)),
                    net.minecraft.world.level.levelgen.placement.BiomeFilter.biome()));
            return fewEmeralds = OreReach.on(plain);
        }
    }

    /** A quarter of the game's single corals: the reefs are our own, see SeaLifeFeature, and these filled the channels of sand between them. */
    private static Holder<PlacedFeature> fewCorals(PlacedFeature p) {
        List<net.minecraft.world.level.levelgen.placement.PlacementModifier> steps = new java.util.ArrayList<>(p.placement());
        steps.add(0, net.minecraft.world.level.levelgen.placement.RarityFilter.onAverageOnceEvery(4));
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    /** A third of the game's sculk: its many tries are meant for caves with far less open wall, and calm rock is wanted between the patches. */
    private static Holder<PlacedFeature> lessSculk(PlacedFeature p) {
        List<net.minecraft.world.level.levelgen.placement.PlacementModifier> steps = new java.util.ArrayList<>(p.placement());
        steps.add(Math.min(1, steps.size()), net.minecraft.world.level.levelgen.placement.RarityFilter.onAverageOnceEvery(3));
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    /** Cells of the caves of one chunk, always left empty. */
    private static final ThreadLocal<byte[]> CELLS = new ThreadLocal<>();

    /** Cuts the {@link Caves} of a chunk. {@code rivers}: where a river goes through a hill, which counts as water above. */
    private static void caves(ChunkAccess chunk, TerrainEngine engine, StructureManager structures, double[] h, int[] water, int[][] rivers, Heightmap ocean, Heightmap surface, TerrainEngine.Column col) {
        int minY = chunk.getMinBuildHeight(), size = 256 * chunk.getHeight();
        byte[] cells = CELLS.get();
        if (cells == null || cells.length < size) CELLS.set(cells = new byte[size]);
        double[] ground = h;
        if (rivers != null) {
            ground = h.clone();
            water = water.clone();
            for (int q = 0; q < 256; q++) {
                if (rivers[q] == null) continue;
                int k = (q / 16 + 1) * 18 + q % 16 + 1;
                ground[k] = rivers[q][0];
                water[k] = Math.max(rivers[q][1], rivers[q][0] + 1);
            }
        }
        ChunkPos pos = chunk.getPos();
        float[] rim = new float[256];
        List<float[]> wet = new java.util.ArrayList<>();
        int[] range = engine.caves().cut(pos.getMinBlockX(), pos.getMinBlockZ(), minY, ground, water, StructureGround.solid(structures, pos), cells, rim, wet, col);
        if (range == null) range = new int[]{Integer.MAX_VALUE, Integer.MIN_VALUE};
        StructureGround.hall(structures, pos, minY, ground, cells, range);
        if (range[0] > range[1]) return;
        // (Asked at the corners, which neighbouring chunks share, so that ice and basalt do not end in a straight line.)
        double[] warmth = new double[4], volcano = new double[4], shore = new double[4], salt = new double[4];
        int[] biome = new int[4];
        double green = 0;
        for (int q = 0; q < 4; q++) {
            float[] corner = engine.caves().corner(pos.x + q % 2, pos.z + q / 2, col);
            warmth[q] = corner[0];
            volcano[q] = corner[1];
            biome[q] = (int) corner[3];
            shore[q] = corner[4];
            salt[q] = corner[5];
            green += corner[2] / 4;
        }
        CaveDress dress = new CaveDress(chunk, cells, warmth, volcano, shore, salt, biome, wet);
        boolean[] open = new boolean[256], airy = new boolean[256];
        for (int y = range[1]; y >= range[0]; y--) {
            for (int q = 0, at = (y - minY) * 256; q < 256; q++, at++) {
                byte what = cells[at];
                boolean above = open[q];
                open[q] = what != Caves.ROCK && what != Caves.KEPT;
                if (what == Caves.ROCK) continue;
                cells[at] = Caves.ROCK;
                if (what == Caves.KEPT) continue;
                int lx = q % 16, lz = q / 16;
                boolean falls = what >= Caves.FALL, runs = what > Caves.RUN, hotRun = what > Caves.HOT_RUN && what != Caves.FALL, wetCell = what == Caves.WATER || runs && !hotRun;
                setBlock(chunk, lx, y, lz, hotRun ? LAVA.setValue(LiquidBlock.LEVEL, falls ? 8 : 8 - (what - Caves.HOT_RUN)) : falls ? WATER_FALLING : runs ? SLIDE[what - Caves.RUN] : wetCell ? WATER : what == Caves.LAVA ? LAVA : CAVE_AIR);
                if (ocean.getFirstAvailable(lx, lz) == y + 1) {
                    ocean.update(lx, y, lz, CAVE_AIR);
                    if (!wetCell) surface.update(lx, y, lz, CAVE_AIR);
                }
                if (what == Caves.LAVA && airy[q]) dress.crust(lx, y, lz);
                if (wetCell) {
                    if (y > minY && (cells[at - 256] == Caves.ROCK || cells[at - 256] == Caves.KEPT)) dress.bed(lx, y - 1, lz, (int) ground[(lz + 1) * 18 + lx + 1] - y);
                    if (what == Caves.WATER && airy[q] && dress.freezes(lx, y, lz, (int) ground[(lz + 1) * 18 + lx + 1] - y)) setBlock(chunk, lx, y, lz, FROZEN);
                }
                airy[q] = what == Caves.AIR;
                if (what == Caves.CRYSTAL) {
                    dress.gems(lx, y, lz);
                    continue;
                }
                if (what != Caves.AIR) continue;
                boolean down = y > minY && (cells[at - 256] == Caves.ROCK || cells[at - 256] == Caves.KEPT);
                // (The rock that holds a pool is a floor like any other.)
                for (int d = 1; down && d < 3 && at >= 256 * d; d++) if (cells[at - 256 * d] == Caves.KEPT) cells[at - 256 * d] = Caves.ROCK;
                boolean side = lx > 0 && cells[at - 1] == Caves.ROCK || lx < 15 && cells[at + 1] == Caves.ROCK || lz > 0 && cells[at - 16] == Caves.ROCK || lz < 15 && cells[at + 16] == Caves.ROCK;
                if (above && !down && !side) continue;
                int depth = (int) ground[(lz + 1) * 18 + lx + 1] - y, country = engine.caves().country(pos.getMinBlockX() + lx, y, pos.getMinBlockZ() + lz, green);
                dress.walls(lx, y, lz, depth, country);
                if (!above) dress.roof(lx, y + 1, lz, depth, country);
                if (down) dress.floor(lx, y - 1, lz, depth, country);
            }
        }
        dress.threads();
        dress.rims(rim, ground, water);
    }

    @Override
    public CompletableFuture<ChunkAccess> createBiomes(RandomState random, Blender blender, StructureManager structures, ChunkAccess chunk) {
        engine(random);
        return super.createBiomes(random, blender, structures, chunk);
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk) {
        // Like vanilla: fill on the background pool (all cores) and hold the section locks meanwhile.
        return CompletableFuture.supplyAsync(Util.wrapThreadWithTaskName("tellus_fill", () -> {
            // (A copy: doFill puts whole sections of stone in place of the empty ones locked here.)
            LevelChunkSection[] sections = chunk.getSections().clone();
            for (LevelChunkSection section : sections) section.acquire();
            try {
                return doFill(random, structures, chunk);
            } finally {
                for (LevelChunkSection section : sections) section.release();
            }
        }), Util.backgroundExecutor());
    }

    /** Single pieces of a ledge over a hollow, with nothing beside them that would hold them, have fallen down. */
    private static void dropLoose(double[] h, double[] wall) {
        for (int q = 0; q < 256; q++) {
            double face = wall[3 * q], plain = wall[3 * q + 1], fold = wall[3 * q + 2];
            if (face <= 0) continue;
            int k = (q / 16 + 1) * 18 + q % 16 + 1, top = (int) Math.floor(h[k]), low = (int) (plain - face) - 1, y = top - 1;
            while (y > low && !Strata.hollow(y, plain, face, fold)) y--;
            if (y <= low || Math.max(Math.max(h[k - 1], h[k + 1]), Math.max(h[k - 18], h[k + 18])) >= y + 1) continue;
            while (y > low && Strata.hollow(y, plain, face, fold)) y--;
            h[k] = y + 0.5;
        }
    }

    private ChunkAccess doFill(RandomState random, StructureManager structures, ChunkAccess chunk) {
        TerrainEngine engine = engine(random);
        TerrainEngine.Column col = scratch.get();
        ChunkPos pos = chunk.getPos();
        int bx = pos.getMinBlockX(), bz = pos.getMinBlockZ();

        // The chunk plus a 1-block border: slopes, and water next door (falls, rapids, banks).
        double[] h = new double[18 * 18];
        int[] water = new int[18 * 18];
        short[] slide = new short[18 * 18];
        byte[] kind = new byte[18 * 18]; // 0 land or sea, 1 stream, 2 big river, 3 lake, 4 delta
        boolean[] beach = new boolean[18 * 18];
        double[] wall = new double[3 * 256]; // of walls: how far their layers stand out, the ground without them, how they lie
        byte[] biome = new byte[18 * 18];
        float[] green = new float[256];
        int[][] caves = null; // where a river goes through a hill: see TerrainEngine.Column#caveFloor
        boolean[] rush = new boolean[256]; // right by a waterfall
        List<int[]> hollows = null; // behind waterfalls: see TerrainEngine.Column#hollowFloor
        List<int[]> spouts = null; // springs: column and y, see TerrainEngine.Column#spout
        for (int dz = -1; dz <= 16; dz++) {
            for (int dx = -1; dx <= 16; dx++) {
                int k = (dz + 1) * 18 + dx + 1;
                if ((dx < 0 || dz < 0 || dx > 15 || dz > 15) && edges.take(engine, bx + dx, bz + dz, k, h, water, slide, kind, beach)) continue;
                engine.sample(bx + dx, bz + dz, col);
                h[k] = col.height;
                water[k] = col.caveTop != 0 && col.caveWater > col.caveFloor ? col.caveWater : col.waterTop;
                slide[k] = Surface.running(col);
                kind[k] = Surface.kind(col);
                beach[k] = Surface.isBeach(col);
                if (dx >= 0 && dz >= 0 && dx < 16 && dz < 16) {
                    if (col.caveTop != 0) (caves == null ? caves = new int[256][] : caves)[dz * 16 + dx] = new int[]{col.caveFloor, col.caveWater, col.caveTop, col.caveSlide, col.caveSoil, col.caveIn};
                    rush[dz * 16 + dx] = col.rush;
                    if (col.hollowTop != 0) (hollows == null ? hollows = new java.util.ArrayList<>() : hollows).add(new int[]{dx, dz, col.hollowFloor, col.hollowTop, engine.temperatureAt(col) > 2 ? 1 : 0});
                    if (col.spout != 0) (spouts == null ? spouts = new java.util.ArrayList<>() : spouts).add(new int[]{dx, dz, col.spout});
                    engine.biome(bx + dx, bz + dz, col);
                    biome[k] = (byte) col.country;
                    green[dz * 16 + dx] = (float) col.green;
                    int q = 3 * (dz * 16 + dx);
                    wall[q] = col.face;
                    wall[q + 1] = col.plain;
                    wall[q + 2] = col.fold;
                }
            }
        }
        edges.keep(engine, pos.x, pos.z, h, water, slide, kind, beach);
        dropLoose(h, wall);
        Crumbs.clear(h, water, kind, 19, 18);
        engine.sample(bx + 8, bz + 8, col);
        List<Grotto> grottoes = engine.grottoes(bx, bz, bx + 15, bz + 15, col);
        Grotto.Cut cut = grottoes.isEmpty() ? null : new Grotto.Cut();
        StructureGround.level(structures, pos, h, water);

        Heightmap ocean = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int minY = chunk.getMinBuildHeight();
        int sea = EngineSettings.SEA_LEVEL;
        Surface.Result[] columns = new Surface.Result[256];
        double belts = engine.usual(EngineSettings.SEA_LEVEL + 1) - EngineSettings.SEA_LEVEL;
        int lowest = Integer.MAX_VALUE;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                Surface.Result res = columns[lz * 16 + lx] = new Surface.Result();
                res.green = green[lz * 16 + lx];
                res.belts = belts;
                Surface.decide(h, water, slide, kind, beach, biome, (lz + 1) * 18 + lx + 1, 18, bx + lx, bz + lz, res);
                lowest = Math.min(lowest, res.top);
            }
        }
        int filled = fillStone(chunk, lowest);

        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                Surface.Result res = columns[lz * 16 + lx];
                int top = res.top, waterTop = res.waterTop, pour = res.pour;
                long rnd = res.rnd;
                BlockState topBlock = BLOCKS[res.topBlock];

                int bedrockTop = minY + (int) ((rnd >>> 8) % 4);
                for (int y = minY; y <= Math.min(bedrockTop, top); y++) setBlock(chunk, lx, y, lz, BEDROCK);
                // Plain stone is there already up to filled: only what differs from it is set.
                int layers = top - res.layers();
                double border = slateBorder(bx + lx, bz + lz);
                for (int y = Math.max(bedrockTop + 1, (int) Math.floor(Math.min(0, border - SPOTS))), up = Math.min(Math.min(filled, layers + 1) - 1, (int) Math.ceil(Math.max(0, border + SPOTS))); y <= up; y++) {
                    boolean slate = slate(border, bx + lx, y, bz + lz);
                    if (slate != y < 0) setBlock(chunk, lx, y, lz, slate ? DEEPSLATE : STONE);
                }
                for (int y = Math.max(bedrockTop + 1, Math.min(filled, layers + 1)); y <= top; y++) {
                    BlockState plain = slate(border, bx + lx, y, bz + lz) ? DEEPSLATE : STONE, state;
                    if (y == top) state = topBlock;
                    else if (y <= layers) state = plain;
                    else {
                        int m = Surface.below(res, bx + lx, bz + lz, y);
                        state = m == Surface.STONE ? plain : BLOCKS[m];
                    }
                    if (y >= filled || state != (y < 0 ? DEEPSLATE : STONE)) setBlock(chunk, lx, y, lz, state);
                }
                int w = 3 * (lz * 16 + lx);
                if (wall[w] > 0 && !res.cliff() && waterTop <= top) {
                    // Under a ledge of hard rock the soft one has crumbled away.
                    int wet = fallsBeside(h, water, (lz + 1) * 18 + lx + 1);
                    for (int y = top - 1, end = Math.max(wet, (int) (wall[w + 1] - wall[w]) - 1); y > end; y--) {
                        if (Strata.hollow(y, wall[w + 1], wall[w], wall[w + 2])) setBlock(chunk, lx, y, lz, AIR);
                    }
                }
                if (waterTop <= top && rush[lz * 16 + lx]) crumble(chunk, h, water, (lz + 1) * 18 + lx + 1, top, bx + lx, lx, bz + lz, lz);
                if (caves != null && caves[lz * 16 + lx] != null) {
                    int[] c = caves[lz * 16 + lx];
                    setBlock(chunk, lx, c[0], lz, BLOCKS[c[4]]);
                    for (int y = c[0] + 1; y <= Math.min(c[2], top - 2); y++) setBlock(chunk, lx, y, lz, y > c[1] ? AIR : y == c[1] && c[3] < 8 ? SLIDE[c[3]] : y == c[1] - 1 && c[3] < 8 ? WATER_FALLING : WATER);
                    if (c[2] < top - 1) {
                        setBlock(chunk, lx, c[2] + 1, lz, STONE); // no gravel or sand hanging in the roof
                        CaveGrowth.dress(chunk, lx, lz, c[0], c[1], c[2], c[5], biome[(lz + 1) * 18 + lx + 1]);
                    }
                }
                if (cut != null && waterTop <= top) {
                    for (Grotto g : grottoes) {
                        if (!g.cut(bx + lx, bz + lz, top, cut)) continue;
                        BlockState soil = BLOCKS[cut.soil];
                        setBlock(chunk, lx, cut.floor, lz, soil);
                        for (int y = cut.floor + 1; y <= cut.ceiling; y++) setBlock(chunk, lx, y, lz, y <= cut.water ? WATER : AIR);
                        if (cut.ceiling >= top) {
                            top = cut.floor;
                            topBlock = soil;
                            waterTop = Math.max(waterTop, cut.water);
                        } else if (cut.ceiling + 1 < top) {
                            setBlock(chunk, lx, cut.ceiling + 1, lz, STONE); // no gravel or sand hanging in the roof
                            CaveGrowth.dress(chunk, lx, lz, cut.floor, cut.water, cut.ceiling, cut.in, biome[(lz + 1) * 18 + lx + 1]);
                        }
                    }
                }
                ocean.update(lx, top, lz, topBlock);
                surface.update(lx, top, lz, topBlock);
                for (int y = top + 1; y <= waterTop; y++) {
                    setBlock(chunk, lx, y, lz, WATER);
                }
                if (top + 1 <= waterTop) surface.update(lx, waterTop, lz, WATER);
                if (res.slide < 8 && waterTop == res.waterTop && top + 1 <= waterTop) {
                    // The river comes down to its next level little by little. Falling water under it: over still
                    // water the slide would turn into still water itself as soon as something touched it.
                    setBlock(chunk, lx, waterTop, lz, SLIDE[res.slide]);
                    if (top + 2 <= waterTop) setBlock(chunk, lx, waterTop - 1, lz, WATER_FALLING);
                }
                if (res.apron > 0 && waterTop == res.waterTop && top + 1 <= waterTop) {
                    setBlock(chunk, lx, waterTop, lz, WATER_FALLING);
                    setBlock(chunk, lx, waterTop + 1, lz, SLIDE[res.apron]);
                    surface.update(lx, waterTop + 1, lz, SLIDE[res.apron]);
                }
                if (res.plant == Surface.TALL_SEAGRASS && top + 2 <= waterTop) {
                    setBlock(chunk, lx, top + 1, lz, TALL_SEAGRASS_LOW);
                    setBlock(chunk, lx, top + 2, lz, TALL_SEAGRASS_HIGH);
                } else if (res.plant == Surface.LILY_PAD && res.apron == 0 && top + 1 <= waterTop) {
                    setBlock(chunk, lx, waterTop + 1, lz, LILY_PAD);
                    surface.update(lx, waterTop + 1, lz, LILY_PAD);
                } else if (res.plant != Surface.NO_PLANT && top + 1 <= waterTop) {
                    setBlock(chunk, lx, top + 1, lz, SEAGRASS);
                }
                if (pour > waterTop) {
                    // What the water would do on its own, placed now so it is there from the start
                    // (and in LOD mods): falling water down to the pool, flowing water on the edge.
                    for (int y = waterTop + 1; y < pour; y++) setBlock(chunk, lx, y, lz, WATER_FALLING);
                    setBlock(chunk, lx, pour, lz, SLIDE[res.edge]);
                    surface.update(lx, pour, lz, SLIDE[res.edge]);
                    // (Nothing for the game to check here: it only let the water run on over ground where it does not belong.)
                }
            }
        }
        caves(chunk, engine, structures, h, water, caves, ocean, surface, col);
        if (hollows != null) {
            for (int[] c : hollows) hollow(chunk, h, water, c);
            for (int[] c : hollows) light(chunk, c, bx + c[0], bz + c[1]);
        }
        if (spouts != null) {
            for (int[] s : spouts) spring(chunk, columns[s[1] * 16 + s[0]], s[0], s[1], s[2], surface);
        }
        return chunk;
    }

    /** The highest water around a column of rock: below it nothing is hollowed out, or a waterfall would run into the hole. */
    private static int fallsBeside(double[] h, int[] water, int k) {
        int wet = Integer.MIN_VALUE + 2;
        for (int dz = -18; dz <= 18; dz += 18) for (int dx = -1; dx <= 1; dx++) if (water[k + dz + dx] > Math.floor(h[k + dz + dx])) wet = Math.max(wet, water[k + dz + dx]);
        return wet;
    }

    /** The rock beside a waterfall has pockets where blocks have broken out of it; never behind water. */
    private static void crumble(ChunkAccess chunk, double[] h, int[] water, int k, int top, int x, int lx, int z, int lz) {
        int low = Integer.MAX_VALUE;
        for (int m : AROUND) low = Math.min(low, Math.max(water[k + m], (int) Math.floor(h[k + m])));
        if (top - low < 4) return;
        for (int y = Math.max(low, fallsBeside(h, water, k)) + 2; y < top - 1; y++) if (Strata.pocket(x, y, z)) setBlock(chunk, lx, y, lz, AIR);
    }

    private static final int[] AROUND = {1, -1, 18, -18};

    /** Takes the rock out behind a waterfall. (Not where water beside it would run in.) */
    private static void hollow(ChunkAccess chunk, double[] h, int[] water, int[] c) {
        int k = (c[1] + 1) * 18 + c[0] + 1;
        for (int m : AROUND) if (water[k + m] > c[2] && water[k + m] > Math.floor(h[k + m]) && Math.floor(h[k + m]) <= c[3]) return;
        setBlock(chunk, c[0], c[2], c[1], (c[0] * 7 + c[1] * 3 & 3) == 0 ? MOSSY : STONE);
        for (int y = c[2] + 1; y <= c[3]; y++) setBlock(chunk, c[0], y, c[1], AIR);
    }

    /** Something that glows behind a waterfall, where it is dark: vines with berries from the roof where it is not too cold, lichen on the rock. */
    private static void light(ChunkAccess chunk, int[] c, int x, int z) {
        long s = Hash.mix(x * 341873128712L ^ z * 132897987541L);
        double r = Hash.unit(s);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        if (!chunk.getBlockState(at.set(x, c[3], z)).isAir()) return;
        if (r < 0.4 && c[4] == 1 && c[3] - c[2] >= 4 && chunk.getBlockState(at.set(x, c[3] + 1, z)).is(BlockTags.BASE_STONE_OVERWORLD)) {
            int end = c[3] - (int) (Hash.unit(Hash.mix(s + 1)) * Math.min(4, c[3] - c[2] - 2.5));
            for (int y = c[3]; y > end; y--) setBlock(chunk, c[0], y, c[1], VINE.setValue(BlockStateProperties.BERRIES, Hash.unit(Hash.mix(s + y)) < 0.5));
            setBlock(chunk, c[0], end, c[1], VINE_END);
        } else if (r < 0.8) {
            int y = c[2] + 1 + (int) (Hash.unit(Hash.mix(s + 2)) * (c[3] - c[2]));
            for (Direction d : Direction.Plane.HORIZONTAL) {
                int nx = c[0] + d.getStepX(), nz = c[1] + d.getStepZ();
                if ((nx | nz) < 0 || nx > 15 || nz > 15 || !chunk.getBlockState(at.set(x + d.getStepX(), y, z + d.getStepZ())).is(BlockTags.BASE_STONE_OVERWORLD)) continue;
                setBlock(chunk, c[0], y, c[1], Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(d), true));
                return;
            }
        }
    }

    /** The water of a spring in its rock (y), or on its way from there down to the pond (-y). */
    private static void spring(ChunkAccess chunk, Surface.Result r, int lx, int lz, int y, Heightmap surface) {
        if (y > 0) {
            if (r.top > y) setBlock(chunk, lx, y, lz, WATER);
            return;
        }
        for (int q = Math.max(r.top, r.waterTop) + 1; q < -y; q++) setBlock(chunk, lx, q, lz, WATER_FALLING);
        if (Math.max(r.top, r.waterTop) < -y) {
            setBlock(chunk, lx, -y, lz, SLIDE[7]);
            surface.update(lx, -y, lz, SLIDE[7]);
        }
    }

    private static final dev.tellus.engine.Noise SLATE = new dev.tellus.engine.Noise(0x51A7EL);
    /** So far from their border stone and deepslate lie in each other in spots. */
    private static final int SPOTS = 8;

    /** Up to which height there is deepslate: no level line, but hills and tongues, some seventeen blocks up and down. */
    private static double slateBorder(int x, int z) {
        return 1 + 9 * SLATE.sample(x / 74.0, z / 74.0) + 5 * SLATE.sample(x / 25.0 + 90, z / 25.0) + 2.5 * SLATE.sample(x / 8.0, z / 8.0 + 90);
    }

    private static boolean slate(double border, int x, int y, int z) {
        double off = border - y;
        if (off > SPOTS || off < -SPOTS) return off > 0;
        return off > 0 != SLATE.sample(x / 9.0 + 0.12 * y + 300, z / 9.0 - 0.11 * y) > 0.5 + 0.05 * Math.abs(off);
    }

    /**
     * Puts ready sections of plain stone wherever the whole section is under the ground (lowest: the
     * lowest top of the chunk); block by block this took a fifth of all the time. Returns the height
     * up to which (not including it) the chunk is filled.
     */
    private static int fillStone(ChunkAccess chunk, int lowest) {
        LevelChunkSection[] sections = chunk.getSections();
        int y = chunk.getMinBuildHeight();
        for (int i = 0; i < sections.length && y + 15 <= lowest; i++, y += 16) {
            // (With room for more kinds of blocks, 4 bits each: or the first ore would rebuild the section,
            // and ores are placed one chunk after another.)
            sections[i] = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, PalettedContainer.Strategy.SECTION_STATES,
                    PalettedContainer.Strategy.SECTION_STATES.getConfiguration(Block.BLOCK_STATE_REGISTRY, 4),
                    new SimpleBitStorage(4, 4096), List.of(y < 0 ? DEEPSLATE : STONE)), sections[i].getBiomes());
        }
        return y;
    }

    static void setBlock(ChunkAccess chunk, int lx, int y, int lz, BlockState state) {
        // (Like vanilla: outside the world nothing is put.)
        if (y < chunk.getMinBuildHeight() || y >= chunk.getMaxBuildHeight()) return;
        LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
        section.setBlockState(lx, y & 15, lz, state, false);
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
        TerrainEngine.Column c = scratch.get();
        int ground = engine(random).groundY(x, z, c);
        boolean fluidCounts = type != Heightmap.Types.OCEAN_FLOOR_WG && type != Heightmap.Types.OCEAN_FLOOR;
        int top = fluidCounts ? Math.max(ground, c.waterTop) : ground;
        return top + 1;
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
        TerrainEngine.Column c = scratch.get();
        int ground = engine(random).groundY(x, z, c);
        int waterTop = c.waterTop;
        int minY = level.getMinBuildHeight();
        BlockState[] states = new BlockState[level.getHeight()];
        for (int i = 0; i < states.length; i++) {
            int y = minY + i;
            states[i] = y <= ground ? STONE : (y <= waterTop ? WATER : AIR);
        }
        return new NoiseColumn(minY, states);
    }

    @Override
    public void buildSurface(WorldGenRegion level, StructureManager structures, RandomState random, ChunkAccess chunk) {
        // Surface blocks are placed in fillFromNoise from engine data.
    }

    @Override
    public void applyCarvers(WorldGenRegion level, long seed, RandomState random, BiomeManager biomes,
                             StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step) {
        // Caves come from the engine in a later stage.
    }

    @Override
    public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structures) {
        super.applyBiomeDecoration(level, chunk, structures);
        snowEdge(level, chunk.getPos());
    }

    /**
     * The edge of the snow. The game lays snow by biome: everything white on one side of a line,
     * nothing on the other. Here patches of it go on beyond the line and thin out, more of them
     * in hollows and on slopes that face north; and above it steep rock stays bare.
     */
    private void snowEdge(WorldGenLevel level, ChunkPos pos) {
        TerrainEngine engine = engine(level.getLevel().getChunkSource().randomState());
        TerrainEngine.Column col = scratch.get();
        int bx = pos.getMinBlockX(), bz = pos.getMinBlockZ(), high = getMinY();
        for (int k = 0; k < 9; k++) high = Math.max(high, level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, bx + k / 3 * 7, bz + k % 3 * 7));
        if (!engine.snowNear(bx + 8, bz + 8, high + 8, col)) return;
        // The ground of the chunk and three blocks around it, without trees. (Water as it stands: by the bed of
        // a river its bank was a steep slope, and white blocks lay along it in a row.)
        int m = 3, w = 16 + 2 * m;
        int[] h = new int[w * w];
        for (int k = 0; k < h.length; k++) h[k] = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, bx - m + k % w, bz - m + k / w);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(), under = new BlockPos.MutableBlockPos();
        for (int k = 0; k < 256; k++) {
            int x = bx + (k & 15), z = bz + (k >> 4), q = ((k >> 4) + m) * w + (k & 15) + m;
            double east = (h[q + 1] - h[q - 1]) * 0.5, south = (h[q + w] - h[q - w]) * 0.5;
            double hollow = (h[q + m] + h[q - m] + h[q + m * w] + h[q - m * w]) * 0.25 - h[q];
            // (On the edge of a ledge snow lies as well: it is steep only below it.)
            int rise = Math.max(Math.max(h[q + 1], h[q - 1]), Math.max(h[q + w], h[q - w])) - h[q];
            int snow = engine.snow(x, z, h[q] - 1, south, hollow, Math.min(Math.max(rise, 0) + 0.3, Math.sqrt(east * east + south * south)), col);
            if (snow == TerrainEngine.SNOW) continue;
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            BlockState there = level.getBlockState(at.set(x, top, z)), ground = level.getBlockState(under.set(x, top - 1, z));
            if (snow == TerrainEngine.THIN_SNOW) {
                // (Or the solid snow of the heights would begin at one clean line.)
                if (ground.is(Blocks.SNOW_BLOCK)) level.setBlock(under, STONE, 2);
                continue;
            }
            if (there.is(Blocks.SNOW)) {
                if (snow == TerrainEngine.PATCH_OF_SNOW || snow == TerrainEngine.STEEP_SNOW && !ground.is(BlockTags.BASE_STONE_OVERWORLD)) continue;
                level.setBlock(at, AIR, 2);
            } else {
                // (Only on the ground itself: not on trees, houses or water.)
                if (snow != TerrainEngine.PATCH_OF_SNOW || top != h[q]) continue;
                if (!there.isAir() && !there.is(Blocks.SHORT_GRASS) && !there.is(Blocks.FERN)) continue;
                if (!SNOW_LAYER.canSurvive(level, at)) continue;
                level.setBlock(at, SNOW_LAYER, 2);
            }
            if (ground.hasProperty(SnowyDirtBlock.SNOWY)) level.setBlock(under, ground.setValue(SnowyDirtBlock.SNOWY, snow == TerrainEngine.PATCH_OF_SNOW), 2);
        }
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion level) {
        ChunkPos chunkPos = level.getCenter();
        Holder<Biome> biome = level.getBiome(chunkPos.getWorldPosition().atY(level.getMaxBuildHeight() - 1));
        WorldgenRandom rnd = new WorldgenRandom(new LegacyRandomSource(RandomSupport.generateUniqueSeed()));
        rnd.setDecorationSeed(level.getSeed(), chunkPos.getMinBlockX(), chunkPos.getMinBlockZ());
        // One chunk at a time: with C2ME many threads spawn at once, and mods that keep their mob
        // data in a plain HashMap (Zombie Awareness) then hand out nulls. And a mob that cannot be
        // saved costs its chunk a few animals, not the chunk: a failed chunk near spawn leaves the
        // world loading forever.
        SPAWN_LOCK.lock();
        try {
            NaturalSpawner.spawnMobsForChunkGeneration(level, biome, chunkPos, rnd);
        } catch (RuntimeException | LinkageError e) {
            if (spawnFailures++ < 5) {
                Tellus.LOGGER.warn("Some animals of chunk {} were skipped: another mod failed while they were spawned", chunkPos, e);
            }
        } finally {
            SPAWN_LOCK.unlock();
        }
    }

    private static final java.util.concurrent.locks.ReentrantLock SPAWN_LOCK = new java.util.concurrent.locks.ReentrantLock();
    /** Guarded by {@link #SPAWN_LOCK}; only limits the log. */
    private static int spawnFailures;

    @Override
    public int getGenDepth() {
        return settings.room().top - settings.room().bottom + 1;
    }

    @Override
    public int getSeaLevel() {
        return EngineSettings.SEA_LEVEL;
    }

    @Override
    public int getMinY() {
        return settings.room().bottom;
    }

    /** Where a direction points to, an eighth of a turn each from east on over south. */
    private static final String[] SIDES = {"E", "SE", "S", "SW", "W", "NW", "N", "NE"};

    @Override
    public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        engine(random).sample(pos.getX(), pos.getZ(), c);
        info.add(String.format("Tellus Orogeny v%d: ground %.1f cont %.2f uplift %.2f plateau %.2f rift %.2f",
                algorithmVersion, c.height, c.continent, c.uplift, c.plateau, c.rift));
        engine(random).plateInfo(pos.getX(), pos.getZ(), c);
        info.add(String.format("Tellus Orogeny plate %08x edge %.0f conv %.2f", c.plateId & 0xffffffffL,
                c.boundaryDistance, c.convergence));
        int biome = engine(random).biome(pos.getX(), pos.getZ(), c);
        info.add(String.format("Tellus Orogeny climate %.1f C (sea level %.1f), humidity %.2f, wind from %s, %s",
                engine(random).temperatureAt(c), c.temperature, c.humidity, engine(random).wind(pos.getX(), pos.getZ()), dev.tellus.engine.Biomes.name(biome)));
        info.add(String.format("Tellus Orogeny water %d base %.1f river %.0f%s", c.waterTop, c.baseHeight, c.riverWidth,
                c.lake ? " lake" : c.flood ? " flooded" : c.riverWidth > 0 ? String.format(", current %.2f to %s", c.power, SIDES[Math.floorMod(Math.round(Math.atan2(c.flowZ, c.flowX) / (Math.PI / 4)), 8)]) : ""));
    }
}
