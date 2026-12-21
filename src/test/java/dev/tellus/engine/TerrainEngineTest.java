package dev.tellus.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainEngineTest {
    private static final long SEED = 42;
    private final TerrainEngine engine = new TerrainEngine(SEED, EngineSettings.defaults());

    @Test
    void sameSeedGivesSameWorld() {
        TerrainEngine other = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column a = new TerrainEngine.Column(), b = new TerrainEngine.Column();
        for (int i = 0; i < 2000; i++) {
            int x = (int) (Hash.mix(i) % 200_000), z = (int) (Hash.mix(i + 7777) % 200_000);
            engine.sample(x, z, a);
            other.sample(x, z, b);
            assertEquals(a.height, b.height, 0.0, "at " + x + "," + z);
        }
    }

    @Test
    void differentSeedsDiffer() {
        TerrainEngine other = new TerrainEngine(SEED + 1, EngineSettings.defaults());
        TerrainEngine.Column a = new TerrainEngine.Column(), b = new TerrainEngine.Column();
        int differ = 0;
        for (int i = 0; i < 200; i++) {
            engine.sample(i * 997, i * 613, a);
            other.sample(i * 997, i * 613, b);
            if (Math.abs(a.height - b.height) > 1) differ++;
        }
        assertTrue(differ > 150);
    }

    @Test
    void heightStaysInsideTheWorld() {
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int x = -60_000; x <= 60_000; x += 97) {
            for (int z = -60_000; z <= 60_000; z += 1499) {
                engine.sample(x, z, c);
                assertTrue(c.height > EngineSettings.MIN_Y + 4 && c.height < EngineSettings.MAX_Y - 4,
                        "height " + c.height + " at " + x + "," + z);
            }
        }
    }

    /**
     * Seams are jumps: one step much bigger than the steps beside it. A steep but smooth slope
     * (plateau edge, mountain face) changes gradually and is fine. Walls are bounded too.
     */
    @Test
    void noSeamsBetweenNeighbouringColumns() {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double worstStep = 0;
        String seam = null;
        int[] axes = {0, 1};
        for (int axis : axes) {
            for (int line = -40_000; line <= 40_000; line += 211) {
                double h0 = Double.NaN, h1 = Double.NaN, h2 = Double.NaN;
                for (int t = -40_000; t <= 40_000; t++) {
                    int x = axis == 0 ? t : line, z = axis == 0 ? line : t;
                    engine.sample(x, z, c);
                    double h3 = c.height;
                    if (!Double.isNaN(h0)) {
                        double a = Math.abs(h1 - h0), mid = Math.abs(h2 - h1), b = Math.abs(h3 - h2);
                        worstStep = Math.max(worstStep, mid);
                        if (seam == null && mid > 4 && mid > 3 * Math.max(a, b) + 1) {
                            seam = "jump of " + mid + " (around: " + a + ", " + b + ") at " + x + "," + z;
                        }
                    }
                    h0 = h1;
                    h1 = h2;
                    h2 = h3;
                }
            }
        }
        assertNull(seam);
        assertTrue(worstStep < 16, "wall of " + worstStep + " blocks between neighbouring columns");
    }
}
