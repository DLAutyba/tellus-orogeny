package dev.tellus.feature;

import dev.tellus.world.TellusBiomeSource;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/** Where woods end: asked by the trees inside, which get thinner and younger there, and by the meadow outside. */
final class WoodEdge {
    /** So far out a wood sends its trees. */
    static final int REACH = 40;
    /** Steps to look around in, x and z in turn, nearest first (fields of 8 blocks). */
    private static final int[] RINGS;

    static {
        java.util.List<int[]> all = new java.util.ArrayList<>();
        for (int i = -5; i <= 5; i++) for (int j = -5; j <= 5; j++) if (i * i + j * j <= 26) all.add(new int[] {i, j});
        all.sort(java.util.Comparator.comparingInt(q -> q[0] * q[0] + q[1] * q[1]));
        RINGS = all.stream().flatMapToInt(q -> java.util.stream.IntStream.of(8 * q[0], 8 * q[1])).toArray();
    }

    private WoodEdge() {}

    static boolean wood(Holder<Biome> b) {
        return (b.is(BiomeTags.IS_FOREST) || b.is(BiomeTags.IS_TAIGA) || b.is(BiomeTags.IS_JUNGLE)) && !b.is(Biomes.SNOWY_TAIGA) && !b.is(Biomes.GROVE);
    }

    static boolean open(Holder<Biome> b) {
        return !b.is(BiomeTags.IS_FOREST) && !b.is(BiomeTags.IS_TAIGA) && !b.is(BiomeTags.IS_JUNGLE) && !b.is(BiomeTags.IS_RIVER) && !b.is(BiomeTags.IS_BEACH);
    }

    /** Whether open land lies within some twelve blocks of a place in a wood. */
    static boolean outer(TellusBiomeSource b, int x, int z) {
        return open(b.around(x + 12, z)) || open(b.around(x - 12, z)) || open(b.around(x, z + 12)) || open(b.around(x, z - 12));
    }

    /** The nearest wood and how far away its field lies: {x, z, distance}, null when there is none within reach. */
    static int[] nearest(TellusBiomeSource b, int x, int z) {
        for (int k = 0; k < RINGS.length; k += 2) {
            int px = x + RINGS[k], pz = z + RINGS[k + 1];
            if (!wood(b.around(px, pz))) continue;
            // (To the near side of that field, not to its middle.)
            int fx = (px >> 3 << 3) + 4, fz = (pz >> 3 << 3) + 4;
            double dx = Math.max(0, Math.abs(x + 0.5 - fx) - 4), dz = Math.max(0, Math.abs(z + 0.5 - fz) - 4);
            return new int[] {px, pz, (int) Math.sqrt(dx * dx + dz * dz)};
        }
        return null;
    }
}
