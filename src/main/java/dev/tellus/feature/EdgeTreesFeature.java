package dev.tellus.feature;

import dev.tellus.engine.TreeShapes;
import dev.tellus.engine.TreeShapes.Kind;
import dev.tellus.world.ShoreRoom;
import dev.tellus.world.TellusBiomeSource;
import dev.tellus.world.TellusChunkGenerator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * The edge of a wood, in steps as in nature: beside it half-grown trees, further out young ones and bushes, fewer and
 * fewer over some forty blocks. In tongues and bays, and in places the wood does end at once. One chunk at a time.
 * (It asks the generator for the biomes: the game knows them only a few steps beyond the chunk, and trees that ended
 * there stood in a straight line.)
 */
public final class EdgeTreesFeature extends Feature<NoneFeatureConfiguration> {
    private static final int TRIES = 13;

    public EdgeTreesFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator) || !(ctx.chunkGenerator().getBiomeSource() instanceof TellusBiomeSource biomes)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        long seed = level.getSeed();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        boolean any = shoreBushes(level, rnd, x0, z0);
        for (int k = 0; k < TRIES; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
            double chance = rnd.nextDouble();
            // (Most tries end here, before anything is looked up.)
            if (chance > 0.62) continue;
            int[] near = WoodEdge.nearest(biomes, x, z);
            if (near == null) {
                // (No wood around this column: hardly one around the others.)
                if (k > 3) return any;
                continue;
            }
            // Tongues and bays: the edge moves in and out; along a part of its length nothing stands before it.
            double way = near[2] + 24 * (AgedTreeFeature.soft(seed ^ 0xBA15L, x / 38.0, z / 38.0) - 0.45);
            double most = 0.62 * Math.pow(Math.max(0, 1 - Math.max(0, way) / WoodEdge.REACH), 1.9);
            if (AgedTreeFeature.soft(seed ^ 0xBA16L, x / 130.0, z / 130.0) < 0.3) most *= 0.12;
            if (chance > most) continue;
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) > y || !WoodEdge.open(level.getBiome(pos)) || !ShoreRoom.dry(level, x, z)
                    || !level.getBlockState(pos.below()).is(BlockTags.DIRT) || !level.getBlockState(pos).canBeReplaced()) continue;
            Holder<Biome> wood = biomes.around(near[0], near[1]);
            Kind kind = kind(wood, rnd);
            boolean bush = rnd.nextDouble() < (way > 14 ? 0.55 : 0.3);
            int age = AgedTreeFeature.age(seed, rnd, x, z, way < 14 ? AgedTreeFeature.EDGE : AgedTreeFeature.GLADE);
            if (bush) any |= (kind != Kind.JUNGLE || rnd.nextBoolean()) && bushes(level, rnd, pos, bushLeaf(kind));
            else any |= AgedTreeFeature.grow(level, rnd, pos, way > 22 && kind == Kind.OAK ? Kind.OLD_OAK : kind, age, List.of());
        }
        return any;
    }

    /** Two to five bushes that touch each other, each on its own ground. */
    private static boolean bushes(WorldGenLevel level, RandomSource rnd, BlockPos pos, BlockState leaf) {
        boolean any = AgedTreeFeature.grow(level, rnd, pos, Kind.BUSH, rnd.nextInt(TreeShapes.AGES), List.of(), leaf);
        for (int k = rnd.nextInt(5); k > 0; k--) {
            int x = pos.getX() + rnd.nextInt(7) - 3, z = pos.getZ() + rnd.nextInt(7) - 3;
            BlockPos q = new BlockPos(x, level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z), z);
            if (level.getBlockState(q.below()).is(BlockTags.DIRT) && level.getBlockState(q).canBeReplaced()) any |= AgedTreeFeature.grow(level, rnd, q, Kind.BUSH, rnd.nextInt(3), List.of(), leaf);
        }
        return any;
    }

    /** Behind the bare sand of a beach stand low bushes, in groups, before the first trees. */
    private static boolean shoreBushes(WorldGenLevel level, RandomSource rnd, int x0, int z0) {
        int sea = level.getSeaLevel();
        boolean any = false;
        for (int k = 0; k < 5; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16), y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
            if (y <= sea || y > sea + 6) continue;
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.getBlockState(pos.below()).is(BlockTags.DIRT) || !level.getBlockState(pos).canBeReplaced()
                    || AgedTreeFeature.soft(level.getSeed() ^ 0xBEAC4L, x / 24.0, z / 24.0) < 0.45) continue;
            boolean sand = false;
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) for (int far = 3; far <= 9 && !sand; far += 3) {
                BlockPos q = pos.relative(d, far);
                sand = level.getBiome(q).is(Biomes.BEACH);
            }
            if (sand) any |= bushes(level, rnd, pos, bushLeaf(Kind.OAK));
        }
        return any;
    }

    private static BlockState bushLeaf(Kind k) {
        return (k == Kind.SPRUCE || k == Kind.PINE ? Blocks.SPRUCE_LEAVES : k == Kind.JUNGLE ? Blocks.JUNGLE_LEAVES : k == Kind.BIRCH ? Blocks.BIRCH_LEAVES : Blocks.OAK_LEAVES)
                .defaultBlockState();
    }

    private static Kind kind(Holder<Biome> wood, RandomSource rnd) {
        if (wood.is(BiomeTags.IS_TAIGA)) return rnd.nextInt(3) == 0 ? Kind.PINE : Kind.SPRUCE;
        if (wood.is(BiomeTags.IS_JUNGLE)) return Kind.JUNGLE;
        if (wood.is(Biomes.BIRCH_FOREST) || wood.is(Biomes.OLD_GROWTH_BIRCH_FOREST)) return Kind.BIRCH;
        if (wood.is(Biomes.DARK_FOREST) && rnd.nextInt(3) > 0) return Kind.DARK_OAK;
        return rnd.nextInt(5) == 0 ? Kind.BIRCH : Kind.OAK;
    }
}
