package dev.tellus.feature;

import dev.tellus.engine.Surface;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * The shrubs of the semi-desert, one chunk at a time. They stand where there is a little water in the ground: in
 * hollows and washes, at the foot of a ledge that keeps the wind off, more of them in wetter country and hardly any
 * on the open flats. (Strewn evenly they looked like a polka-dot pattern.) And the grass on the small tufts of turf
 * between them: a bare square of turf in the sand looks like a painted mat.
 */
public final class DryShrubsFeature extends Feature<NoneFeatureConfiguration> {
    private static final ResourceLocation SEMI_DESERT = ResourceLocation.fromNamespaceAndPath("tellus_orogeny", "semi_desert");
    /** Places looked at in a chunk, and how far around each the ground is compared. */
    private static final int TRIES = 8, AROUND = 7;

    public DryShrubsFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator generator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        double wet = Double.NaN, windX = 0, windZ = 0;
        boolean any = grass(level, rnd, x0, z0);
        for (int n = 0; n < TRIES; n++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16), y = ground(level, x, z);
            double chance = rnd.nextDouble();
            BlockPos at = new BlockPos(x, y, z);
            if (!level.getBiome(at).is(SEMI_DESERT) || !level.isEmptyBlock(at) || !level.getBlockState(at.below()).is(BlockTags.DEAD_BUSH_MAY_PLACE_ON)) continue;
            if (Double.isNaN(wet)) {
                wet = Math.min(1, Math.max(0, (generator.humidity(level, x0 + 8, z0 + 8) - 0.2) / 0.2));
                double wind = generator.wind(level, x0 + 8, z0 + 8);
                windX = Math.cos(wind);
                windZ = Math.sin(wind);
            }
            double sum = 0;
            for (int q = 0; q < 8; q++) {
                int side = (q & 1) == 0 ? AROUND : AROUND - 2;
                sum += ground(level, x + side * Integer.signum(q % 4 == 0 ? 0 : q < 4 ? 1 : -1), z + side * Integer.signum((q + 2) % 4 == 0 ? 0 : (q + 2) % 8 < 4 ? 1 : -1));
            }
            double hollow = Math.min(1.5, Math.max(0, sum / 8 - y)) / 1.5;
            boolean lee = ground(level, x - (int) Math.round(2.4 * windX), z - (int) Math.round(2.4 * windZ)) > y;
            double group = 0.7 * Surface.blob(0x5EF1L, x / 47.0, z / 47.0) + 0.3 * Surface.blob(0x5EF2L, x / 15.0, z / 15.0);
            if (chance > 0.02 + 0.1 * wet + 0.5 * hollow + (lee ? 0.3 : 0) + (group > 0.62 ? 0.12 : 0)) continue;
            shrub(level, rnd, at);
            any = true;
        }
        return any;
    }

    private static boolean grass(WorldGenLevel level, RandomSource rnd, int x0, int z0) {
        boolean[] turf = new boolean[18 * 18];
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int k = 0; k < turf.length; k++) {
            int x = x0 - 1 + k / 18, z = z0 - 1 + k % 18;
            turf[k] = level.getBlockState(at.set(x, ground(level, x, z) - 1, z)).is(Blocks.GRASS_BLOCK);
        }
        boolean any = false;
        for (int k = 0; k < 256; k++) {
            int x = x0 + k / 16, z = z0 + k % 16, q = (k / 16 + 1) * 18 + k % 16 + 1;
            if (!turf[q] || (turf[q - 18] ? 1 : 0) + (turf[q + 18] ? 1 : 0) + (turf[q - 1] ? 1 : 0) + (turf[q + 1] ? 1 : 0) > 2) continue;
            at.set(x, ground(level, x, z), z);
            if (rnd.nextInt(8) == 0 || !level.isEmptyBlock(at) || !level.getBiome(at).is(SEMI_DESERT)) continue;
            level.setBlock(at, Blocks.SHORT_GRASS.defaultBlockState(), 2);
            any = true;
        }
        return any;
    }

    private static int ground(WorldGenLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
    }

    /** Most are a single block, some two or three, and only now and then one is a real bush. */
    private static void shrub(WorldGenLevel level, RandomSource rnd, BlockPos at) {
        int size = rnd.nextInt(20);
        if (size == 0) {
            RiversideFeature.bush(level, rnd, at, Blocks.ACACIA_LEAVES);
            return;
        }
        BlockState leaves = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        level.setBlock(at, leaves, 2);
        Direction to = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
        for (int more = size < 4 ? 2 : size < 11 ? 1 : 0; more > 0; more--, to = to.getClockWise()) {
            BlockPos next = at.relative(to);
            if (level.isEmptyBlock(next) && level.getBlockState(next.below()).isSolid()) level.setBlock(next, leaves, 2);
        }
    }
}
