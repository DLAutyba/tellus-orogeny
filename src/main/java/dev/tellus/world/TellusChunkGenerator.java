package dev.tellus.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.tellus.Tellus;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.Hash;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.NaturalSpawner;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minecraft side of the Tellus engine: turns {@link TerrainEngine} columns into chunk blocks and
 * answers height queries for structures, spawn and LOD mods. All terrain logic lives in the engine.
 */
public final class TellusChunkGenerator extends ChunkGenerator {
    public static final Codec<EngineSettings> SETTINGS_CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.optionalFieldOf("plate_size", EngineSettings.defaults().plateSize()).forGetter(EngineSettings::plateSize),
            Codec.DOUBLE.optionalFieldOf("land_fraction", EngineSettings.defaults().landFraction()).forGetter(EngineSettings::landFraction),
            Codec.DOUBLE.optionalFieldOf("belt_width", EngineSettings.defaults().beltWidth()).forGetter(EngineSettings::beltWidth),
            Codec.DOUBLE.optionalFieldOf("mountain_height", EngineSettings.defaults().mountainHeight()).forGetter(EngineSettings::mountainHeight),
            Codec.DOUBLE.optionalFieldOf("titan_height", EngineSettings.defaults().titanHeight()).forGetter(EngineSettings::titanHeight),
            Codec.DOUBLE.optionalFieldOf("hill_height", EngineSettings.defaults().hillHeight()).forGetter(EngineSettings::hillHeight),
            Codec.DOUBLE.optionalFieldOf("plateau_height", EngineSettings.defaults().plateauHeight()).forGetter(EngineSettings::plateauHeight),
            Codec.DOUBLE.optionalFieldOf("coast_noise", EngineSettings.defaults().coastNoise()).forGetter(EngineSettings::coastNoise)
    ).apply(i, EngineSettings::new));

    public static final MapCodec<TellusChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(g -> g.biomeSource),
            SETTINGS_CODEC.optionalFieldOf("settings", EngineSettings.defaults()).forGetter(g -> g.settings),
            Codec.INT.optionalFieldOf("algorithm_version", TerrainEngine.ALGORITHM_VERSION).forGetter(g -> g.algorithmVersion)
    ).apply(i, i.stable(TellusChunkGenerator::new)));

    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private static final BlockState GRASS = Blocks.GRASS_BLOCK.defaultBlockState();
    private static final BlockState SAND = Blocks.SAND.defaultBlockState();
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
    private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final EngineSettings settings;
    private final int algorithmVersion;
    /** One engine per world seed. The seed is read from the world's RandomState. */
    private final Map<Long, TerrainEngine> engines = new ConcurrentHashMap<>();
    private final ThreadLocal<TerrainEngine.Column> scratch = ThreadLocal.withInitial(TerrainEngine.Column::new);

    public TellusChunkGenerator(BiomeSource biomeSource, EngineSettings settings, int algorithmVersion) {
        super(biomeSource);
        this.settings = settings;
        this.algorithmVersion = algorithmVersion;
        if (algorithmVersion > TerrainEngine.ALGORITHM_VERSION) {
            throw new IllegalStateException("This world was made by a newer Tellus Orogeny (terrain algorithm v"
                    + algorithmVersion + "); this version knows up to v" + TerrainEngine.ALGORITHM_VERSION
                    + ". Update the mod to open it.");
        }
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    public TerrainEngine engine(RandomState random) {
        // Every world seed gives a different RandomState; derive a stable engine seed from it.
        long seed = random.getOrCreateRandomFactory(Tellus.id("terrain")).at(0, 0, 0).nextLong();
        return engines.computeIfAbsent(seed, s -> new TerrainEngine(s, settings));
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk) {
        // Like vanilla: fill on the background pool (all cores) and hold the section locks meanwhile.
        return CompletableFuture.supplyAsync(Util.wrapThreadWithTaskName("tellus_fill", () -> {
            LevelChunkSection[] sections = chunk.getSections();
            for (LevelChunkSection section : sections) section.acquire();
            try {
                return doFill(random, chunk);
            } finally {
                for (LevelChunkSection section : sections) section.release();
            }
        }), Util.backgroundExecutor());
    }

    private ChunkAccess doFill(RandomState random, ChunkAccess chunk) {
        TerrainEngine engine = engine(random);
        TerrainEngine.Column col = scratch.get();
        ChunkPos pos = chunk.getPos();
        int bx = pos.getMinBlockX(), bz = pos.getMinBlockZ();

        // Heights of the chunk plus a 1-block border, for slopes.
        double[] h = new double[18 * 18];
        int[] water = new int[16 * 16];
        for (int dz = -1; dz <= 16; dz++) {
            for (int dx = -1; dx <= 16; dx++) {
                engine.sample(bx + dx, bz + dz, col);
                h[(dz + 1) * 18 + dx + 1] = col.height;
                if (dx >= 0 && dx < 16 && dz >= 0 && dz < 16) water[dz * 16 + dx] = col.waterTop;
            }
        }

        Heightmap ocean = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int minY = chunk.getMinBuildHeight();
        int sea = EngineSettings.SEA_LEVEL;

        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                double hh = h[(lz + 1) * 18 + lx + 1];
                int top = (int) Math.floor(hh);
                double slope = Math.max(
                        Math.abs(h[(lz + 1) * 18 + lx + 2] - h[(lz + 1) * 18 + lx]),
                        Math.abs(h[(lz + 2) * 18 + lx + 1] - h[lz * 18 + lx + 1])) * 0.5;
                long rnd = Hash.cell(0x7E11A5L, bx + lx, bz + lz);

                BlockState topBlock, filler;
                int fillerDepth = 3 + (int) (rnd & 1);
                int waterTop = water[lz * 16 + lx];
                if (top < waterTop) {
                    // Seabeds, riverbeds and lake floors.
                    topBlock = top < sea - 18 || (top >= sea && (rnd & 6) != 0) ? GRAVEL : SAND;
                    filler = topBlock;
                } else if (top <= sea + 2 && slope < 1.2) {
                    topBlock = SAND; // beaches
                    filler = SAND;
                } else if (slope > 1.4 || top > 330 + (rnd >>> 60) * 4) {
                    topBlock = top > 380 ? SNOW : STONE; // cliffs and bare high peaks
                    filler = STONE;
                    fillerDepth = 0;
                } else {
                    topBlock = GRASS;
                    filler = DIRT;
                }

                int bedrockTop = minY + (int) ((rnd >>> 8) % 4);
                for (int y = minY; y <= top; y++) {
                    BlockState state;
                    if (y <= bedrockTop) state = BEDROCK;
                    else if (y == top) state = topBlock;
                    else if (y > top - fillerDepth) state = filler;
                    else state = y < 0 ? DEEPSLATE : STONE;
                    setBlock(chunk, lx, y, lz, state);
                }
                ocean.update(lx, top, lz, topBlock);
                surface.update(lx, top, lz, topBlock);
                for (int y = top + 1; y <= waterTop; y++) {
                    setBlock(chunk, lx, y, lz, WATER);
                }
                if (top + 1 <= waterTop) surface.update(lx, waterTop, lz, WATER);
            }
        }
        return chunk;
    }

    private static void setBlock(ChunkAccess chunk, int lx, int y, int lz, BlockState state) {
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
    public void spawnOriginalMobs(WorldGenRegion level) {
        ChunkPos chunkPos = level.getCenter();
        Holder<Biome> biome = level.getBiome(chunkPos.getWorldPosition().atY(level.getMaxBuildHeight() - 1));
        WorldgenRandom rnd = new WorldgenRandom(new LegacyRandomSource(RandomSupport.generateUniqueSeed()));
        rnd.setDecorationSeed(level.getSeed(), chunkPos.getMinBlockX(), chunkPos.getMinBlockZ());
        NaturalSpawner.spawnMobsForChunkGeneration(level, biome, chunkPos, rnd);
    }

    @Override
    public int getGenDepth() {
        return EngineSettings.MAX_Y - EngineSettings.MIN_Y + 1;
    }

    @Override
    public int getSeaLevel() {
        return EngineSettings.SEA_LEVEL;
    }

    @Override
    public int getMinY() {
        return EngineSettings.MIN_Y;
    }

    @Override
    public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        engine(random).sample(pos.getX(), pos.getZ(), c);
        info.add(String.format("Tellus v%d: ground %.1f cont %.2f uplift %.2f plateau %.2f rift %.2f",
                algorithmVersion, c.height, c.continent, c.uplift, c.plateau, c.rift));
        info.add(String.format("Tellus plate %08x edge %.0f conv %.2f", c.plateId & 0xffffffffL,
                c.boundaryDistance, c.convergence));
        info.add(String.format("Tellus water %d base %.1f river %.0f%s", c.waterTop, c.baseHeight, c.riverWidth,
                c.lake ? " lake" : ""));
    }
}
