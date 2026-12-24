package dev.tellus.feature;

import dev.tellus.world.ShoreRoom;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * The edge of a wood: on open land beside it stand trees of the same kind, fewer and fewer with the distance, up
 * to some thirty blocks. Without them every forest ended in a wall of trees. One chunk at a time.
 */
public final class EdgeTreesFeature extends Feature<NoneFeatureConfiguration> {
    /** So far around the chunk biomes may be asked for (one chunk, less what the game itself looks around). */
    private static final int AROUND = 12;
    private static final int TRIES = 11, REACH = 32;
    private static final int[] STEPS = {5, 10, 16, 23, 30};

    public EdgeTreesFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15, y0 = ctx.origin().getY();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        // Most chunks have no wood near them.
        boolean near = false;
        for (int k = 0; k < 16 && !near; k++) near = wood(level.getBiome(at.set(x0 - AROUND + k % 4 * 13, y0, z0 - AROUND + k / 4 * 13)));
        if (!near) return false;
        boolean any = false;
        for (int k = 0; k < TRIES; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
            double chance = rnd.nextDouble();
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) > y || !open(level.getBiome(at.set(x, y, z)))) continue;
            Holder<Biome> wood = null;
            for (int s = 0; s < STEPS.length && wood == null; s++) {
                int d = STEPS[s];
                double left = 1 - d / (double) (REACH + 2);
                if (chance > 0.8 * left * Math.sqrt(left)) break;
                for (int q = 0; q < 8 && wood == null; q++) {
                    int side = q < 4 ? d : (int) (0.7 * d);
                    int px = x + (q < 4 ? (q == 0 ? side : q == 1 ? -side : 0) : (q & 1) == 0 ? side : -side);
                    int pz = z + (q < 4 ? (q == 2 ? side : q == 3 ? -side : 0) : q < 6 ? side : -side);
                    if (px < x0 - AROUND || px > x0 + 15 + AROUND || pz < z0 - AROUND || pz > z0 + 15 + AROUND) continue;
                    Holder<Biome> there = level.getBiome(at.set(px, y, pz));
                    if (wood(there)) wood = there;
                }
            }
            if (wood == null) continue;
            BlockPos pos = new BlockPos(x, y, z);
            if (!ShoreRoom.dry(level, x, z) || !level.getBlockState(pos.below()).is(BlockTags.DIRT) || !level.getBlockState(pos).canBeReplaced()) continue;
            ConfiguredFeature<?, ?> tree = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE).get(tree(wood, rnd));
            any |= tree != null && tree.place(level, ctx.chunkGenerator(), rnd, pos);
        }
        return any;
    }

    private static boolean wood(Holder<Biome> b) {
        return (b.is(BiomeTags.IS_FOREST) || b.is(BiomeTags.IS_TAIGA) || b.is(BiomeTags.IS_JUNGLE)) && !b.is(Biomes.SNOWY_TAIGA) && !b.is(Biomes.GROVE);
    }

    private static boolean open(Holder<Biome> b) {
        return !b.is(BiomeTags.IS_FOREST) && !b.is(BiomeTags.IS_TAIGA) && !b.is(BiomeTags.IS_JUNGLE) && !b.is(BiomeTags.IS_RIVER) && !b.is(BiomeTags.IS_BEACH);
    }

    private static ResourceKey<ConfiguredFeature<?, ?>> tree(Holder<Biome> wood, RandomSource rnd) {
        if (wood.is(BiomeTags.IS_TAIGA)) return rnd.nextInt(3) == 0 ? TreeFeatures.PINE : TreeFeatures.SPRUCE;
        if (wood.is(BiomeTags.IS_JUNGLE)) return rnd.nextInt(3) == 0 ? TreeFeatures.JUNGLE_TREE_NO_VINE : TreeFeatures.JUNGLE_BUSH;
        if (wood.is(Biomes.BIRCH_FOREST) || wood.is(Biomes.OLD_GROWTH_BIRCH_FOREST)) return TreeFeatures.BIRCH;
        return rnd.nextInt(6) == 0 ? TreeFeatures.BIRCH : rnd.nextInt(9) == 0 ? TreeFeatures.FANCY_OAK : TreeFeatures.OAK;
    }
}
