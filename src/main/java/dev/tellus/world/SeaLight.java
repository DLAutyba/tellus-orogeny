package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.MathUtil;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/** Kelp and seagrass grow where light comes down to them: thick on the shelf and on seamounts, ever thinner below, none in the deep. */
final class SeaLight extends PlacementFilter {
    private static final PlacementModifierType<SeaLight> TYPE = () -> MapCodec.unit(() -> new SeaLight(0, 0));

    /** Down to this many blocks under the sea all of them grow, and from there on only so few of them. */
    private final int bright;
    private final double left;

    private SeaLight(int bright, double left) {
        this.bright = bright;
        this.left = left;
    }

    static boolean isPlant(PlacedFeature p) {
        Feature<?> f = p.feature().value().feature();
        return f == Feature.KELP || f == Feature.SEAGRASS;
    }

    static Holder<PlacedFeature> on(PlacedFeature p) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        int at = steps.size();
        while (at > 0 && steps.get(at - 1) instanceof BiomeFilter) at--;
        steps.add(at, p.feature().value().feature() == Feature.KELP ? new SeaLight(34, 0) : new SeaLight(42, 0.1));
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    @Override
    protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        double dark = MathUtil.smoothstep(bright, bright + 34, EngineSettings.SEA_LEVEL - pos.getY());
        return dark <= 0 || random.nextDouble() < MathUtil.lerp(dark, 1, left);
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }
}
