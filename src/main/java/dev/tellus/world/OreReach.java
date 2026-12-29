package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.PlacementModifierType;

/**
 * Drops the tries of an ore vein that would hang in the air. The game makes about a hundred of them
 * per chunk (iron up to 384, coal up to the top of the world) and looks at every column around each
 * one before it gives up; without C2ME all chunks wait in one line for that. What is left out would
 * never have placed a block.
 */
final class OreReach extends PlacementFilter {
    private static final PlacementModifierType<OreReach> TYPE = () -> MapCodec.unit(() -> new OreReach(0));
    private static final ThreadLocal<Ground> GROUND = ThreadLocal.withInitial(Ground::new);

    /** How far a vein reaches down and to the sides (as in OreFeature.place). */
    private final int down, side;

    private OreReach(int size) {
        int i = Mth.ceil((size / 16.0F * 2.0F + 1.0F) / 2.0F);
        down = 2 + i;
        side = Mth.ceil(size / 8.0F) + i;
    }

    static boolean isOre(PlacedFeature p) {
        return p.feature().value().feature() == Feature.ORE && p.feature().value().config() instanceof OreConfiguration;
    }

    /** The same ore with the filter before its biome check, and set by {@link QuickOre}. */
    static Holder<PlacedFeature> on(PlacedFeature p) {
        OreConfiguration ore = (OreConfiguration) p.feature().value().config();
        List<PlacementModifier> steps = new ArrayList<>(p.placement());
        int at = steps.size();
        while (at > 0 && steps.get(at - 1) instanceof BiomeFilter) at--;
        steps.add(at, new OreReach(ore.size));
        OreCountry country = OreCountry.of(ore);
        if (country != null) steps.add(at, country);
        return Holder.direct(new PlacedFeature(Holder.direct(new ConfiguredFeature<>(QuickOre.ORE, ore)), List.copyOf(steps)));
    }

    @Override
    protected boolean shouldPlace(PlacementContext context, RandomSource random, BlockPos pos) {
        WorldGenLevel level = context.getLevel();
        if (!(level instanceof WorldGenRegion region)) return true;
        Ground g = GROUND.get();
        if (g.of.get() != region) g.read(region);
        return pos.getY() - down <= g.top(pos.getX() - side, pos.getZ() - side, pos.getX() + side, pos.getZ() + side);
    }

    @Override
    public PlacementModifierType<?> type() {
        return TYPE;
    }

    /** Highest ground of each 8 x 8 blocks in the chunk being decorated and the eight around it. */
    private static final class Ground {
        WeakReference<WorldGenRegion> of = new WeakReference<>(null);
        final int[] top = new int[36];
        int x0, z0;

        void read(WorldGenRegion region) {
            ChunkPos c = region.getCenter();
            x0 = c.getMinBlockX() - 16;
            z0 = c.getMinBlockZ() - 16;
            for (int k = 0; k < 36; k++) {
                ChunkAccess chunk = region.getChunk(c.x - 1 + k % 6 / 2, c.z - 1 + k / 12);
                int bx = k % 2 * 8, bz = k / 6 % 2 * 8, max = Integer.MIN_VALUE;
                for (int i = 0; i < 64; i++) {
                    // (+ 1: the region gives the first free block, the chunk the highest taken one.)
                    max = Math.max(max, chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, bx + i % 8, bz + i / 8) + 1);
                }
                top[k] = max;
            }
            of = new WeakReference<>(region);
        }

        int top(int xa, int za, int xb, int zb) {
            int ia = (xa - x0) >> 3, ib = (xb - x0) >> 3, ja = (za - z0) >> 3, jb = (zb - z0) >> 3;
            if (ia < 0 || ja < 0 || ib > 5 || jb > 5) return Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int j = ja; j <= jb; j++) for (int i = ia; i <= ib; i++) max = Math.max(max, top[j * 6 + i]);
            return max;
        }
    }
}
