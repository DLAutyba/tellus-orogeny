package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HydrologyTest {
    private static final long SEED = 12345;

    @Test
    void waterNeverFlowsUphillAndAlwaysEnds() {
        Hydrology h = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        int rivers = 0;
        for (int i = -90; i < 90; i += 3) {
            for (int j = -90; j < 90; j += 3) {
                long n = RiverNodes.id(i, j);
                if (h.drainage.ocean(n)) continue;
                if (h.levels.acc(n) >= RiverNodes.RIVER_MIN_ACC) rivers++;
                int steps = 0;
                for (long cur = n; cur != RiverNodes.NONE; cur = h.drainage.next(cur)) {
                    long nx = h.drainage.next(cur);
                    if (nx != RiverNodes.NONE && !h.drainage.ocean(nx)) {
                        assertTrue(h.levels.surf(nx) <= h.levels.surf(cur) + 1e-3, "uphill at " + RiverNodes.ni(cur) + "," + RiverNodes.nj(cur));
                        assertTrue(h.levels.acc(nx) >= h.levels.acc(cur) - 1e-3, "water lost at " + RiverNodes.ni(cur) + "," + RiverNodes.nj(cur));
                    }
                    assertTrue(++steps < 5000, "endless river from " + i + "," + j);
                }
            }
        }
        assertTrue(rivers > 50, "too few rivers: " + rivers);
    }

    @Test
    void resultDoesNotDependOnGenerationOrder() {
        Hydrology a = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        Hydrology b = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        // Warm b up from a far corner first, so its caches fill in a different order.
        for (int i = 120; i > 40; i -= 7) b.levels.acc(RiverNodes.id(i, -i));
        for (int i = -50; i < 50; i += 4) {
            for (int j = 50; j > -50; j -= 4) {
                long n = RiverNodes.id(i, j);
                if (a.drainage.ocean(n)) continue;
                assertEquals(a.drainage.next(n), b.drainage.next(n), "next at " + i + "," + j);
                assertEquals(a.levels.acc(n), b.levels.acc(n), 1e-3, "acc at " + i + "," + j);
                assertEquals(a.levels.surf(n), b.levels.surf(n), 1e-3, "surface at " + i + "," + j);
            }
        }
    }

    /** Wide rivers wind, as in nature, and the pieces of a river meet exactly. */
    @Test
    void riversWindInOnePiece() {
        double along = 0, straight = 0;
        for (long seed : new long[]{42, 5687426555557897696L}) {
            Hydrology h = new TerrainEngine(seed, EngineSettings.defaults()).hydrology();
            for (int i = -60; i <= 60; i++) {
                for (int j = -60; j <= 60; j++) {
                    long n = RiverNodes.id(i, j);
                    if (h.drainage.ocean(n) || Streams.width(h.levels.acc(n)) < 8) continue;
                    RiverPiece p = h.courses.cachedPiece(n);
                    if (p == null || p.dry) continue;
                    double len = 0;
                    for (int k = 0; k < p.segs; k++) len += Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
                    along += len;
                    straight += Math.hypot(p.x[p.segs] - p.x[0], p.z[p.segs] - p.z[0]);
                    long d = h.drainage.next(n);
                    RiverPiece q = p.trib || d == RiverNodes.NONE || h.drainage.ocean(d) ? null : h.courses.cachedPiece(d);
                    if (q == null) continue;
                    assertEquals(0, Math.hypot(q.x[0] - p.x[p.segs], q.z[0] - p.z[p.segs]), 0.01, "gap in a river at " + i + "," + j);
                }
            }
        }
        assertTrue(along > 20000, "too few wide rivers: " + along);
        System.out.printf("wide rivers: %.0f blocks, %.3f of the straight way%n", along, along / straight);
        assertTrue(along / straight > 1.105, "wide rivers run too straight: " + along / straight);
    }

    @Test
    void riverColumnsHoldWater() {
        TerrainEngine e = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        int river = 0, dryChannel = 0;
        for (int x = -6000; x < 6000; x += 7) {
            for (int z = -2000; z < 2000; z += 97) {
                e.sample(x, z, c);
                if (c.riverWidth <= 0) continue;
                river++;
                if (c.waterTop <= Math.floor(c.height)) dryChannel++;
            }
        }
        assertTrue(river > 20, "no rivers met: " + river);
        assertTrue(dryChannel <= river / 20, dryChannel + " of " + river + " channel columns are dry");
    }

    /** Waterfalls around the origin, biggest first: they are where water is most likely to spill. */
    private static java.util.List<double[]> falls(Hydrology h, int count) {
        java.util.List<double[]> all = new java.util.ArrayList<>();
        h.falls.forEachFall(-12000, -12000, 12000, 12000, (x, z, height, tiers, w) -> all.add(new double[]{x, z, height}));
        all.sort((a, b) -> Double.compare(b[2], a[2]));
        return all.subList(0, Math.min(count, all.size()));
    }

    @Test
    void someRiversFall() {
        Hydrology h = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        java.util.List<double[]> f = falls(h, 1000);
        assertTrue(f.size() >= 10, "only " + f.size() + " waterfalls in 24k x 24k blocks");
        assertTrue(f.get(0)[2] >= 25, "no tall waterfall, tallest " + f.get(0)[2]);
    }

    @Test
    void sameResultOnAnyNumberOfThreads() {
        // Caches are filled by whichever thread comes first (C2ME generates chunks in parallel).
        TerrainEngine first = new TerrainEngine(SEED, EngineSettings.defaults());
        java.util.List<double[]> spots = falls(first.hydrology(), 3);
        for (double[] spot : spots) {
            int n = 96, x0 = (int) spot[0] - n / 2, z0 = (int) spot[1] - n / 2;
            TerrainEngine a = new TerrainEngine(SEED, EngineSettings.defaults());
            TerrainEngine b = new TerrainEngine(SEED, EngineSettings.defaults());
            double[] pa = new double[n * n], pb = new double[n * n];
            java.util.stream.IntStream.range(0, n).parallel().forEach(j -> {
                TerrainEngine.Column c = new TerrainEngine.Column();
                for (int i = 0; i < n; i++) {
                    a.sample(x0 + i, z0 + j, c);
                    pa[j * n + i] = c.height * 1000 + c.waterTop;
                }
            });
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int j = n - 1; j >= 0; j--) {
                for (int i = n - 1; i >= 0; i--) {
                    b.sample(x0 + i, z0 + j, c);
                    pb[j * n + i] = c.height * 1000 + c.waterTop;
                }
            }
            for (int k = 0; k < n * n; k++) {
                assertEquals(pa[k], pb[k], "differs at " + (x0 + k % n) + "," + (z0 + k / n));
            }
        }
    }

    @Test
    void aLakesLevelDoesNotDependOnWhatWasAskedBefore() {
        // A full cache may drop a basin between two questions about it: the new copy has to work
        // out its water again, not answer with nothing.
        Hydrology first = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        Hydrology fresh = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        java.util.Map<Long, Double> lakes = new java.util.HashMap<>();
        for (int i = -110; i < 110; i++) {
            for (int j = -110; j < 110; j++) {
                RiverNodes.Lake l = first.drainage.wetLakeAt(RiverNodes.id(i, j));
                if (l != null) lakes.put(l.pit, l.water);
            }
        }
        assertTrue(lakes.size() >= 5, "too few lakes: " + lakes.size());
        lakes.forEach((pit, water) -> assertEquals(water, fresh.drainage.water(pit), "lake of node " + pit));
    }

    @Test
    void waterDoesNotSpillOverBanks() {
        // Water next to dry ground lower than the water would run out in the game. One or two
        // blocks at stream corners are filled in by the chunk generator; more must never happen.
        TerrainEngine e = new TerrainEngine(SEED, EngineSettings.defaults());
        java.util.List<double[]> spots = new java.util.ArrayList<>(falls(e.hydrology(), 8));
        spots.add(new double[]{-12480, -4480});
        spots.add(new double[]{-16300, 600});
        java.util.List<String> spills = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        for (double[] spot : spots) {
            int n = 160, x0 = (int) spot[0] - n / 2, z0 = (int) spot[1] - n / 2;
            int[] g = new int[n * n], w = new int[n * n];
            java.util.stream.IntStream.range(0, n).parallel().forEach(j -> {
                TerrainEngine.Column c = new TerrainEngine.Column();
                for (int i = 0; i < n; i++) {
                    e.sample(x0 + i, z0 + j, c);
                    g[j * n + i] = (int) Math.floor(c.height);
                    w[j * n + i] = c.waterTop;
                }
            });
            for (int j = 1; j < n - 1; j++) {
                for (int i = 1; i < n - 1; i++) {
                    int k = j * n + i;
                    if (w[k] <= g[k]) continue;
                    for (int m : new int[]{k + 1, k - 1, k + n, k - n}) {
                        if (w[m] <= g[m] && w[k] - g[m] >= 3) {
                            spills.add("water " + w[k] + " next to ground " + g[m] + " at " + (x0 + i) + "," + (z0 + j));
                        }
                    }
                }
            }
        }
        assertTrue(spills.isEmpty(), spills.size() + " spills, first: " + (spills.isEmpty() ? "" : spills.get(0)));
    }
}
