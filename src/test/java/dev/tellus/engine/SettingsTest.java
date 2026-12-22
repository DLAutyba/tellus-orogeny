package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tellus.world.SpiralOrder;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The settings screen's presets and ranges make sound worlds; pregeneration covers its square. */
class SettingsTest {
    private static final EngineSettings[] CASES = {
            EngineSettings.defaults(),
            new EngineSettings(7000, 0.3, 1600, 220, 120, 50, 60, 0.85), // archipelago
            new EngineSettings(20000, 0.72, 2800, 320, 230, 60, 100, 0.45), // supercontinent
            new EngineSettings(12000, 0.55, 3000, 480, 330, 90, 150, 0.55), // highlands
            new EngineSettings(14000, 0.55, 1500, 150, 50, 30, 40, 0.5), // plains
            new EngineSettings(6000, 0.2, 1000, 80, 0, 0, 0, 0), // every slider at its low end
            new EngineSettings(24000, 0.8, 4000, 600, 350, 140, 180, 1), // and at its high end
    };

    @Test
    void everySettingMakesLandSeaAndAValidColumn() {
        for (EngineSettings s : CASES) {
            TerrainEngine e = new TerrainEngine(12345, s);
            // Rows in parallel: land, columns, highest, lowest.
            double[] all = IntStream.rangeClosed(-40, 40).parallel().mapToObj(row -> {
                int x = row * 1500, land = 0, n = 0;
                double top = -1e9, bottom = 1e9;
                TerrainEngine.Column c = new TerrainEngine.Column();
                for (int z = -60_000; z <= 60_000; z += 1500) {
                    e.sample(x, z, c);
                    n++;
                    if (c.height >= EngineSettings.SEA_LEVEL) land++;
                    top = Math.max(top, c.height);
                    bottom = Math.min(bottom, c.height);
                    assertTrue(!Double.isNaN(c.height) && c.height >= EngineSettings.MIN_Y && c.height <= EngineSettings.MAX_Y,
                            s + ": height " + c.height + " at " + x + "," + z);
                    assertTrue(c.waterTop <= EngineSettings.MAX_Y, s + ": water " + c.waterTop);
                }
                return new double[]{land, n, top, bottom};
            }).reduce((p, q) -> new double[]{p[0] + q[0], p[1] + q[1], Math.max(p[2], q[2]), Math.min(p[3], q[3])}).orElseThrow();
            int land = (int) all[0], n = (int) all[1];
            System.out.printf("%s: land %d%%, %.0f..%.0f%n", s, land * 100 / n, all[3], all[2]);
            assertTrue(land > n / 20 && land < n * 19 / 20, s + ": land " + land + " of " + n);
        }
    }

    @Test
    void pregenerationCoversItsSquareOnceNearestFirst() {
        int r = 40;
        Set<Long> seen = new HashSet<>();
        int lastRing = 0;
        for (long i = 0; i < (2L * r + 1) * (2L * r + 1); i++) {
            int[] o = SpiralOrder.at(i);
            int ring = Math.max(Math.abs(o[0]), Math.abs(o[1]));
            assertTrue(ring <= r && ring >= lastRing, "chunk " + i + " at " + o[0] + "," + o[1]);
            lastRing = ring;
            assertTrue(seen.add(((long) o[0] << 32) ^ (o[1] & 0xffffffffL)), "twice: " + o[0] + "," + o[1]);
        }
        assertEquals((2 * r + 1) * (2 * r + 1), seen.size());
    }
}
