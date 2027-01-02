package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/** Keeps the game's springs and pools of lava to the caves: water well below the ground, lava only far down. In the open they poured out of cliffs. Its great
 * pillars of dripstone stay below the sea: higher up they stood in the rivers that go through a mountain. */
final class DeepSpring extends PlacementModifier {
    private static final PlacementModifierType<DeepSpring> TYPE = () -> MapCodec.unit(() -> new DeepSpring(Integer.MAX_VALUE, true));
    /** Lava lies below this; so much rock is over a spring of water, on every side of it. */
    private static final int LAVA = -65, PILLARS = 50, COVER = 14;

    /** Nothing stands higher; with {@code cover} the rock around counts too. */
    private final int highest;
    private final boolean cover;

    private DeepSpring(int highest, boolean cover) {
        this.highest = highest;
        this.cover = cover;
    }

    static Holder<PlacedFeature> water(PlacedFeature p) {
        return with(p, new DeepSpring(Integer.MAX_VALUE, true));
    }

    static Holder<PlacedFeature> lava(PlacedFeature p) {
        return with(p, new DeepSpring(LAVA, true));
    }

    static Holder<PlacedFeature> pillar(PlacedFeature p) {
        return with(p, new DeepSpring(PILLARS, false));
    }

    private static Holder<PlacedFeature> with(PlacedFeature p, DeepSpring step) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        int at = steps.size();
        while (at > 0 && steps.get(at - 1) instanceof BiomeFilter) at--;
        steps.add(at, step);
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    @Override
    public Stream<BlockPos> getPositions(PlacementContext context, RandomSource random, BlockPos pos) {
        if (pos.getY() > highest) return Stream.empty();
        for (int q = 0; cover && q < 4; q++) {
            int x = pos.getX() + (q < 2 ? 12 : -12), z = pos.getZ() + (q % 2 == 0 ? 12 : -12);
            if (pos.getY() > context.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - COVER) return Stream.empty();
        }
        return Stream.of(pos);
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }
}
