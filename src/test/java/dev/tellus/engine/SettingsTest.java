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
            EngineSettings.continents(),
            new EngineSettings(20000, 0.72, 2800, 320, 230, 60, 100, 0.45), // supercontinent
            EngineSettings.highlands(),
            EngineSettings.tall(),
            new EngineSettings(14000, 0.55, 1500, 150, 50, 30, 40, 0.5), // plains
            new EngineSettings(6000, 0.2, 1000, 80, 0, 0, 0, 0, EngineSettings.Room.STANDARD, new EngineSettings.Rivers(0.5, 0.3, 0, 0.5), new EngineSettings.Country(0, 0, 0.5, 0)), // every slider at its low end
            new EngineSettings(24000, 0.8, 4000, 600, 350, 140, 180, 1, EngineSettings.Room.STANDARD, new EngineSettings.Rivers(2, 2.5, 2.5, 2.5), new EngineSettings.Country(0, 2, 2, 2)), // and at its high end
            // (Joined continents apart from that: with four fifths of land in groups of huge plates there is no sea for 100 000 blocks.)
            new EngineSettings(6000, 0.5, 2300, 390, 220, 60, 90, 0.55, EngineSettings.Room.STANDARD, EngineSettings.Rivers.USUAL, new EngineSettings.Country(1, 1)),
    };

    /** Numbers no slider gives, but a save or a data pack may: land that is no number, or a chunk that is never done. */
    @Test
    void wildNumbersStillMakeLand() {
        for (double v : new double[]{0, -1, 1e-9, 1e12, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            EngineSettings s = new EngineSettings(v, v, v, v, v, v, v, v, EngineSettings.Room.STANDARD,
                    new EngineSettings.Rivers(v, v, v, v), new EngineSettings.Country(v, v, v, v));
            TerrainEngine e = new TerrainEngine(5, s);
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < 36; i++) {
                e.sample((i / 6) * 97, (i % 6) * 97, c);
                assertTrue(Double.isFinite(c.height), "no height with every setting " + v);
            }
        }
    }

    @Test
    void everySettingMakesLandSeaAndAValidColumn() {
        for (EngineSettings s : CASES) {
            TerrainEngine e = new TerrainEngine(12345, s);
            // Squares of 9 x 9 places in parallel (places far apart one after another would have
            // the engine work out the same surroundings many times): land, columns, highest, lowest.
            // (Every third square: all of them took twelve minutes.)
            double[] all = IntStream.range(0, 81).filter(q -> (q / 9 + q % 9) % 3 == 0).parallel().mapToObj(square -> {
                int land = 0, n = 0;
                double top = -1e9, bottom = 1e9;
                TerrainEngine.Column c = new TerrainEngine.Column();
                for (int place = 0; place < 81; place++) {
                    int x = ((square / 9) * 9 + place / 9 - 40) * 1500, z = ((square % 9) * 9 + place % 9 - 40) * 1500;
                    e.sample(x, z, c);
                    n++;
                    if (c.height >= EngineSettings.SEA_LEVEL) land++;
                    top = Math.max(top, c.height);
                    bottom = Math.min(bottom, c.height);
                    assertTrue(!Double.isNaN(c.height) && c.height >= s.room().bottom && c.height <= s.room().top,
                            s + ": height " + c.height + " at " + x + "," + z);
                    assertTrue(c.waterTop <= s.room().top, s + ": water " + c.waterTop);
                }
                return new double[]{land, n, top, bottom};
            }).reduce((p, q) -> new double[]{p[0] + q[0], p[1] + q[1], Math.max(p[2], q[2]), Math.min(p[3], q[3])}).orElseThrow();
            int land = (int) all[0], n = (int) all[1];
            System.out.printf("%s: land %d%%, %.0f..%.0f%n", s, land * 100 / n, all[3], all[2]);
            assertTrue(land > n / 20 && land < n * 19 / 20, s + ": land " + land + " of " + n);
        }
    }

    /** (A biome without one threw the game out of the settings screen: wet meadows, 0.8.8.1 to 0.8.8.3.) */
    @Test
    void everyBiomeHasAColourOnTheMap() {
        for (int b = 0; b < Biomes.count(); b++) {
            dev.tellus.engine.tools.MapColors.biome(b);
            dev.tellus.engine.tools.MapColors.ground(b);
            dev.tellus.engine.tools.MapColors.leaves(b);
            dev.tellus.engine.tools.MapColors.trees(b);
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
