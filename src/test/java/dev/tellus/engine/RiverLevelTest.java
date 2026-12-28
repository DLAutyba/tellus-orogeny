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

    private static List<RiverPiece> calmRivers(TerrainEngine e) {
        List<RiverPiece> all = new ArrayList<>();
        e.hydrology().forEachRiver(-R, -R, R, R, p -> {
            if (p.steep < 0.4 && !p.falls() && !p.coastal && !p.trib && p.w[p.segs / 2] >= 7) all.add(p);
        });
        return all;
    }

    @Test
    void lowlandRiversKeepTheirLevel() {
        for (long seed : SEEDS) {
            List<RiverPiece> all = calmRivers(new TerrainEngine(seed, EngineSettings.defaults()));
            int level = 0;
            for (RiverPiece p : all) {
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
            for (RiverPiece p : calmRivers(e)) {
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

    /** Falling water has rock on both sides of it: with the pool reaching around its lip it stood out of the wall like a box of water. */
    @Test
    void fallsStandInTheirRock() {
        TerrainEngine e = new TerrainEngine(SEEDS[2], EngineSettings.defaults());
        java.util.Set<Long> chunks = new java.util.HashSet<>();
        e.hydrology().forEachRiver(-4200, -4200, 4200, 4200, p -> {
            if (p.dry || p.stepAt == null && !p.falls()) return;
            for (int k = 0; k <= p.segs; k++) chunks.add((long) Math.floorDiv((int) p.x[k], 16) << 32 | Math.floorDiv((int) p.z[k], 16) & 0xffffffffL);
        });
        // (Down a slope the water stands lower from column to column: there the banks count, see below.)
        List<double[]> slopes = new ArrayList<>();
        e.hydrology().forEachRiver(-4400, -4400, 4400, 4400, p -> {
            for (FallProfile q : new FallProfile[]{p.pa, p.pb}) for (int i = 0; q != null && q.kind == FallProfile.SLOPE && i < q.at.length; i++) {
                double tg = q == p.pa ? q.at[i] - 0.5 : p.trib ? 0.5 + 0.5 * q.at[i] : 0.5 + q.at[i];
                if (q.run[i] < 3 || tg < 0 || tg > 1) continue;
                int k = (int) Math.round(tg * p.segs);
                synchronized (slopes) {
                    slopes.add(new double[]{p.x[k], p.z[k], q.run[i] + 6});
                }
            }
        });
        int[] ends = new int[4];
        new ArrayList<>(chunks).parallelStream().forEach(q -> {
            int d = 18, held = 0, spilt = 0, x0 = (int) (q >> 32) * 16 - 1, z0 = (int) (long) q * 16 - 1, open = 0, closed = 0;
            TerrainEngine.Column c = new TerrainEngine.Column();
            double[] h = new double[d * d];
            int[] water = new int[d * d], step = {1, d, -1, -d};
            for (int k = 0; k < d * d; k++) {
                e.sample(x0 + k % d, z0 + k / d, c);
                h[k] = c.height;
                water[k] = c.waterTop;
            }
            for (int z = 1; z <= 16; z++) for (int x = 1; x <= 16; x++) {
                int k = z * d + x, from = -1;
                if (!wet(h, water, k)) continue;
                // (The banks of a slope hold the water of the next block up.)
                int px = x0 + x, pz = z0 + z;
                if (slopes.stream().anyMatch(u -> Math.hypot(u[0] - px, u[1] - pz) < u[2])) {
                    for (int s = 0; s < 4; s++) {
                        if (wet(h, water, k + step[s])) continue;
                        if (Math.floor(h[k + step[s]]) >= water[k] - 1) held++;
                        else spilt++;
                    }
                    continue;
                }
                for (int s = 0; s < 4; s++) if (wet(h, water, k + step[s]) && water[k + step[s]] >= water[k] + 3) from = s;
                if (from < 0) continue;
                int up = water[k + step[from]];
                for (int side = 1; side < 4; side += 2) {
                    int m = k + step[(from + side) % 4], behind = m + step[from];
                    // (More of the same fall, or the river above it.)
                    if (wet(h, water, m) && (water[m] == up || behind >= 0 && behind < d * d && wet(h, water, behind) && water[behind] == up)) continue;
                    if (!wet(h, water, m) && Math.floor(h[m]) >= up - 1 || wet(h, water, m) && z > 1 && z < 16 && x > 1 && x < 16 && Surface.shoulder(h, water, m, d) >= up - 1) closed++;
                    else open++;
                }
            }
            synchronized (ends) {
                ends[0] += open;
                ends[1] += closed;
                ends[2] += spilt;
                ends[3] += held;
            }
        });
        System.out.printf("sides of sheer falls: %d open, %d in the rock; banks of slopes: %d too low, %d hold%n", ends[0], ends[1], ends[2], ends[3]);
        // (Until 0.8.13 every fall was sheer and 55 of about 180 sides stood free. Few are now: their number counts, not their share.)
        // (Since 0.8.19 there are canyons here with three falls of 10 to 22 blocks. The rock stands close on both sides of them; what counts
        // as open are the steps inside the tumbling water. Looked at block by block on 2026-12-27.)
        assertTrue(ends[0] <= 70, ends[0] + " sides of sheer falls stand free");
        assertTrue(ends[3] > 300, "too few slopes: " + ends[3]);
        assertTrue(ends[2] <= 0.01 * ends[3], ends[2] + " of " + (ends[2] + ends[3]) + " blocks of the banks of slopes are lower than the water");
    }

    private static boolean wet(double[] h, int[] water, int k) {
        return water[k] > Math.floor(h[k]);
    }

    /** Along the rivers of a desert there is green country here and there: their water reaches the roots of trees. */
    @Test
    void riversMakeTheDesertGreen() {
        int[] n = new int[2], wet = new int[1];
        for (long seed : new long[]{-6758650119335157449L}) { // (a world with a big desert near its middle)
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            e.hydrology().forEachRiver(-R, -4000, -1000, 4000, p -> {
                int k = p.segs / 2;
                if (p.dry || p.falls() || p.w[k] < 3.5) return;
                double dx = p.x[k + 1] - p.x[k], dz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(dx, dz));
                for (int side = -1; side <= 1; side += 2) {
                    double far = side * (p.w[k] * 0.5 + 130), near = side * (p.w[k] * 0.5 + 7);
                    if (biome(e, c, p.x[k] - dz / l * far, p.z[k] + dx / l * far) != Biomes.DESERT) continue;
                    n[0]++;
                    int b = biome(e, c, p.x[k] - dz / l * near, p.z[k] + dx / l * near);
                    if (b != Biomes.DESERT) n[1]++;
                    // (Dry grassland with acacias, not green meadows and woods: the air stays dry.)
                    if (b == Biomes.PLAINS || b == Biomes.FOREST || b == Biomes.FLOWER_FOREST || b == Biomes.BIRCH_FOREST) wet[0]++;
                }
            });
        }
        System.out.printf("banks in the desert: %d, green %d, meadow or wood %d%n", n[0], n[1], wet[0]);
        assertTrue(wet[0] <= 0.05 * n[0], wet[0] + " banks in the desert are meadows or woods");
        assertTrue(n[0] > 60, "too few rivers in deserts: " + n[0]);
        assertTrue(n[1] >= 0.4 * n[0] && n[1] <= 0.95 * n[0], n[1] + " of " + n[0] + " banks in the desert are green");
    }

    private static int biome(TerrainEngine e, TerrainEngine.Column c, double x, double z) {
        e.sample((int) x, (int) z, c);
        return e.biome((int) x, (int) z, c);
    }
}
