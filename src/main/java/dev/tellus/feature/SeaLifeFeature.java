package dev.tellus.feature;

import dev.tellus.engine.EngineSettings;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * What lives on the floor of the sea besides the game's own plants: reefs of coral with channels of sand between them in warm
 * water, meadows of seagrass on soft ground as deep as the light reaches, forests of kelp, thickest on rock.
 */
public final class SeaLifeFeature extends Feature<NoneFeatureConfiguration> {
    private static final int SEA = EngineSettings.SEA_LEVEL;
    /** Coral grows between these depths. */
    private static final int REEF_TOP = 3, REEF_FOOT = 30;
    private static final Block[] BLOCKS = {Blocks.TUBE_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK, Blocks.FIRE_CORAL_BLOCK, Blocks.HORN_CORAL_BLOCK};
    private static final Block[] CORALS = {Blocks.TUBE_CORAL, Blocks.BRAIN_CORAL, Blocks.BUBBLE_CORAL, Blocks.FIRE_CORAL, Blocks.HORN_CORAL};
    private static final Block[] FANS = {Blocks.TUBE_CORAL_FAN, Blocks.BRAIN_CORAL_FAN, Blocks.BUBBLE_CORAL_FAN, Blocks.FIRE_CORAL_FAN, Blocks.HORN_CORAL_FAN};
    private static final Block[] WALLS = {Blocks.TUBE_CORAL_WALL_FAN, Blocks.BRAIN_CORAL_WALL_FAN, Blocks.BUBBLE_CORAL_WALL_FAN, Blocks.FIRE_CORAL_WALL_FAN, Blocks.HORN_CORAL_WALL_FAN};

    public SeaLifeFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        long seed = level.getSeed();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + 16; x++) for (int z = z0; z < z0 + 16; z++) {
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z), depth = SEA - y;
            if (depth < 2 || depth > 44 || !level.getBlockState(at.set(x, y, z)).is(Blocks.WATER)) continue;
            // (The land as it was laid out, every four blocks: the ragged edges of the game cost more than all the plants.)
            Holder<Biome> sea = level.getNoiseBiome(x >> 2, y >> 2, z >> 2);
            boolean warm = sea.is(Biomes.WARM_OCEAN), mild = sea.is(Biomes.LUKEWARM_OCEAN) || sea.is(Biomes.DEEP_LUKEWARM_OCEAN);
            BlockState ground = level.getBlockState(at.set(x, y - 1, z));
            if ((warm || mild) && depth > REEF_TOP && depth < REEF_FOOT && reef(level, rnd, seed, x, y, z, depth, warm, ground)) continue;
            boolean soft = ground.is(BlockTags.SAND) || ground.is(BlockTags.DIRT) || ground.is(Blocks.CLAY) || ground.is(Blocks.GRAVEL);
            boolean icy = sea.is(Biomes.FROZEN_OCEAN) || sea.is(Biomes.DEEP_FROZEN_OCEAN);
            // (Not on the walls of a monument or a wreck.)
            boolean rock = ground.is(BlockTags.BASE_STONE_OVERWORLD) || ground.is(Blocks.COBBLESTONE) || ground.is(Blocks.MOSSY_COBBLESTONE) || ground.is(Blocks.SANDSTONE);
            if (icy || !soft && !rock) continue;
            // Meadows: dense inside, thin at their edges, on soft ground only.
            double meadow = 0.7 * AgedTreeFeature.soft(seed ^ 0x5EB1L, x / 44.0, z / 44.0) + 0.3 * AgedTreeFeature.soft(seed ^ 0x5EB2L, x / 11.0, z / 11.0);
            if (soft && depth <= 17 && !ground.is(Blocks.GRAVEL) && meadow > 0.58) {
                if (rnd.nextDouble() < Math.min(0.8, 6 * (meadow - 0.58))) grass(level, x, y, z, depth > 3 && rnd.nextDouble() < 0.25 + 1.4 * (meadow - 0.6));
                continue;
            }
            if (warm || depth < 6 || depth > 36) continue;
            double forest = 0.75 * AgedTreeFeature.soft(seed ^ 0x5EB3L, x / 58.0, z / 58.0) + 0.25 * AgedTreeFeature.soft(seed ^ 0x5EB4L, x / 13.0, z / 13.0);
            if (forest > (soft ? 0.62 : 0.46) && rnd.nextDouble() < (mild ? 0.07 : 0.16)) kelp(level, rnd, x, y, z, depth);
            else if (!soft && rnd.nextInt(7) == 0) grass(level, x, y, z, false);
        }
        return true;
    }

    private static boolean water(WorldGenLevel level, BlockPos at) {
        return level.getBlockState(at).is(Blocks.WATER);
    }

    private static void grass(WorldGenLevel level, int x, int y, int z, boolean tall) {
        BlockPos at = new BlockPos(x, y, z);
        if (!water(level, at) || !Blocks.SEAGRASS.defaultBlockState().canSurvive(level, at)) return;
        if (tall && water(level, at.above())) {
            BlockState low = Blocks.TALL_SEAGRASS.defaultBlockState();
            level.setBlock(at, low, Block.UPDATE_CLIENTS);
            level.setBlock(at.above(), low.setValue(TallSeagrassBlock.HALF, DoubleBlockHalf.UPPER), Block.UPDATE_CLIENTS);
        } else {
            level.setBlock(at, Blocks.SEAGRASS.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static void kelp(WorldGenLevel level, RandomSource rnd, int x, int y, int z, int depth) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(x, y, z);
        if (!water(level, at) || !Blocks.KELP.defaultBlockState().canSurvive(level, at)) return;
        int high = Math.max(2, Math.min(depth - 2, (int) (depth * (0.35 + 0.55 * rnd.nextDouble()))));
        for (int h = 0; h < high; h++) {
            at.set(x, y + h, z);
            boolean last = h == high - 1 || !water(level, at.above());
            level.setBlock(at, last ? Blocks.KELP.defaultBlockState().setValue(KelpBlock.AGE, 20 + rnd.nextInt(5)) : Blocks.KELP_PLANT.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (last) return;
        }
    }

    /** One column of a coral reef; false where none grows. */
    private static boolean reef(WorldGenLevel level, RandomSource rnd, long seed, int x, int y, int z, int depth, boolean warm, BlockState ground) {
        // Reefs lie in regions, and there in knolls with channels of sand between them.
        double region = AgedTreeFeature.soft(seed ^ 0x5EC1L, x / 170.0, z / 170.0), from = warm ? 0.42 : 0.66;
        if (region < from) return false;
        double wx = x + 7 * AgedTreeFeature.soft(seed ^ 0x5EC2L, x / 9.0, z / 9.0), wz = z + 7 * AgedTreeFeature.soft(seed ^ 0x5EC3L, x / 9.0, z / 9.0);
        double knoll = 0.72 * AgedTreeFeature.soft(seed ^ 0x5EC4L, wx / 17.0, wz / 17.0) + 0.28 * AgedTreeFeature.soft(seed ^ 0x5EC5L, wx / 5.0, wz / 5.0);
        double in = Math.min(1, 5 * (region - from)) * (knoll - 0.57) * 3.6;
        // (Fewer towards the depth.)
        in -= 0.5 * Math.max(0, depth - 18) / 12.0;
        if (in <= 0) {
            // Rubble and a few single corals around a knoll.
            if (in > -0.22 && rnd.nextInt(14) == 0) return top(level, rnd, x, y, z, kind(seed, x, z), warm);
            return false;
        }
        if (!ground.is(BlockTags.SAND) && !ground.is(Blocks.GRAVEL) && !ground.is(Blocks.CLAY) && !ground.is(BlockTags.BASE_STONE_OVERWORLD) && !ground.is(Blocks.COBBLESTONE) && !ground.is(Blocks.MOSSY_COBBLESTONE)) return false;
        int high = (int) Math.min(depth - REEF_TOP, Math.round(7.5 * in * (0.75 + 0.5 * AgedTreeFeature.soft(seed ^ 0x5EC6L, x / 2.6, z / 2.6))));
        int kind = kind(seed, x, z);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int h = 0; h < high; h++) {
            if (!water(level, at.set(x, y + h, z))) return true;
            // The skin lives, the heart of a knoll is old limestone.
            boolean skin = h >= high - 2;
            BlockState s = skin ? BLOCKS[rnd.nextInt(9) == 0 ? rnd.nextInt(5) : kind].defaultBlockState()
                    : (AgedTreeFeature.soft(seed ^ 0x5EC7L, x / 3.0 + h / 2, z / 3.0) < 0.55 ? Blocks.CALCITE : Blocks.SANDSTONE).defaultBlockState();
            level.setBlock(at, s, Block.UPDATE_CLIENTS);
        }
        if (high > 0 && rnd.nextInt(3) == 0) {
            // Fans on the sides that are open already.
            Direction side = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
            BlockPos fan = new BlockPos(x, y + high - 1, z).relative(side);
            if ((fan.getX() >> 4) == (x >> 4) && (fan.getZ() >> 4) == (z >> 4) && (side == Direction.WEST || side == Direction.NORTH) && water(level, fan)) {
                level.setBlock(fan, WALLS[rnd.nextInt(3) == 0 ? rnd.nextInt(5) : kind].defaultBlockState().setValue(BaseCoralWallFanBlock.FACING, side), Block.UPDATE_CLIENTS);
            }
        }
        if (rnd.nextDouble() < 0.55) top(level, rnd, x, y + high, z, kind, warm);
        return true;
    }

    /** Which coral is the most common here: patches of a few blocks each. */
    private static int kind(long seed, int x, int z) {
        double a = AgedTreeFeature.soft(seed ^ 0x5EC8L, x / 6.0, z / 6.0), b = AgedTreeFeature.soft(seed ^ 0x5EC9L, x / 6.0, z / 6.0);
        return a < 0.4 ? b < 0.5 ? 0 : 1 : a > 0.6 ? b < 0.5 ? 2 : 3 : 4;
    }

    private static boolean top(WorldGenLevel level, RandomSource rnd, int x, int y, int z, int kind, boolean warm) {
        BlockPos at = new BlockPos(x, y, z);
        if (!water(level, at) || !water(level, at.above()) || !level.getBlockState(at.below()).isFaceSturdy(level, at.below(), Direction.UP)) return false;
        int roll = rnd.nextInt(100), k = rnd.nextInt(4) == 0 ? rnd.nextInt(5) : kind;
        BlockState s = roll < 48 ? CORALS[k].defaultBlockState() : roll < 82 ? FANS[k].defaultBlockState()
                : warm || roll < 90 ? Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.PICKLES, 1 + rnd.nextInt(4)) : Blocks.SEAGRASS.defaultBlockState();
        level.setBlock(at, s, Block.UPDATE_CLIENTS);
        return true;
    }
}
