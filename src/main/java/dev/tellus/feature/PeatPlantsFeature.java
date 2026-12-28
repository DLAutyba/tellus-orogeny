package dev.tellus.feature;

import dev.tellus.engine.TreeShapes;
import dev.tellus.block.BranchBlock;
import dev.tellus.block.Branches;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * What grows on a peat bog: cushions and low heath in patches, ferns, white tufts by the water, a few dwarf spruces and
 * pines in small groups and the bare stems of dead ones. One chunk at a time.
 */
public final class PeatPlantsFeature extends Feature<NoneFeatureConfiguration> {
    public PeatPlantsFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        long seed = level.getSeed();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        boolean any = false;
        for (int x = x0; x < x0 + 16; x++) for (int z = z0; z < z0 + 16; z++) {
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
            if (!level.getBiome(at.set(x, y, z)).is(BogPoolsFeature.PEAT_BOG)) continue;
            BlockState ground = level.getBlockState(at.set(x, y - 1, z));
            if (!ground.is(BlockTags.DIRT) && !ground.is(Blocks.MOSS_BLOCK)) continue;
            BlockState there = level.getBlockState(at.set(x, y, z));
            if (!there.isAir() && !there.is(Blocks.SHORT_GRASS)) continue;
            double grove = AgedTreeFeature.soft(seed ^ 0x9EACL, x / 23.0, z / 23.0);
            double roll = rnd.nextDouble();
            // (Trees only where the peat is dry: in groups, with wide empty ground between.)
            if (grove > 0.7 && roll < 0.035) {
                any |= AgedTreeFeature.grow(level, rnd, at.immutable(), rnd.nextInt(3) == 0 ? TreeShapes.Kind.PINE : TreeShapes.Kind.SPRUCE, 0, List.of());
                continue;
            }
            if (roll < (grove > 0.55 ? 0.004 : 0.0008)) {
                if (snag(level, rnd, at.immutable())) any = true;
                continue;
            }
            double heath = AgedTreeFeature.soft(seed ^ 0x9EADL, x / 7.0, z / 7.0);
            BlockState plant = null;
            if (heath > 0.64) {
                plant = roll < 0.16 ? Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, rnd.nextInt(3) == 0 ? 3 : 1)
                        : roll < 0.42 ? Blocks.FERN.defaultBlockState() : roll < 0.5 ? Blocks.DEAD_BUSH.defaultBlockState() : null;
            } else if (heath < 0.34) {
                plant = roll < 0.3 ? Blocks.MOSS_CARPET.defaultBlockState() : null;
            } else if (roll < 0.3) {
                plant = Blocks.SHORT_GRASS.defaultBlockState();
            } else if (roll > 0.965 && AgedTreeFeature.soft(seed ^ 0x9EAEL, x / 11.0, z / 11.0) > 0.55) {
                plant = Blocks.AZURE_BLUET.defaultBlockState();
            }
            if (plant == null || !plant.canSurvive(level, at.set(x, y, z))) continue;
            level.setBlock(at, plant, Block.UPDATE_CLIENTS);
            any = true;
        }
        return any;
    }

    /** A dead tree: a thin bare stem, thinner towards the top, with a few short twigs. False where it has no room. */
    private static boolean snag(WorldGenLevel level, RandomSource rnd, BlockPos foot) {
        int high = 3 + rnd.nextInt(4);
        for (BlockPos p : BlockPos.betweenClosed(foot.offset(-2, 0, -2), foot.offset(2, high, 2))) {
            BlockState there = level.getBlockState(p);
            if (there.is(BlockTags.LOGS) || there.is(BlockTags.LEAVES) || p.getY() > foot.getY() + 1 && !there.isAir()) return false;
        }
        List<BlockPos> wood = new ArrayList<>();
        for (int h = 0; h < high; h++) put(level, wood, foot.above(h), 3 * h < high ? 4 : 3 * h < 2 * high ? 5 : 6);
        Direction way = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
        for (int h = high / 2; h < high - 1; h += 1 + rnd.nextInt(2)) {
            BlockPos twig = foot.above(h).relative(way);
            if (!level.getBlockState(twig).canBeReplaced()) continue;
            put(level, wood, twig, 6);
            // (A bend only a block away from the stem: next to it the two grew together into a square frame.)
            BlockPos end = twig.relative(way);
            if (rnd.nextInt(5) < 2 && level.getBlockState(end).canBeReplaced()) {
                put(level, wood, end, 6);
                if (rnd.nextBoolean() && level.isEmptyBlock(end.above())) put(level, wood, end.above(), 6);
            }
            way = rnd.nextBoolean() ? way.getOpposite() : way.getClockWise();
        }
        // (Joined only when all of it stands: else every block was a cube of its own, with gaps between.)
        for (BlockPos p : wood) level.setBlock(p, BranchBlock.joined(level.getBlockState(p), level, p), Block.UPDATE_CLIENTS);
        return true;
    }

    private static void put(WorldGenLevel level, List<BlockPos> wood, BlockPos at, int thin) {
        level.setBlock(at, Branches.of(Blocks.SPRUCE_LOG, thin), Block.UPDATE_CLIENTS);
        wood.add(at);
    }
}
