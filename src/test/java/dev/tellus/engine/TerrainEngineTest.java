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
                    assertTrue(c.height > EngineSettings.MIN_Y + 4 && c.height < EngineSettings.MAX_Y - 4,
                            "height " + c.height + " at " + x + "," + z);
                }
            }
        });
    }

    /**
     * Seams are jumps: one step much bigger than the steps beside it. A steep but smooth slope
     * (plateau edge, mountain face) changes gradually and is fine. Walls are bounded too.
     */
    @Test
    void noSeamsBetweenNeighbouringColumns() {
        // Lines run in parallel; each has its own column scratch, as chunk threads do in game.
        // They are walked square by square, or the engine would have to work out the same
        // surroundings again for every line.
        record Line(int axis, int line, int from, int to) {}
        int square = 8000;
        List<List<Line>> squares = new ArrayList<>();
        for (int sx = -40_000; sx < 40_000; sx += square) {
            for (int sz = -40_000; sz < 40_000; sz += square) {
                List<Line> lines = new ArrayList<>();
                for (int line = -40_000; line <= 40_000; line += 211) {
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
        IntStream.range(0, 100).parallel().forEach(q -> {
            int x0 = -41_000 + q / 10 * 8200, z0 = -41_000 + q % 10 * 8200;
            engine.forEachFall(x0, z0, x0 + 8200, z0 + 8200, (fx, fz, fh, tiers, w) -> falls.add(new double[]{fx, fz}));
        });
        java.util.concurrent.atomic.LongAdder edges = new java.util.concurrent.atomic.LongAdder();
        double worstStep = squares.parallelStream().flatMap(List::stream).mapToDouble(l -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            double worst = 0;
            double h0 = Double.NaN, h1 = Double.NaN, h2 = Double.NaN;
            boolean r1 = false, r2 = false;
            int w1 = 0, w2 = 0;
            for (int t = l.from; t <= l.to; t++) {
                int x = l.axis == 0 ? t : l.line, z = l.axis == 0 ? l.line : t;
                engine.sample(x, z, c);
                double h3 = c.height;
                boolean r3 = c.riverWidth > 0;
                if (!Double.isNaN(h0)) {
                    double a = Math.abs(h1 - h0), mid = Math.abs(h2 - h1), b = Math.abs(h3 - h2);
                    if (mid > 4) {
                        boolean atFall = false;
                        for (double[] f : falls) atFall |= Math.abs(f[0] - x) < 150 && Math.abs(f[1] - z) < 150;
                        if (!atFall) {
                            worst = Math.max(worst, mid);
                            if (mid > 3 * Math.max(a, b) + 1) {
                                String s = "jump of " + mid + " (around: " + a + ", " + b + ") at " + x + "," + z;
                                // A river may cut a bank of up to three blocks over its water.
                                int over = (int) Math.floor(Math.max(h1, h2)) - Math.max(h1 < h2 ? w1 : w2, (int) Math.floor(Math.min(h1, h2)));
                                if (!r1 && !r2) seams.add(s);
                                else if (over > 3) channelEdges.add(s + ", " + over + " over the water");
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
                w1 = w2;
                w2 = c.waterTop;
            }
            return worst;
        }).max().orElse(0);
        // A few lake edges and steep stream junctions remain; the waterfall stage turns those
        // junctions into cascades. Anything more means something broke.
        assertTrue(seams.size() <= 3, seams.size() + " seams, first: " + (seams.isEmpty() ? "" : seams.get(0)));
        // (Counted per crossed channel edge, about 70 thousand here: a stream above a lower valley
        // keeps its bank right by the water, so a few such edges are steep.)
        assertTrue(channelEdges.size() <= edges.sum() * 0.0003, channelEdges.size() + " channel-edge jumps on " + edges.sum() + " edges, first: "
                + (channelEdges.isEmpty() ? "" : channelEdges.get(0)));
        assertTrue(worstStep < 16, "wall of (away from waterfalls) " + worstStep + " blocks between neighbouring columns");
    }
}
