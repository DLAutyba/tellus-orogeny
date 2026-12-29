package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/**
 * The game's {@link BiomeFilter} with the same answer in less time. The game picks one of the eight cells of biomes around a
 * block by eight distances; nearly always all eight hold the same biome, and then there is nothing to pick.
 */
final class QuickBiome extends PlacementFilter {
    private static final PlacementModifierType<QuickBiome> TYPE = () -> MapCodec.unit(QuickBiome::new);

    /** The same feature with the quick filter, or the feature itself where it has none of the game's. */
    static Holder<PlacedFeature> on(PlacedFeature p) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        steps.replaceAll(s -> s.getClass() == BiomeFilter.class ? new QuickBiome() : s);
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    static boolean fits(PlacedFeature p) {
        for (PlacementModifier s : p.placement()) if (s.getClass() == BiomeFilter.class) return true;
        return false;
    }

    @Override
    protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        PlacedFeature feature = context.topFeature().orElseThrow(() -> new IllegalStateException("Tried to biome check an unregistered feature, or a feature that should not restrict the biome"));
        Holder<Biome> biome = context.getLevel() instanceof WorldGenRegion region ? around(region, pos) : null;
        if (biome == null) biome = context.getLevel().getBiome(pos);
        return context.generator().getBiomeGenerationSettings(biome).hasFeature(feature);
    }

    /** The biome of all eight cells, or null if they differ. */
    private static Holder<Biome> around(WorldGenRegion region, BlockPos pos) {
        int qx = pos.getX() - 2 >> 2, qy = pos.getY() - 2 >> 2, qz = pos.getZ() - 2 >> 2;
        Holder<Biome> one = null;
        for (int k = 0; k < 4; k++) {
            int x = qx + (k & 1), z = qz + (k >> 1);
            ChunkAccess chunk = region.getChunk(QuartPos.toSection(x), QuartPos.toSection(z));
            int low = QuartPos.fromBlock(chunk.getMinBuildHeight()), high = low + QuartPos.fromBlock(chunk.getHeight()) - 1;
            for (int up = 0; up < 2; up++) {
                int y = Mth.clamp(qy + up, low, high);
                Holder<Biome> here = chunk.getSection(chunk.getSectionIndex(QuartPos.toBlock(y))).getNoiseBiome(x & 3, y & 3, z & 3);
                if (one == null) one = here;
                else if (one != here) return null;
            }
        }
        return one;
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }
}
