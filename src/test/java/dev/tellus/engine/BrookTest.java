package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The net of small streams: springs, brooks and dry beds. It must hang together, fit its climate
 * and hold its water.
 */
class BrookTest {
    private static final long[] SEEDS = {12345, 42};

    @Test
    void theNetHasNoLooseEnds() {
        for (long seed : SEEDS) {
            Hydrology h = new TerrainEngine(seed, EngineSettings.defaults()).hydrology();
            int brooks = 0, dry = 0;
            for (int i = -110; i < 110; i++) {
                for (int j = -110; j < 110; j++) {
                    long n = RiverNodes.id(i, j);
                    if (h.drainage.ocean(n)) continue;
                    byte s = h.streams.stream(n);
                    String at = seed + " " + i + "," + j;
                    if (h.levels.acc(n) >= RiverNodes.RIVER_MIN_ACC) assertEquals(RiverNodes.WATER, s, "a river without water at " + at);
                    if (s == RiverNodes.NOTHING) continue;
                    if (h.levels.acc(n) < RiverNodes.RIVER_MIN_ACC) brooks++;
                    if (s == RiverNodes.DRY) {
                        dry++;
                        assertTrue(h.nodes.rain(n) < 0.42, "a dry bed in wet country at " + at + ", rain " + h.nodes.rain(n));
                    }
                    long d = h.drainage.next(n);
                    if (d != RiverNodes.NONE && !h.drainage.ocean(d)) assertTrue(h.streams.runs(d), "a stream breaks off at " + at);
                }
            }
            assertTrue(brooks > 500 && dry > 20, seed + ": " + brooks + " brook nodes, " + dry + " dry ones");
        }
    }

    @Test
    void wetCountryHasMoreBrooksThanDryCountry() {
        double[] land = new double[2], wet = new double[2];
        for (long seed : SEEDS) {
            Hydrology h = new TerrainEngine(seed, EngineSettings.defaults()).hydrology();
            for (int i = -150; i < 150; i += 2) {
                for (int j = -150; j < 150; j += 2) {
                    long n = RiverNodes.id(i, j);
                    if (h.drainage.ocean(n) || h.drainage.wetLakeAt(n) != null) continue;
                    double rain = h.nodes.rain(n);
                    int k = rain > 0.55 ? 0 : rain < 0.3 ? 1 : -1;
                    if (k < 0) continue;
                    land[k]++;
                    if (h.streams.stream(n) == RiverNodes.WATER && h.levels.acc(n) < RiverNodes.RIVER_MIN_ACC) wet[k]++;
                }
            }
        }
        double inWet = wet[0] / land[0], inDry = wet[1] / land[1];
        System.out.printf("brooks: %.1f%% of the nodes in wet country, %.1f%% in dry country%n", 100 * inWet, 100 * inDry);
        assertTrue(inWet > 3 * inDry, inWet + " against " + inDry);
        assertTrue(inWet < 0.35, "brooks everywhere: " + inWet);
    }

    @Test
    void riversCrossLakesOnTheLakesLevel() {
        for (long seed : SEEDS) {
            Hydrology h = new TerrainEngine(seed, EngineSettings.defaults()).hydrology();
            int crossed = 0;
            for (int i = -220; i < 220; i++) {
                for (int j = -220; j < 220; j++) {
                    long n = RiverNodes.id(i, j);
                    if (h.drainage.ocean(n) || h.levels.acc(n) < 3) continue;
                    RiverNodes.Lake l = h.drainage.wetLakeAt(n);
                    if (l == null) continue;
                    crossed++;
                    assertTrue(h.levels.surf(n) >= Math.floor(l.water) - 0.5, seed + " " + i * 128 + "," + j * 128
                            + ": the river runs at " + h.levels.surf(n) + " through a lake at " + l.water);
                }
            }
            assertTrue(crossed > 100, "too few rivers in lakes: " + crossed);
        }
    }

    /** Walks brooks from the source down: water all the way, held by its banks. */
    @Test
    void brooksKeepTheirWater() {
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            Hydrology h = e.hydrology();
            List<RiverPiece> all = new ArrayList<>();
            h.forEachRiver(-13000, -13000, 13000, 13000, p -> {
                if (!p.dry && h.levels.acc(p.pb.node) < RiverNodes.RIVER_MIN_ACC) all.add(p);
            });
            int[][] found = IntStream.range(0, all.size()).parallel().mapToObj(i -> walk(e, all.get(i))).toArray(int[][]::new);
            int columns = 0, gaps = 0, leaks = 0;
            for (int[] f : found) {
                columns += f[0];
                gaps += f[1];
                leaks += f[2];
            }
            System.out.printf("brooks of %d: %d pieces, %d columns, %d without water, %d leaking%n", seed, all.size(), columns, gaps, leaks);
            assertTrue(all.size() > 150, "too few brooks: " + all.size());
            assertTrue(gaps < columns * 0.02, gaps + " of " + columns + " columns of brooks have no water");
            assertTrue(leaks < columns * 0.02, leaks + " of " + columns + " columns of brooks leak");
        }
    }

    private static int[] walk(TerrainEngine e, RiverPiece p) {
        int[] out = new int[3];
        TerrainEngine.Column c = new TerrainEngine.Column(), d = new TerrainEngine.Column();
        for (int k = p.spring ? p.segs / 2 : 0; k < p.segs; k++) {
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k];
            int steps = (int) Math.max(1, Math.hypot(vx, vz));
            for (int q = 0; q < steps; q += 2) {
                int x = (int) Math.round(p.x[k] + vx * q / steps), z = (int) Math.round(p.z[k] + vz * q / steps);
                e.sample(x, z, c);
                out[0]++;
                if (!wet(c)) {
                    out[1]++;
                    continue;
                }
                boolean leak = false;
                for (int s = 0; s < 4; s++) {
                    e.sample(x + (s == 0 ? 1 : s == 1 ? -1 : 0), z + (s == 2 ? 1 : s == 3 ? -1 : 0), d);
                    leak |= !wet(d) && Math.floor(d.height) < c.waterTop - 1;
                }
                if (leak) out[2]++;
            }
        }
        return out;
    }

    private static boolean wet(TerrainEngine.Column c) {
        return c.waterTop > Math.floor(c.height);
    }
}
