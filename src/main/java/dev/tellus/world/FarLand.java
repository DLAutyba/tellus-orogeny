package dev.tellus.world;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGeneratorReturnType;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.override.worldGenerator.IDhApiWorldGenerator;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelLoadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import dev.tellus.Tellus;
import dev.tellus.engine.Biomes;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.FarTrees;
import dev.tellus.engine.Surface;
import dev.tellus.engine.TerrainEngine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * The land far away for Distant Horizons, straight from the engine: only the surface, the water and the crowns of the
 * trees, at whatever detail it asks for, instead of whole chunks. (Its classes are named here only, and this class is
 * loaded only when that mod is there: see {@link Tellus}.)
 */
public final class FarLand implements IDhApiWorldGenerator {
    /** The version of its API this was written for and tried with; with an older one it works the way it always did. */
    private static final int API = 7;
    /** Up to a point every 32 blocks: beyond that hardly anything is saved. */
    private static final byte COARSEST = 5;
    /** Up to a point every 2 blocks with the wear of the mountains; farther apart it costs much and shows little. */
    private static final int WORN = 1;

    /** Up to a point every 4 blocks the chunks on the disk are looked at and there are buildings: farther away neither would be seen, and they cost as much time as the land. */
    private static final int SAVED = 2, BUILT = 2;
    /** Under so much rock in one piece nothing more is looked for in a chunk that is there already. */
    private static final int SOLID = 12;

    private record Country(IDhApiBiomeWrapper name, Biome biome) {}

    private final IDhApiLevelWrapper wrapper;
    private final ServerLevel level;
    private final TerrainEngine engine;
    private final double belts;
    private final FarBuildings buildings;
    private final FarSaved saved;
    private final Country[] countries = new Country[Biomes.count()];
    private final Map<BlockState, IDhApiBlockStateWrapper> blocks = new ConcurrentHashMap<>();

    private FarLand(IDhApiLevelWrapper wrapper, ServerLevel level, TellusChunkGenerator generator) {
        TerrainEngine engine = generator.engine(level.getChunkSource().randomState());
        buildings = new FarBuildings(level, generator);
        saved = new FarSaved(level);
        this.wrapper = wrapper;
        this.level = level;
        this.engine = engine;
        belts = engine.usual(EngineSettings.SEA_LEVEL + 1) - EngineSettings.SEA_LEVEL;
        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
        for (int b = 0; b < countries.length; b++) {
            var holder = registry.getHolderOrThrow(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(Biomes.name(b))));
            countries[b] = new Country(DhApi.Delayed.wrapperFactory.getBiomeWrapper(new Object[]{holder}, wrapper), holder.value());
        }
    }

    public static void listen() {
        if (DhApi.getApiMajorVersion() < API) {
            Tellus.LOGGER.info("Distant Horizons {} is older than the version Tellus can give its land to; it builds the distance from chunks", DhApi.getModVersion());
            return;
        }
        DhApi.events.bind(DhApiLevelLoadEvent.class, new DhApiLevelLoadEvent() {
            @Override
            public void onLevelLoad(DhApiEventParam<EventParam> event) {
                IDhApiLevelWrapper wrapper = event.value.levelWrapper;
                if (!(wrapper.getWrappedMcObject() instanceof ServerLevel level)) return;
                if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator land) || !WorldOptions.FAR_LAND.get()) return;
                try {
                    // (Whoever asked it for finished chunks only, or for whole ones from the server, gets those.)
                    EDhApiDistantGeneratorMode mode = DhApi.Delayed.configs.worldGenerator().chunkGeneratorMode().getValue();
                    if (mode == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY || mode == EDhApiDistantGeneratorMode.INTERNAL_SERVER) {
                        Tellus.LOGGER.info("Distant Horizons builds the distance itself, as set there: {}", mode);
                        return;
                    }
                    var done = DhApi.worldGenOverrides.registerWorldGeneratorOverride(wrapper, new FarLand(wrapper, level, land));
                    if (done.success) Tellus.LOGGER.info("Tellus gives its land to Distant Horizons {} itself", DhApi.getModVersion());
                    else Tellus.LOGGER.warn("Distant Horizons did not take the land of Tellus and builds it from chunks: {}", done.message);
                } catch (RuntimeException | LinkageError e) {
                    Tellus.LOGGER.warn("Distant Horizons builds the distance from chunks: Tellus could not give it its land", e);
                }
            }
        });
    }

    @Override
    public EDhApiWorldGeneratorReturnType getReturnType() {
        return EDhApiWorldGeneratorReturnType.API_DATA_SOURCES;
    }

    @Override
    public byte getLargestDataDetailLevel() {
        return COARSEST;
    }

    @Override
    public boolean runApiValidation() {
        return Boolean.getBoolean("tellus.far.check");
    }

    @Override
    public CompletableFuture<Void> generateLod(int chunkX, int chunkZ, int lodX, int lodZ, byte detail, IDhApiFullDataSource out,
                                               EDhApiDistantGeneratorMode mode, ExecutorService pool, Consumer<IDhApiFullDataSource> result) {
        return CompletableFuture.runAsync(() -> {
            fill(chunkX << 4, chunkZ << 4, detail, out, mode);
            result.accept(out);
        }, pool);
    }


    private void fill(int x0, int z0, int detail, IDhApiFullDataSource out, EDhApiDistantGeneratorMode mode) {
        int step = 1 << detail, n = out.getWidthInDataColumns(), w = n + 2, across = Math.max(1, n * step >> 4);
        boolean trees = mode != EDhApiDistantGeneratorMode.SURFACE;
        PalettedContainer<BlockState>[][] done = detail <= SAVED ? saved.read(x0 >> 4, z0 >> 4, across) : null;
        // (The player asked Distant Horizons for the chunks that are there already and nothing else.)
        boolean only = mode == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY;
        if (only && done == null) return;
        TerrainEngine.Column col = new TerrainEngine.Column();
        double[] h = new double[w * w];
        int[] water = new int[w * w];
        short[] slide = new short[w * w];
        byte[] kind = new byte[w * w], biome = new byte[w * w];
        boolean[] beach = new boolean[w * w];
        float[] green = new float[w * w];
        short[] shown = new short[w * w];
        for (int k = 0; k < w * w; k++) {
            int x = x0 + (k % w - 1) * step, z = z0 + (k / w - 1) * step;
            if (detail <= WORN) engine.sample(x, z, col);
            else engine.sampleFar(x, z, col);
            h[k] = col.height;
            water[k] = col.caveTop != 0 && col.caveWater > col.caveFloor ? col.caveWater : col.waterTop;
            slide[k] = Surface.running(col);
            kind[k] = Surface.kind(col);
            beach[k] = Surface.isBeach(col);
            shown[k] = (short) engine.biome(x, z, col);
            biome[k] = (byte) col.country;
            green[k] = (float) col.green;
        }
        Map<Integer, TreeMap<Integer, BlockState>> built = trees && !only && detail <= BUILT ? build(x0, z0, step, w, h, water) : Map.of();
        Around near = new Around();
        List<DhApiTerrainDataPoint> points = new ArrayList<>();
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int k = (j + 1) * w + i + 1, x = x0 + i * step, z = z0 + j * step;
                Surface.Result r = new Surface.Result();
                r.green = green[k];
                r.belts = belts;
                if (step == 1) Surface.decide(h, water, slide, kind, beach, biome, k, w, x, z, r);
                else near.decide(h, water, slide, kind, beach, biome, k, w, step, x, z, r);
                double east = (h[k + 1] - h[k - 1]) * 0.5 / step, south = (h[k + w] - h[k - w]) * 0.5 / step;
                double hollow = (h[k + 1] + h[k - 1] + h[k + w] + h[k - w]) * 0.25 - h[k];
                points.clear();
                PalettedContainer<BlockState>[] chunk = done == null ? null : done[(i * step >> 4) + (j * step >> 4) * across];
                if (chunk != null) saved(chunk, x, z, r.top, countries[shown[k]], points);
                else if (only) continue;
                else if (built.containsKey(k)) building(x, z, r, shown[k], built.get(k), points);
                else column(x, z, step, r, shown[k], east, south, hollow / step, trees, col, points);
                out.setApiDataPointColumn(i, j, points);
            }
        }
    }

    /** What stands on the columns of a grid, by column and height; the ground is levelled under it. */
    private Map<Integer, TreeMap<Integer, BlockState>> build(int x0, int z0, int step, int w, double[] h, int[] water) {
        int x1 = x0 + (w - 2) * step - 1, z1 = z0 + (w - 2) * step - 1;
        List<FarBuildings.Building> near = buildings.in(x0 - step, z0 - step, x1 + step, z1 + step);
        if (near.isEmpty()) return Map.of();
        List<StructureGround.Pad> pads = new ArrayList<>();
        near.forEach(b -> pads.addAll(b.pads()));
        StructureGround.level(pads, x0, z0, step, w, h, water);
        Map<Integer, TreeMap<Integer, BlockState>> out = new HashMap<>();
        for (FarBuildings.Building b : near) {
            for (FarBuildings.Part p : b.parts()) {
                if (!p.box().intersects(x0, z0, x1, z1)) continue;
                for (int q = 0; q < p.x().length; q++) {
                    int dx = p.x()[q] - x0, dz = p.z()[q] - z0;
                    if (dx < 0 || dz < 0 || p.x()[q] > x1 || p.z()[q] > z1 || dx % step != 0 || dz % step != 0) continue;
                    int k = (dz / step + 1) * w + dx / step + 1, ground = (int) Math.floor(h[k]);
                    if (p.street() && water[k] > ground) continue;
                    out.computeIfAbsent(k, i -> new TreeMap<>()).put(p.y()[q] + (p.street() ? ground : 0), p.state()[q]);
                }
            }
        }
        return out;
    }

    /** One column with a building on it. */
    private void building(int x, int z, Surface.Result r, int b, TreeMap<Integer, BlockState> built, List<DhApiTerrainDataPoint> points) {
        int bottom = level.getMinBuildHeight(), top = Math.max(bottom + 1, r.top), at = level.getMaxBuildHeight();
        Country c = countries[b];
        int low = Math.max(bottom + 1, Math.min(top - r.layers(), built.firstKey())), high = Math.min(at - 1, Math.max(Math.max(top, r.waterTop), built.lastKey()));
        at = add(points, at, high + 1, AIR, c);
        for (int y = high; y > low; y--) {
            BlockState state = built.get(y);
            if (state == null) state = y > top ? y <= r.waterTop ? Blocks.WATER.defaultBlockState() : AIR : TellusChunkGenerator.block(y == top ? r.topBlock : y > top - r.layers() ? Surface.below(r, x, z, y) : Surface.STONE);
            at = add(points, at, y, state, c);
        }
        add(points, at, bottom, Blocks.STONE.defaultBlockState(), c);
    }

    /** One column of a chunk that is there already, down to solid ground: a tower of the player stands on the land and is no ground itself. */
    private void saved(PalettedContainer<BlockState>[] chunk, int x, int z, int land, Country c, List<DhApiTerrainDataPoint> points) {
        int bottom = level.getMinBuildHeight(), at = level.getMaxBuildHeight(), solid = 0;
        boolean snow = false;
        for (int y = at - 1; y > bottom && (solid < SOLID || y > land - SOLID); y--) {
            PalettedContainer<BlockState> section = chunk[y - bottom >> 4];
            BlockState state = section == null ? AIR : section.get(x & 15, y & 15, z & 15);
            if (state.is(Blocks.SNOW) || FarBuildings.seenThrough(state)) {
                snow = state.is(Blocks.SNOW);
                state = AIR;
            } else if (snow) {
                snow = false;
                if (state.canOcclude()) state = Blocks.SNOW_BLOCK.defaultBlockState();
            }
            solid = state.canOcclude() ? solid + 1 : 0;
            at = add(points, at, y, state, c);
        }
        add(points, at, bottom, Blocks.STONE.defaultBlockState(), c);
    }

    /** One column from the sky down. */
    private void column(int x, int z, int step, Surface.Result r, int b, double east, double south, double hollow, boolean trees,
                        TerrainEngine.Column col, List<DhApiTerrainDataPoint> points) {
        int bottom = level.getMinBuildHeight(), top = Math.max(bottom + 1, r.top), at = level.getMaxBuildHeight();
        Country c = countries[b];
        BlockState ground = TellusChunkGenerator.block(r.topBlock);
        boolean wet = r.waterTop > top, cold = c.biome.coldEnoughToSnow(new BlockPos(x, Math.max(top, r.waterTop) + 1, z));
        if (wet) {
            at = add(points, at, r.waterTop + 1, AIR, c);
            if (cold && r.slide >= 8) at = add(points, at, r.waterTop, Blocks.ICE.defaultBlockState(), c);
            at = add(points, at, top + 1, Blocks.WATER.defaultBlockState(), c);
        } else {
            int snow = engine.snow(x, z, top, south, hollow, Math.sqrt(east * east + south * south), col);
            boolean rock = r.topBlock == Surface.STONE;
            boolean white = snow == TerrainEngine.PATCH_OF_SNOW || cold && (snow == TerrainEngine.SNOW || snow == TerrainEngine.THIN_SNOW || snow == TerrainEngine.STEEP_SNOW && !rock);
            long tree = trees && FarTrees.soil(r.topBlock) ? FarTrees.at(b, x, z, step) : 0;
            if (tree != 0) {
                int crown = top + FarTrees.height(tree), under = Math.max(top, crown - FarTrees.leaves(tree));
                if (white) at = add(points, at, crown + 1, AIR, c);
                at = add(points, at, white ? crown : crown + 1, white ? Blocks.SNOW_BLOCK.defaultBlockState() : AIR, c);
                at = add(points, at, under + 1, leaves(FarTrees.kind(tree)), c);
                if (FarTrees.trunk(tree)) at = add(points, at, top + 1, log(FarTrees.kind(tree)), c);
            }
            at = add(points, at, top + 1, AIR, c);
            if (white) ground = Blocks.SNOW_BLOCK.defaultBlockState();
        }
        at = add(points, at, top, ground, c);
        int low = Math.max(bottom + 1, top - r.layers());
        // (The steps of a slope are as high as the points lie apart: with bare earth in their sides whole meadows were brown.)
        if (step > 1 && !wet && r.topBlock == Surface.GRASS) at = add(points, at, Math.max(low, top - (int) Math.ceil(step * Math.max(Math.abs(east), Math.abs(south)))), ground, c);
        // (What shows on a steep side; the same rock all the way down below that.)
        for (int y = Math.min(at, top) - 1; y > low; y--) at = add(points, at, y, TellusChunkGenerator.block(Surface.below(r, x, z, y)), c);
        add(points, at, bottom, Blocks.STONE.defaultBlockState(), c);
    }

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** What fills the column from y up to what is there already; the same block as above just goes on. Returns the new end. */
    private int add(List<DhApiTerrainDataPoint> points, int end, int y, BlockState state, Country c) {
        if (y >= end) return end;
        int bottom = level.getMinBuildHeight(), up = end, light = 15;
        IDhApiBlockStateWrapper block = blocks.computeIfAbsent(state, s -> DhApi.Delayed.wrapperFactory.getBlockStateWrapper(new Object[]{s}, wrapper));
        if (!points.isEmpty()) {
            // (Distant Horizons keeps with every block the light that falls on it from above.)
            DhApiTerrainDataPoint above = points.getLast();
            IDhApiBlockStateWrapper over = above.blockStateWrapper;
            light = above.skyLightLevel;
            if (over == block) up = points.removeLast().topYBlockPos + bottom;
            else if (over.isLiquid()) light = Math.max(0, light - (above.topYBlockPos - above.bottomYBlockPos));
            else if (!over.isAir()) light = over.getOpacity() >= 15 ? 0 : Math.max(0, light - 4);
        }
        points.add(DhApiTerrainDataPoint.create((byte) 0, state.getLightEmission(), light, y - bottom, up - bottom, block, c.name));
        return y;
    }

    private static BlockState log(int kind) {
        return switch (kind) {
            case FarTrees.BIRCH -> Blocks.BIRCH_LOG.defaultBlockState();
            case FarTrees.SPRUCE -> Blocks.SPRUCE_LOG.defaultBlockState();
            case FarTrees.JUNGLE -> Blocks.JUNGLE_LOG.defaultBlockState();
            case FarTrees.ACACIA -> Blocks.ACACIA_LOG.defaultBlockState();
            case FarTrees.DARK_OAK -> Blocks.DARK_OAK_LOG.defaultBlockState();
            case FarTrees.CHERRY -> Blocks.CHERRY_LOG.defaultBlockState();
            case FarTrees.MANGROVE -> Blocks.MANGROVE_LOG.defaultBlockState();
            default -> Blocks.OAK_LOG.defaultBlockState();
        };
    }

    private static BlockState leaves(int kind) {
        return switch (kind) {
            case FarTrees.BIRCH -> Blocks.BIRCH_LEAVES.defaultBlockState();
            case FarTrees.SPRUCE -> Blocks.SPRUCE_LEAVES.defaultBlockState();
            case FarTrees.JUNGLE -> Blocks.JUNGLE_LEAVES.defaultBlockState();
            case FarTrees.ACACIA -> Blocks.ACACIA_LEAVES.defaultBlockState();
            case FarTrees.DARK_OAK -> Blocks.DARK_OAK_LEAVES.defaultBlockState();
            case FarTrees.CHERRY -> Blocks.CHERRY_LEAVES.defaultBlockState();
            case FarTrees.MANGROVE -> Blocks.MANGROVE_LEAVES.defaultBlockState();
            default -> Blocks.OAK_LEAVES.defaultBlockState();
        };
    }

    @Override
    public void preGeneratorTaskStart() {}

    @Override
    public void close() {}

    /** The nine blocks around a column whose neighbours were sampled farther away: the same slope from block to block. */
    private static final class Around {
        private final double[] h = new double[9];
        private final int[] water = new int[9];
        private final short[] slide = new short[9];
        private final byte[] kind = new byte[9], biome = new byte[9];
        private final boolean[] beach = new boolean[9];

        void decide(double[] hs, int[] waters, short[] slides, byte[] kinds, boolean[] beaches, byte[] biomes, int k, int w, int step, int x, int z, Surface.Result r) {
            for (int q = 0; q < 9; q++) {
                h[q] = hs[k] + (hs[k + (q / 3 - 1) * w + q % 3 - 1] - hs[k]) / step;
                water[q] = waters[k];
                slide[q] = slides[k];
                kind[q] = kinds[k];
                biome[q] = biomes[k];
                beach[q] = beaches[k];
            }
            Surface.decide(h, water, slide, kind, beach, biome, 4, 3, x, z, r);
        }
    }
}
