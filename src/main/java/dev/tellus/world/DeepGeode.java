package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/** Brings a geode down into the rock: the game counts on a sea floor at 30 or so, here it lies much deeper, and geodes lay open on it. */
final class DeepGeode extends PlacementModifier {
    private static final PlacementModifierType<DeepGeode> TYPE = () -> MapCodec.unit(DeepGeode::new);
    /** How far a geode reaches from its middle, and how much rock stays over it. */
    private static final int SIZE = 14, COVER = 4;

    static boolean isGeode(PlacedFeature p) {
        return p.feature().value().feature() == Feature.GEODE;
    }

    static Holder<PlacedFeature> on(PlacedFeature p) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        int at = steps.size();
        while (at > 0 && steps.get(at - 1) instanceof BiomeFilter) at--;
        steps.add(at, new DeepGeode());
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    @Override
    public Stream<BlockPos> getPositions(PlacementContext context, RandomSource random, BlockPos pos) {
        int ground = Integer.MAX_VALUE;
        for (int x = -SIZE; x <= SIZE; x += SIZE) {
            for (int z = -SIZE; z <= SIZE; z += SIZE) ground = Math.min(ground, context.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, pos.getX() + x, pos.getZ() + z));
        }
        int y = Math.min(pos.getY(), ground - SIZE - COVER);
        return y < context.getMinBuildHeight() + SIZE ? Stream.empty() : Stream.of(pos.atY(y));
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }
}
