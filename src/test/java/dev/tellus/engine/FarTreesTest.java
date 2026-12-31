package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The far woods of Distant Horizons are as thick at every detail, or the woods would thin out or close in on the way there. */
class FarTreesTest {
    @Test
    void coverIsTheSameAtEveryDetail() {
        for (int biome : new int[]{Biomes.FOREST, Biomes.TAIGA, Biomes.JUNGLE, Biomes.PLAINS}) {
            double fine = cover(biome, 1);
            assertTrue(fine > 0.03, Biomes.name(biome) + " has trees: " + fine);
            for (int step : new int[]{2, 4, 16, 32}) assertEquals(fine, cover(biome, step), 0.08, Biomes.name(biome) + " every " + step + " blocks");
        }
        assertEquals(0, cover(Biomes.DESERT, 1));
    }

    private static double cover(int biome, int step) {
        int n = 700, crowns = 0;
        for (int k = 0; k < n * n; k++) {
            long tree = FarTrees.at(biome, (k % n - n / 2) * step, (k / n - n / 2) * step, step);
            if (tree == 0) continue;
            crowns++;
            assertTrue(FarTrees.height(tree) >= FarTrees.leaves(tree) && FarTrees.leaves(tree) > 0 && FarTrees.height(tree) < 40);
        }
        return crowns / (double) (n * n);
    }
}
