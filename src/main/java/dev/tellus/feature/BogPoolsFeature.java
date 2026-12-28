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

    static final ResourceLocation PEAT_BOG = ResourceLocation.fromNamespaceAndPath("tellus_orogeny", "peat_bog");

    /**
     * Whether a pool of a peat bog lies here: long narrow ones in strings, one behind the other, bent a little, in some
     * parts of a bog only. From the place alone, so that chunks fit together.
     */
    static boolean string(long seed, int x, int z) {
        double turn = Math.PI * AgedTreeFeature.soft(seed ^ 0x9EA5L, x / 900.0, z / 900.0);
        double cos = Math.cos(Math.floor(turn * 4) * Math.PI / 4 + 0.3), sin = Math.sin(Math.floor(turn * 4) * Math.PI / 4 + 0.3);
        double px = x + 14 * (AgedTreeFeature.soft(seed ^ 0x9EA6L, x / 37.0, z / 37.0) - 0.5);
        double pz = z + 14 * (AgedTreeFeature.soft(seed ^ 0x9EA8L, x / 37.0, z / 37.0) - 0.5);
        double along = px * cos + pz * sin, across = pz * cos - px * sin;
        double field = AgedTreeFeature.soft(seed ^ 0x9EA9L, x / 74.0, z / 74.0);
        if (field < 0.48) return false;
        double pool = 0.8 * AgedTreeFeature.soft(seed ^ 0x9EAAL, along / 13.0, across / 4.2) + 0.2 * AgedTreeFeature.soft(seed ^ 0x9EABL, x / 2.7, z / 2.7);
        return pool > 0.68 - 0.05 * Math.min(1, (field - 0.48) * 5);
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
            boolean string = string(seed, x, z);
            if (wet < 0.54 && !string) continue;
            // (The heights before any feature: a pool dug next door does not count as a hole.)
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1 > y) continue;
            boolean held = true;
            for (Direction d : Direction.Plane.HORIZONTAL) held &= level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x + d.getStepX(), z + d.getStepZ()) - 1 >= y;
            if (!held) continue;
            Holder<Biome> b = level.getBiome(at.set(x, y, z));
            boolean peat = b.is(PEAT_BOG);
            if (!(peat ? string : wet >= 0.54 && bog(b) && (b.is(Biomes.SWAMP) || wet >= 0.66)) || !(soil(level, at) || peat && level.getBlockState(at).is(Blocks.MOSS_BLOCK)) || !level.getBlockState(at.set(x, y - 1, z)).is(BlockTags.DIRT)) continue;
            level.setBlock(at, Blocks.MUD.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(at.set(x, y, z), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (rnd.nextInt(peat ? 40 : 14) == 0) level.setBlock(at.set(x, y + 1, z), Blocks.LILY_PAD.defaultBlockState(), Block.UPDATE_CLIENTS);
            any = true;
        }
        return any;
    }

    private static boolean soil(WorldGenLevel level, BlockPos at) {
        return level.getBlockState(at).is(BlockTags.DIRT);
    }
}
