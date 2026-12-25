package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The level of calm rivers and the land beside them: they keep one level for a long way and come
 * down in few places, their banks are not all the same height, and flooded land holds its water.
 */
class RiverLevelTest {
    private static final long[] SEEDS = {12345, 42, 502383406729115088L};
    private static final int R = 9000;

    private static List<Hydrology.Piece> calmRivers(TerrainEngine e) {
        List<Hydrology.Piece> all = new ArrayList<>();
        e.hydrology().forEachRiver(-R, -R, R, R, p -> {
            if (p.steep < 0.4 && !p.falls() && !p.coastal && !p.trib && p.w[p.segs / 2] >= 7) all.add(p);
        });
        return all;
    }

    @Test
    void lowlandRiversKeepTheirLevel() {
        for (long seed : SEEDS) {
            List<Hydrology.Piece> all = calmRivers(new TerrainEngine(seed, EngineSettings.defaults()));
            int level = 0;
            for (Hydrology.Piece p : all) {
                if (Math.floor(p.surface(0, 0, false)) == Math.floor(p.surface(1, 0, false))) level++;
            }
            System.out.printf("seed %d: %d of %d calm pieces without a step%n", seed, level, all.size());
            assertTrue(all.size() > 100, "too few rivers: " + all.size());
            assertTrue(level >= 0.8 * all.size(), "only " + level + " of " + all.size() + " pieces of calm rivers are level");
        }
    }

    @Test
    void banksDependOnThePlace() {
        // Three blocks from the water: flooded, level with it, one block above, two and more.
        int[] n = new int[5], swamp = new int[2];
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (Hydrology.Piece p : calmRivers(e)) {
                for (int k = 1; k < p.segs; k += 3) {
                    double dx = p.x[k + 1] - p.x[k], dz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(dx, dz));
                    int water = (int) Math.floor(p.surface((double) k / p.segs, 0, true));
                    for (int side = -1; side <= 1; side += 2) {
                        double o = side * (p.w[k] * 0.5 + 3);
                        e.sample((int) Math.floor(p.x[k] - dz / l * o), (int) Math.floor(p.z[k] + dx / l * o), c);
                        if (c.lake || c.riverWidth > 0) continue;
                        // Columns are solid up to floor(height); the water's top block is waterTop.
                        int over = (int) Math.floor(c.height) - water;
                        e.biome((int) Math.floor(p.x[k] - dz / l * o), (int) Math.floor(p.z[k] + dx / l * o), c);
                        boolean boggy = c.country == Biomes.SWAMP || c.country == Biomes.MANGROVE;
                        if (boggy) swamp[0]++;
                        if (boggy && c.waterTop > Math.floor(c.height)) swamp[1]++;
                        if (c.waterTop > Math.floor(c.height)) n[0]++;
                        else if (over < 0) n[4]++;
                        else n[1 + Math.min(2, over)]++;
                    }
                }
            }
        }
        double all = Arrays.stream(n).sum();
        System.out.printf("banks: %.1f%% flooded, %.1f%% level, %.1f%% one up, %.1f%% higher, %.1f%% below%n",
                100 * n[0] / all, 100 * n[1] / all, 100 * n[2] / all, 100 * n[3] / all, 100 * n[4] / all);
        System.out.printf("of %d banks in swamps %d flooded%n", swamp[0], swamp[1]);
        // Water stands beside the rivers of swamps, and hardly anywhere else: there it looked like puddles.
        assertTrue(swamp[1] >= 0.2 * swamp[0] && swamp[1] <= 0.8 * swamp[0], "flooded banks in swamps: " + swamp[1] + " of " + swamp[0]);
        assertTrue(n[0] - swamp[1] <= 0.02 * all, "flooded banks elsewhere: " + Arrays.toString(n) + ", in swamps " + swamp[1]);
        assertTrue(n[1] >= 0.15 * all, "banks level with the water: " + Arrays.toString(n));
        assertTrue(n[2] >= 0.15 * all, "banks one block up: " + Arrays.toString(n));
        assertTrue(n[3] >= 0.10 * all, "higher banks: " + Arrays.toString(n));
        assertTrue(n[4] <= 0.01 * all, "dry banks below the water: " + Arrays.toString(n));
    }

    @Test
    void floodedLandHoldsItsWater() {
        java.util.concurrent.atomic.LongAdder count = new java.util.concurrent.atomic.LongAdder();
        List<String> leaks = java.util.Collections.synchronizedList(new ArrayList<>());
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            int n = 160;
            // (Flooded land is rare, by one river in thirty: a sample of all rivers met it by luck only.)
            calmRivers(e).parallelStream().forEach(p -> {
                TerrainEngine.Column c = new TerrainEngine.Column();
                int[] g = new int[n * n], w = new int[n * n];
                boolean[] f = new boolean[n * n];
                int x0 = (int) p.x[p.segs / 2] - n / 2, z0 = (int) p.z[p.segs / 2] - n / 2;
                boolean any = false;
                for (int k = 0; k < 400 && !any; k++) {
                    e.sample(x0 + k % 20 * 8, z0 + k / 20 * 8, c);
                    any = c.flood;
                }
                if (!any) return;
                for (int k = 0; k < n * n; k++) {
                    e.sample(x0 + k % n, z0 + k / n, c);
                    g[k] = (int) Math.floor(c.height);
                    w[k] = c.waterTop > g[k] ? c.waterTop : Integer.MIN_VALUE;
                    f[k] = c.flood;
                }
                for (int k = 0; k < n * n; k++) {
                    if (!f[k]) continue;
                    count.increment();
                    if (w[k] == Integer.MIN_VALUE || w[k] - g[k] > 2) leaks.add("depth " + (w[k] - g[k]) + " at " + (x0 + k % n) + "," + (z0 + k / n));
                    for (int d = 0; d < 4; d++) {
                        int x = k % n + (d == 0 ? 1 : d == 1 ? -1 : 0), z = k / n + (d == 2 ? 1 : d == 3 ? -1 : 0);
                        if (x < 0 || z < 0 || x >= n || z >= n) continue;
                        int m = z * n + x, top = Math.max(g[m], w[m]);
                        if (top < w[k]) leaks.add(seed + " water " + w[k] + " beside " + top + " at " + (x0 + x) + "," + (z0 + z));
                    }
                }
            });
        }
        long flooded = count.sum();
        System.out.printf("flooded land: %d columns, %d open sides%n", flooded, leaks.size());
        assertTrue(flooded > 1000, "hardly any flooded land: " + flooded);
        assertTrue(leaks.size() <= flooded / 500, leaks.size() + " leaks of flooded land, first: " + (leaks.isEmpty() ? "" : leaks.get(0)));
    }
}
