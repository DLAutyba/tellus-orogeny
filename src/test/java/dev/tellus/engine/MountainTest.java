package dev.tellus.engine;

import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MountainTest {
    private static final long SEED = 5687426555557897696L;

    @Test
    void distanceToALineIsTrueAndLimited() {
        Lines circle = new Lines((x, z) -> Math.sqrt(x * x + z * z) - 1000), nothing = new Lines((x, z) -> 1);
        Lines.Near ring = circle.near(-1024, -1024, 2048);
        // (Straight pieces across cells of 128 blocks: up to 181 long, 4.1 off a ring of 1000.)
        for (int q = 0; q < 400; q++) {
            double x = Hash.unit(Hash.mix(q)) * 2048 - 1024, z = Hash.unit(Hash.mix(q + 9999)) * 2048 - 1024;
            assertEquals(Math.abs(Math.sqrt(x * x + z * z) - 1000), ring.distance(circle, x, z), 4.5, "at " + x + "," + z);
        }
        Lines.Near none = nothing.near(0, 0, 2048);
        assertEquals(Lines.REACH, none.distance(nothing, 500, 500), 0);
    }

    /** The caches behind mountains must not let the order of the questions show in the answers. */
    @Test
    void mountainsDoNotDependOnTheOrderTheyAreAskedIn() {
        TerrainEngine a = new TerrainEngine(SEED, EngineSettings.defaults()), b = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column(), d = new TerrainEngine.Column();
        int n = 3000;
        double[] height = new double[n];
        for (int q = 0; q < n; q++) {
            a.sampleBase(x(q), z(q), c);
            height[q] = c.height + c.hills;
        }
        for (int q = n - 1; q >= 0; q--) {
            b.sampleBase(x(q), z(q), d);
            assertEquals(height[q], d.height + d.hills, 0.0, "at " + x(q) + "," + z(q));
        }
    }

    private static int x(int q) {
        return 2000 + (int) (Hash.unit(Hash.mix(q)) * 6000);
    }

    private static int z(int q) {
        return -2000 + (int) (Hash.unit(Hash.mix(q + 55_555)) * 6000);
    }

    @Test
    void rangesAreHighButNotWalls() {
        // (With the plates of old worlds: larger ones put another range into this square. Over 80 km the share is the same, 8.2 % and 8.4 %.)
        TerrainEngine engine = new TerrainEngine(SEED, EngineSettings.unwritten());
        int step = 8, side = 4000 / step;
        double[][] h = new double[side][side];
        IntStream.range(0, side).parallel().forEach(i -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int j = 0; j < side; j++) {
                engine.sampleBase(2000 + i * step, -2000 + j * step, c);
                h[i][j] = c.height + c.hills;
            }
        });
        int high = 0, steep = 0;
        double top = 0;
        for (int i = 0; i + 5 < side; i++) {
            for (int j = 0; j + 5 < side; j++) {
                top = Math.max(top, h[i][j]);
                if (h[i][j] < 250) continue;
                high++;
                double sx = (h[i + 5][j] - h[i][j]) / (5 * step), sz = (h[i][j + 5] - h[i][j]) / (5 * step);
                if (sx * sx + sz * sz > 1.2 * 1.2) steep++;
            }
        }
        assertTrue(top > 450, "highest point only " + top);
        assertTrue(high > 20_000, "too little high ground: " + high);
        // (Up to 8 % before there were hollows of glaciers: their back walls are meant to be steep. 0.8.31: 13.6 %, 0.8.31.1 with the gentle mountains at their feet: 14.2 %.)
        assertTrue(steep < 0.15 * high, steep + " of " + high + " columns of high ground are walls");
    }
}
