package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import dev.tellus.engine.Caves;
import dev.tellus.engine.TerrainEngine;
import java.lang.ref.WeakReference;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/**
 * Every ore lies everywhere, a little more of it than in the ordinary game, and each land has one or two of which there is more:
 * iron under bogs, gold in the badlands, copper in the desert, emeralds in the mountains, redstone in the dark of the deep.
 * For every try of the game there may be one more, elsewhere in the chunk at about the same height.
 */
final class OreCountry extends PlacementModifier {
    private static final PlacementModifierType<OreCountry> TYPE = () -> MapCodec.unit(() -> new OreCountry(0));
    static final int COAL = 0, IRON = 1, COPPER = 2, GOLD = 3, REDSTONE = 4, LAPIS = 5, DIAMOND = 6, EMERALD = 7;
    private static final ThreadLocal<Land> LAND = ThreadLocal.withInitial(Land::new);

    /** More of each everywhere than in the ordinary game, the commoner the more: the world is larger. */
    private static final double[] ALL = {0.08, 0.08, 0.06, 0.04, 0.04, 0.03, 0.015, 0.01};

    private final int ore;

    private OreCountry(int ore) {
        this.ore = ore;
    }

    /** For an ore of the eight, else null. */
    static OreCountry of(OreConfiguration config) {
        int ore = config.targetStates.isEmpty() ? -1 : kind(config.targetStates.get(0).state.getBlock());
        return ore < 0 ? null : new OreCountry(ore);
    }

    static int kind(Block b) {
        return b == Blocks.COAL_ORE || b == Blocks.DEEPSLATE_COAL_ORE ? COAL : b == Blocks.IRON_ORE || b == Blocks.DEEPSLATE_IRON_ORE ? IRON
                : b == Blocks.COPPER_ORE || b == Blocks.DEEPSLATE_COPPER_ORE ? COPPER : b == Blocks.GOLD_ORE || b == Blocks.DEEPSLATE_GOLD_ORE ? GOLD
                : b == Blocks.REDSTONE_ORE || b == Blocks.DEEPSLATE_REDSTONE_ORE ? REDSTONE : b == Blocks.LAPIS_ORE || b == Blocks.DEEPSLATE_LAPIS_ORE ? LAPIS
                : b == Blocks.DIAMOND_ORE || b == Blocks.DEEPSLATE_DIAMOND_ORE ? DIAMOND : b == Blocks.EMERALD_ORE || b == Blocks.DEEPSLATE_EMERALD_ORE ? EMERALD : -1;
    }

    @Override
    public Stream<BlockPos> getPositions(PlacementContext context, RandomSource random, BlockPos pos) {
        if (!(context.getLevel() instanceof WorldGenRegion region) || !(region.getLevel().getChunkSource().getGenerator() instanceof TellusChunkGenerator generator)) return Stream.of(pos);
        Land land = LAND.get();
        if (land.of.get() != region) land.read(region, generator);
        double more = land.more[ore];
        if (ore == COPPER || ore == LAPIS || ore == REDSTONE || ore == DIAMOND) {
            int country = generator.engine(region.getLevel().getChunkSource().randomState()).caves().country(pos.getX(), pos.getY(), pos.getZ(), land.green);
            if (country == Caves.DRIPSTONE) more = Math.max(more, ore == LAPIS ? 0.9 : ore == COPPER ? 0.6 : 0);
            else if (country == Caves.LUSH) more = Math.max(more, ore == COPPER ? 0.4 : ore == LAPIS ? 0.3 : 0);
            else if (country == Caves.DARK) more = Math.max(more, ore == REDSTONE ? 0.8 : ore == DIAMOND ? 0.35 : 0);
        }
        more += ALL[ore];
        if (random.nextDouble() >= more) return Stream.of(pos);
        BlockPos other = new BlockPos((pos.getX() & ~15) + random.nextInt(16), pos.getY() + random.nextInt(13) - 6, (pos.getZ() & ~15) + random.nextInt(16));
        return Stream.of(pos, other);
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }

    /** What there is more of in the chunk being decorated: 0.5 is half as much again. */
    private static final class Land {
        WeakReference<WorldGenRegion> of = new WeakReference<>(null);
        final double[] more = new double[8];
        final TerrainEngine.Column column = new TerrainEngine.Column();
        double green;

        void read(WorldGenRegion region, TellusChunkGenerator generator) {
            ChunkPos c = region.getCenter();
            float[] corner = generator.engine(region.getLevel().getChunkSource().randomState()).caves().corner(c.x, c.z, column);
            green = corner[2];
            java.util.Arrays.fill(more, 0);
            of(dev.tellus.engine.Biomes.name((int) corner[3]).replaceFirst("^.*:", ""));
            if (corner[1] > 0.2) {
                more(IRON, 0.5);
                more(GOLD, 0.5);
                more(REDSTONE, 0.3);
            }
            of = new WeakReference<>(region);
        }

        private void more(int ore, double much) {
            more[ore] = Math.max(more[ore], much);
        }

        private void of(String biome) {
            switch (biome) {
                case "stony_peaks", "snowy_slopes", "frozen_peaks", "jagged_peaks", "grove", "alpine_meadow", "montane_forest", "mountain_river" -> {
                    more(EMERALD, 1);
                    more(COAL, 0.3);
                }
                case "cherry_grove" -> {
                    more(EMERALD, 0.6);
                    more(LAPIS, 0.5);
                }
                case "desert", "semi_desert", "dry_river" -> {
                    more(COPPER, 0.6);
                    more(GOLD, 0.2);
                }
                case "badlands", "wooded_badlands" -> {
                    more(GOLD, 0.8);
                    more(COPPER, 0.3);
                }
                case "savanna", "savanna_plateau", "windswept_savanna", "steppe" -> {
                    more(GOLD, 0.4);
                    more(IRON, 0.3);
                }
                case "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga", "taiga_river" -> {
                    more(COAL, 0.5);
                    more(IRON, 0.3);
                }
                case "snowy_plains", "snowy_taiga", "ice_spikes", "tundra", "frozen_river", "snowy_beach" -> {
                    more(LAPIS, 0.6);
                    more(COAL, 0.3);
                }
                case "swamp", "mangrove_swamp", "peat_bog", "wet_meadow" -> more(IRON, 0.8);
                case "jungle", "sparse_jungle", "bamboo_jungle", "jungle_river" -> {
                    more(REDSTONE, 0.5);
                    more(COPPER, 0.4);
                }
                case "dark_forest", "dark_river" -> more(REDSTONE, 0.5);
                case "ocean", "deep_ocean", "cold_ocean", "deep_cold_ocean", "frozen_ocean", "deep_frozen_ocean", "lukewarm_ocean", "deep_lukewarm_ocean", "warm_ocean" -> {
                    more(COPPER, 0.5);
                    more(GOLD, 0.4);
                }
                default -> more(COAL, 0.4);
            }
        }
    }
}
