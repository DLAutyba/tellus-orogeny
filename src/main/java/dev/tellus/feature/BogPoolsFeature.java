package dev.tellus.feature;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Still water in the hollows of a swamp: pools one block deep with ragged edges, a few in the wet meadow around it. Only
 * where the ground beside is as high, so that nothing runs out. One chunk at a time.
 */
public final class BogPoolsFeature extends Feature<NoneFeatureConfiguration> {
    static final ResourceLocation WET_MEADOW = ResourceLocation.fromNamespaceAndPath("tellus_orogeny", "wet_meadow");

    public BogPoolsFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    static boolean bog(Holder<Biome> b) {
        return b.is(Biomes.SWAMP) || b.is(WET_MEADOW);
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
            double wet = 0.62 * AgedTreeFeature.soft(seed ^ 0xB06L, x / 15.0, z / 15.0) + 0.38 * AgedTreeFeature.soft(seed ^ 0xB07L, x / 5.5, z / 5.5);
            if (wet < 0.54) continue;
            // (The heights before any feature: a pool dug next door does not count as a hole.)
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 > y) continue;
            boolean held = true;
            for (Direction d : Direction.Plane.HORIZONTAL) held &= level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x + d.getStepX(), z + d.getStepZ()) - 1 >= y;
            if (!held) continue;
            Holder<Biome> b = level.getBiome(at.set(x, y, z));
            if (!bog(b) || !b.is(Biomes.SWAMP) && wet < 0.66 || !soil(level, at) || !level.getBlockState(at.set(x, y - 1, z)).is(BlockTags.DIRT)) continue;
            level.setBlock(at, Blocks.MUD.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(at.set(x, y, z), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (rnd.nextInt(14) == 0) level.setBlock(at.set(x, y + 1, z), Blocks.LILY_PAD.defaultBlockState(), Block.UPDATE_CLIENTS);
            any = true;
        }
        return any;
    }

    private static boolean soil(WorldGenLevel level, BlockPos at) {
        return level.getBlockState(at).is(BlockTags.DIRT);
    }
}
