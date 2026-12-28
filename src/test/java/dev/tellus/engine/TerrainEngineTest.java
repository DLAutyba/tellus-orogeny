package dev.tellus.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainEngineTest {
    private static final long SEED = 42;
    private final TerrainEngine engine = new TerrainEngine(SEED, EngineSettings.defaults());

    @Test
    void sameSeedGivesSameWorld() {
        TerrainEngine other = new TerrainEngine(SEED, EngineSettings.defaults());
        IntStream.range(0, 400).parallel().forEach(i -> {
            TerrainEngine.Column a = new TerrainEngine.Column(), b = new TerrainEngine.Column();
            int x = (int) (Hash.mix(i) % 100_000), z = (int) (Hash.mix(i + 7777) % 100_000);
            engine.sample(x, z, a);
            other.sample(x, z, b);
            assertEquals(a.height, b.height, 0.0, "at " + x + "," + z);
        });
    }

    @Test
    void differentSeedsDiffer() {
        TerrainEngine other = new TerrainEngine(SEED + 1, EngineSettings.defaults());
        long differ = IntStream.range(0, 200).parallel().filter(i -> {
            TerrainEngine.Column a = new TerrainEngine.Column(), b = new TerrainEngine.Column();
            engine.sample(i * 997, i * 613, a);
            other.sample(i * 997, i * 613, b);
            return Math.abs(a.height - b.height) > 1;
        }).count();
        assertTrue(differ > 150);
    }

    @Test
    void heightStaysInsideTheWorld() {
        // Pieces of rows, those of one neighbourhood by one thread.
        int rows = 120_000 / 1499 + 1, columns = 120_000 / 97 + 1;
        IntStream.range(0, 11 * 11).parallel().forEach(part -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int row = part / 11 * rows / 11; row < (part / 11 + 1) * rows / 11; row++) {
                for (int column = part % 11 * columns / 11; column < (part % 11 + 1) * columns / 11; column++) {
                    int x = -60_000 + 97 * column, z = -60_000 + 1499 * row;
                    engine.sample(x, z, c);
                    assertTrue(c.height > EngineSettings.Room.STANDARD.bottom + 4 && c.height < EngineSettings.Room.STANDARD.top - 4,
                            "height " + c.height + " at " + x + "," + z);
                }
            }
        });
    }

    /**
     * Seams are jumps: one step much bigger than the steps beside it. A steep but smooth slope
     * (plateau edge, mountain face) changes gradually and is fine. Walls are bounded too. The ledges
     * of bare rock ({@link Strata}) are steps on purpose and do not count.
     */
    /** Whether a dry gorge runs within so many blocks as its walls stand from its line. */
    private static boolean byGorge(TerrainEngine.Column c, int x, int z) {
        if (c.gorges == null) return false;
        for (Gorges.Gorge g : c.gorges) for (int k = 0; k < g.x().length; k++) if (Math.hypot(g.x()[k] - x, g.z()[k] - z) < 45) return true;
        return false;
    }

    @Test
    void noSeamsBetweenNeighbouringColumns() {
        // Lines run in parallel; each has its own column scratch, as chunk threads do in game.
        // They are walked square by square, or the engine would have to work out the same
        // surroundings again for every line. (Small squares: it keeps 128 tiles of worn mountains, for all threads.)
        record Line(int axis, int line, int from, int to) {}
        int half = 20_480, square = 1024;
        List<List<Line>> squares = new ArrayList<>();
        for (int sx = -half; sx < half; sx += square) {
            for (int sz = -half; sz < half; sz += square) {
                List<Line> lines = new ArrayList<>();
                for (int line = -half; line <= half; line += 211) {
                    // (Three columns more, so that no pair of neighbours is left out between squares.)
                    if (line >= sz && line < sz + square) lines.add(new Line(0, line, sx - 3, sx + square));
                    if (line >= sx && line < sx + square) lines.add(new Line(1, line, sz - 3, sz + square));
                }
                squares.add(lines);
            }
        }
        List<String> seams = Collections.synchronizedList(new ArrayList<>());
        List<String> channelEdges = Collections.synchronizedList(new ArrayList<>());
        // Waterfalls stand at cliffs on purpose: jumps around them are not seams.
        List<double[]> falls = Collections.synchronizedList(new ArrayList<>());
        IntStream.range(0, 25).parallel().forEach(q -> {
            int x0 = -20_500 + q / 5 * 8200, z0 = -20_500 + q % 5 * 8200;
            engine.forEachFall(x0, z0, x0 + 8200, z0 + 8200, (fx, fz, fh, tiers, w) -> falls.add(new double[]{fx, fz, 150}));
            // So do the rock with a spring in it and the arches where a river goes through a hill.
            engine.hydrology().forEachRiver(x0, z0, x0 + 8200, z0 + 8200, p -> {
                if (p.fount != null) falls.add(new double[]{p.fount[0], p.fount[1], 10});
                // And the walls of canyons, where a hard layer of rock is a cliff of five to ten blocks. (0.8.19: all of the 21 jumps
                // that came with them stood 3 to 36 blocks from such a river; 0.8.23: the clefts in their sides reach up to 63.)
                for (int k = 0; k <= p.segs; k++) if (p.canyon[k] > 0.05) falls.add(new double[]{p.x[k], p.z[k], 66});
                if (p.arch != null) for (int k = (int) p.arch[0]; k <= p.arch[1]; k++) falls.add(new double[]{p.x[k], p.z[k], 30});
            });
        });
        java.util.concurrent.atomic.LongAdder edges = new java.util.concurrent.atomic.LongAdder();
        double worstStep = squares.parallelStream().flatMap(List::stream).mapToDouble(l -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            double worst = 0;
            double h0 = Double.NaN, h1 = Double.NaN, h2 = Double.NaN;
            boolean r1 = false, r2 = false, ledge1 = false, ledge2 = false;
            int w1 = 0, w2 = 0;
            for (int t = l.from; t <= l.to; t++) {
                int x = l.axis == 0 ? t : l.line, z = l.axis == 0 ? l.line : t;
                engine.sample(x, z, c);
                double h3 = c.height;
                boolean r3 = c.riverWidth > 0, ledge3 = c.face > 0;
                if (!Double.isNaN(h0)) {
                    double a = Math.abs(h1 - h0), mid = Math.abs(h2 - h1), b = Math.abs(h3 - h2);
                    if (mid > 4 && !ledge1 && !ledge2) {
                        boolean atFall = byGorge(c, x, z);
                        for (double[] f : falls) atFall |= Math.abs(f[0] - x) < f[2] && Math.abs(f[1] - z) < f[2];
                        if (!atFall) {
                            worst = Math.max(worst, c.seaCliff ? mid * 16 / 76 : mid); // (cliffs by the sea are up to seventy blocks high)
                            // (The walls of a fjord have shelves with cliffs between them, and rocky shores are cliffs, on purpose; how high at once is still checked below.)
                            if (mid > 3 * Math.max(a, b) + 1 && c.fjord > 430 && !c.seaCliff) {
                                String s = "jump of " + mid + " (around: " + a + ", " + b + ") at " + x + "," + z;
                                // A river may cut a bank of up to three blocks over its water.
                                int over = (int) Math.floor(Math.max(h1, h2)) - Math.max(h1 < h2 ? w1 : w2, (int) Math.floor(Math.min(h1, h2)));
                                if (!r1 && !r2) seams.add(s);
                                // (Beside a small fall the bank is as high as the water above it, on purpose.)
                                else if (over > 3 && !bySmallFall(x, z)) channelEdges.add(s + ", " + over + " over the water");
                            }
                        }
                    }
                }
                if (r1 != r2) edges.increment();
                h0 = h1;
                h1 = h2;
                h2 = h3;
                r1 = r2;
                r2 = r3;
                ledge1 = ledge2;
                ledge2 = ledge3;
                w1 = w2;
                w2 = c.waterTop;
            }
            return worst;
        }).max().orElse(0);
        // A few lake edges and steep stream junctions remain; the waterfall stage turns those
        // junctions into cascades. Anything more means something broke.
        seams.stream().limit(8).forEach(s -> System.out.println("  seam: " + s));
        assertTrue(seams.size() <= 3, seams.size() + " seams, first: " + (seams.isEmpty() ? "" : seams.get(0)));
        // (Counted per crossed channel edge, many thousands here: a stream above a lower valley
        // keeps its bank right by the water, so a few such edges are steep.)
        assertTrue(channelEdges.size() <= edges.sum() * 0.0003, channelEdges.size() + " channel-edge jumps on " + edges.sum() + " edges, first: "
                + (channelEdges.isEmpty() ? "" : channelEdges.get(0)));
        assertTrue(worstStep < 16, "wall of (away from waterfalls) " + worstStep + " blocks between neighbouring columns");
    }

    /** Whether the water itself comes down two blocks or more at once within eight blocks of (x, z). */
    private boolean bySmallFall(int x, int z) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int r = 8, n = 2 * r + 1, none = Integer.MIN_VALUE;
        int[] water = new int[n * n];
        for (int k = 0; k < n * n; k++) {
            engine.sample(x - r + k % n, z - r + k / n, c);
            water[k] = c.waterTop > Math.floor(c.height) ? c.waterTop : none;
        }
        for (int k = 0; k < n * n; k++) {
            int right = k % n < n - 1 ? water[k + 1] : none, below = k < n * (n - 1) ? water[k + n] : none;
            if (water[k] == none) continue;
            if (right != none && Math.abs(right - water[k]) >= 2 || below != none && Math.abs(below - water[k]) >= 2) return true;
        }
        return false;
    }

    /** Places where volcanic islands were cut off at Y 31 and moraines ended in a wall (both up to 0.8.6). */
    @Test
    void islandsAndMorainesEndWithoutWalls() {
        int[][] places = {{-34805, -24808}, {-34514, -25177}, {9445, 3677}, {-3497, 7601}, {-7263, 301}, {-13548, -1598}};
        java.util.Arrays.stream(places).parallel().forEach(p -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            int n = 161;
            double[][] h = new double[n][n];
            boolean[][] skip = new boolean[n][n];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    engine.sample(p[0] - n / 2 + i, p[1] - n / 2 + j, c);
                    h[j][i] = c.height;
                    skip[j][i] = c.face > 0 || c.riverWidth > 0;
                }
            }
            for (int j = 1; j < n; j++) {
                for (int i = 1; i < n; i++) {
                    if (skip[j][i]) continue;
                    double step = Math.max(skip[j][i - 1] ? 0 : Math.abs(h[j][i] - h[j][i - 1]), skip[j - 1][i] ? 0 : Math.abs(h[j][i] - h[j - 1][i]));
                    assertTrue(step <= 4, "wall of " + step + " at " + (p[0] - n / 2 + i) + "," + (p[1] - n / 2 + j));
                }
            }
        });
    }
}
