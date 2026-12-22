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
        IntStream.rangeClosed(0, 120_000 / 1499).parallel().forEach(row -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            int z = -60_000 + 1499 * row;
            for (int x = -60_000; x <= 60_000; x += 97) {
                engine.sample(x, z, c);
                assertTrue(c.height > EngineSettings.MIN_Y + 4 && c.height < EngineSettings.MAX_Y - 4,
                        "height " + c.height + " at " + x + "," + z);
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
        record Line(int axis, int line) {}
        List<Line> lines = new ArrayList<>();
        for (int axis = 0; axis < 2; axis++) {
            for (int line = -40_000; line <= 40_000; line += 211) lines.add(new Line(axis, line));
        }
        List<String> seams = Collections.synchronizedList(new ArrayList<>());
        List<String> channelEdges = Collections.synchronizedList(new ArrayList<>());
        // Waterfalls stand at cliffs on purpose: jumps around them are not seams.
        List<double[]> falls = new ArrayList<>();
        engine.forEachFall(-41_000, -41_000, 41_000, 41_000, (fx, fz, fh, tiers, w) -> falls.add(new double[]{fx, fz}));
        java.util.concurrent.atomic.LongAdder edges = new java.util.concurrent.atomic.LongAdder();
        double worstStep = lines.parallelStream().mapToDouble(l -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            double worst = 0;
            double h0 = Double.NaN, h1 = Double.NaN, h2 = Double.NaN;
            boolean r1 = false, r2 = false;
            for (int t = -40_000; t <= 40_000; t++) {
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
                                (r1 || r2 ? channelEdges : seams).add(s);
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
            }
            return worst;
        }).max().orElse(0);
        // A few lake edges and steep stream junctions remain; the waterfall stage turns those
        // junctions into cascades. Anything more means something broke.
        assertTrue(seams.size() <= 3, seams.size() + " seams, first: " + (seams.isEmpty() ? "" : seams.get(0)));
        // (Counted per crossed channel edge, about 53 thousand here: a stream above a lower valley
        // keeps its bank right by the water, so a few such edges are steep.)
        assertTrue(channelEdges.size() <= edges.sum() * 0.0009, channelEdges.size() + " channel-edge jumps on " + edges.sum() + " edges, first: "
                + (channelEdges.isEmpty() ? "" : channelEdges.get(0)));
        assertTrue(worstStep < 16, "wall of (away from waterfalls) " + worstStep + " blocks between neighbouring columns");
    }
}
