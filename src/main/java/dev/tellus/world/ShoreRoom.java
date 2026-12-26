package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.placement.VegetationPlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;
import net.minecraft.world.level.levelgen.placement.RarityFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Plants by the water. Trees keep a few blocks away from it: trunks stood right in the edge of the rivers. And sugar
 * cane grows here and there only: Tellus has many more shores than the game counts on, and with its chances every
 * river ran between two hedges of cane.
 */
public final class ShoreRoom extends PlacementFilter {
    private static final PlacementModifierType<ShoreRoom> TYPE = () -> MapCodec.unit(ShoreRoom::new);
    private static final Set<ResourceKey<PlacedFeature>> CANE = Set.of(VegetationPlacements.PATCH_SUGAR_CANE, VegetationPlacements.PATCH_SUGAR_CANE_DESERT,
            VegetationPlacements.PATCH_SUGAR_CANE_BADLANDS, VegetationPlacements.PATCH_SUGAR_CANE_SWAMP);
    /** One patch of cane out of so many is left. */
    private static final int FEW = 6;

    /** The columns around a trunk that must be dry, x and z in turn. */
    private static final int[] AROUND = {1, 0, -1, 0, 0, 1, 0, -1, 1, 1, 1, -1, -1, 1, -1, -1, 2, 0, -2, 0, 0, 2, 0, -2,
            2, 1, 2, -1, -2, 1, -2, -1, 1, 2, -1, 2, 1, -2, -1, -2, 3, 0, -3, 0, 0, 3, 0, -3};

    private ShoreRoom() {}

    static boolean isTree(PlacedFeature p) {
        return p.getFeatures().anyMatch(f -> f.config() instanceof TreeConfiguration);
    }

    static boolean isCane(Holder<PlacedFeature> f) {
        return f.unwrapKey().filter(CANE::contains).isPresent();
    }

    /** The same trees, but none by the water, and grown the Tellus way: in four ages and sixteen shapes. */
    static Holder<PlacedFeature> tree(PlacedFeature p) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        int at = steps.size();
        while (at > 0 && steps.get(at - 1) instanceof BiomeFilter) at--;
        steps.add(at, new ShoreRoom());
        return Holder.direct(new PlacedFeature(dev.tellus.feature.AgedTreeFeature.swap(p.feature()), List.copyOf(steps)));
    }

    /** Trees of a swamp: they may stand in the water. */
    static Holder<PlacedFeature> swampTree(PlacedFeature p) {
        return Holder.direct(new PlacedFeature(dev.tellus.feature.AgedTreeFeature.swap(p.feature()), p.placement()));
    }

    /** The same cane, but in fewer places. */
    static Holder<PlacedFeature> cane(PlacedFeature p) {
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        steps.add(0, RarityFilter.onAverageOnceEvery(FEW));
        return Holder.direct(new PlacedFeature(p.feature(), List.copyOf(steps)));
    }

    /** Whether no water stands within two or three blocks of a column. */
    public static boolean dry(WorldGenLevel level, int x, int z) {
        for (int i = 0; i < AROUND.length; i += 2) {
            int px = x + AROUND[i], pz = z + AROUND[i + 1];
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, px, pz) > level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, px, pz)) return false;
        }
        return true;
    }

    @Override
    protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        return dry(context.getLevel(), pos.getX(), pos.getZ());
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }
}
