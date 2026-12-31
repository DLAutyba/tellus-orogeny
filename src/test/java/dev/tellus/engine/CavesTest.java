package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The caves of a piece of land, put together from its chunks as the game does it. */
class CavesTest {
    private static final int SIDE = 14, W = SIDE * 16, ROOM = 300;
    private static final long SEED = 3242507531709305889L;

    private static byte[][] cut(TerrainEngine e, int x0, int z0, boolean backwards, double[] ground, int[] water) {
        int minY = EngineSettings.defaults().room().bottom;
        byte[][] all = new byte[SIDE * SIDE][];
        TerrainEngine.Column c = new TerrainEngine.Column();
        double[] h = new double[324];
        int[] w = new int[324];
        for (int n = 0; n < all.length; n++) {
            int m = backwards ? all.length - 1 - n : n, bx = x0 + m % SIDE * 16, bz = z0 + m / SIDE * 16;
            for (int q = 0; q < 324; q++) {
                e.sample(bx + q % 18 - 1, bz + q / 18 - 1, c);
                h[q] = c.height;
                w[q] = c.caveTop != 0 ? Math.max(c.caveWater, c.caveFloor + 1) : c.waterTop;
                if (c.caveTop != 0) h[q] = c.caveFloor;
                int lx = q % 18 - 1, lz = q / 18 - 1;
                if (lx < 0 || lz < 0 || lx > 15 || lz > 15) continue;
                int at = (m / SIDE * 16 + lz) * W + m % SIDE * 16 + lx;
                ground[at] = h[q];
                water[at] = w[q];
            }
            byte[] out = new byte[256 * 848];
            e.caves().cut(bx, bz, minY, h, w, List.of(), out, c);
            all[m] = Arrays.copyOf(out, 256 * ROOM);
        }
        return all;
    }

    private static byte at(byte[][] all, int x, int y, int z) {
        return all[(z >> 4) * SIDE + (x >> 4)][y * 256 + (z & 15) * 16 + (x & 15)];
    }

    @Test
    void waterStaysInItsPoolsAndTheSeaOutside() {
        int minY = EngineSettings.defaults().room().bottom;
        long air = 0, rock = 0, fluid = 0;
        for (int[] place : new int[][]{{2400, 2400}, {4900, -2600}, {-300, 3900}}) {
            double[] ground = new double[W * W];
            int[] water = new int[W * W];
            byte[][] all = cut(new TerrainEngine(SEED, EngineSettings.defaults()), place[0], place[1], false, ground, water);
            for (int z = 1; z < W - 1; z++) {
                for (int x = 1; x < W - 1; x++) {
                    int top = (int) Math.floor(ground[z * W + x]);
                    for (int y = 6; y < ROOM - 1 && y + minY <= top; y++) {
                        byte what = at(all, x, y, z);
                        rock++;
                        if (what == Caves.ROCK || what == Caves.KEPT) continue;
                        String where = (place[0] + x) + "," + (y + minY) + "," + (place[1] + z);
                        assertTrue(water[z * W + x] <= top || y + minY <= top - 8, "a cave opens into water at " + where);
                        if (what == Caves.AIR) {
                            air++;
                            continue;
                        }
                        fluid++;
                        // (The water of a fall is meant to run.)
                        if (what > Caves.RUN) continue;
                        for (int[] d : new int[][]{{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}}) {
                            byte by = at(all, x + d[0], y + d[1], z + d[2]);
                            assertTrue(by != Caves.AIR && (by == what || by == Caves.ROCK || by == Caves.KEPT || by > Caves.RUN), "a pool runs out at " + where);
                        }
                    }
                }
            }
        }
        double part = (double) air / rock;
        System.out.printf("caves: %.2f%% air, %d blocks of water and lava%n", 100 * part, fluid);
        assertTrue(part > 0.008 && part < 0.05, "air " + part);
        assertTrue(fluid > 100, "pools " + fluid);
    }

    @Test
    void sameCavesWhateverTheOrder() {
        byte[][] one = cut(new TerrainEngine(SEED, EngineSettings.defaults()), 2400, 2400, false, new double[W * W], new int[W * W]);
        byte[][] two = cut(new TerrainEngine(SEED, EngineSettings.defaults()), 2400, 2400, true, new double[W * W], new int[W * W]);
        assertEquals(one.length, two.length);
        for (int i = 0; i < one.length; i++) assertArrayEquals(one[i], two[i], "chunk " + i);
    }

    @Test
    void mouthsAreNeitherRareNorEverywhere() {
        TerrainEngine e = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        int inside = 0;
        for (double[] m : e.caves().mouths(5000, -2500, 1000, c)) if (Math.abs(m[0] - 5000) <= 1000 && Math.abs(m[2] + 2500) <= 1000) inside++;
        System.out.println("mouths in 1000 x 1000 blocks of mountains: " + inside / 4.0);
        assertTrue(inside >= 30 && inside <= 84, "mouths " + inside);
    }

    /** The great places lie across many chunks: the same cells, cut from chunks half a chunk further on, have to agree. */
    @Test
    void greatPlacesFitTogether() {
        TerrainEngine e = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        List<double[]> greats = e.caves().greats(2400, 2600, 1500, c);
        boolean[] seen = new boolean[Caves.GREATS.length];
        int air = 0, different = 0;
        for (double[] g : greats) {
            if (seen[(int) g[0]]) continue;
            seen[(int) g[0]] = true;
            for (int k = -2; k <= 2; k++) {
                int bx = (int) Math.floor(g[1] + k * (g[6] + g[7]) / 3 * g[4]) - 8, bz = (int) Math.floor(g[3] + k * (g[6] + g[7]) / 3 * g[5]) - 8;
                byte[] a = one(e, bx, bz, c), b = one(e, bx + 8, bz + 8, c);
                for (int at = 0; at < a.length; at++) {
                    int x = at & 15, z = at >> 4 & 15;
                    if (x < 8 || z < 8) continue;
                    byte p = a[at], q = b[at - 8 * 16 - 8];
                    if (p != Caves.ROCK && p != Caves.KEPT) air++;
                    if ((p == Caves.KEPT ? Caves.ROCK : p) != (q == Caves.KEPT ? Caves.ROCK : q)) different++;
                }
            }
        }
        for (int k = 0; k < seen.length; k++) assertTrue(seen[k] || Caves.GREATS[k].equals("ice"), "no " + Caves.GREATS[k] + " in 3000 x 3000 blocks");
        assertTrue(air > 10000, "air " + air);
        assertTrue(different < air / 1000, different + " of " + air + " differ");
    }

    private static byte[] one(TerrainEngine e, int bx, int bz, TerrainEngine.Column c) {
        double[] h = new double[324];
        int[] w = new int[324];
        for (int q = 0; q < 324; q++) {
            e.sample(bx + q % 18 - 1, bz + q / 18 - 1, c);
            h[q] = c.height;
            w[q] = c.waterTop;
        }
        byte[] out = new byte[256 * 848];
        e.caves().cut(bx, bz, EngineSettings.defaults().room().bottom, h, w, List.of(), out, c);
        return out;
    }
}
