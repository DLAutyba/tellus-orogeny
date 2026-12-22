package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * River mouths (docs/HYDROLOGY_GUIDE.md): deltas are rare and only where the conditions are
 * right, every delta channel is open water down to the sea, deltas differ from each other, and
 * sand bars sit under or just at the water.
 */
class MouthTest {
    private static final long[] SEEDS = {12345, 42, 144290830013914054L};
    private static final int R = 200; // nodes each way: about 51,000 blocks

    private record Found(TerrainEngine engine, Hydrology.Mouth mouth) {}

    private static List<Found> mouths(int[] count) {
        List<Found> out = new ArrayList<>();
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            Hydrology h = e.hydrology();
            for (int i = -R; i < R; i++) {
                for (int j = -R; j < R; j++) {
                    Hydrology.Mouth m = h.mouth(Hydrology.id(i, j));
                    if (m == null) continue;
                    count[m.kind]++;
                    out.add(new Found(e, m));
                }
            }
        }
        return out;
    }

    @Test
    void deltasAreRareAndOpenToTheSea() {
        int[] count = new int[3];
        List<Found> all = mouths(count);
        int total = count[0] + count[1] + count[2];
        System.out.printf("mouths %d: estuaries %d, deltas %d, bar mouths %d%n", total, count[0], count[1], count[2]);
        assertTrue(total >= 60, "too few river mouths to judge: " + total);
        assertTrue(count[Hydrology.Mouth.DELTA] >= 1, "no delta anywhere");
        assertTrue(count[Hydrology.Mouth.DELTA] * 10 <= total, "deltas are not rare: " + count[Hydrology.Mouth.DELTA] + " of " + total);
        assertTrue(count[Hydrology.Mouth.BARS] >= 1 && count[Hydrology.Mouth.ESTUARY] >= 1, "one kind of mouth everywhere");

        TerrainEngine.Column c = new TerrainEngine.Column();
        int S = Hydrology.Mouth.SEG, points = 0, dry = 0, highBars = 0, bars = 0;
        List<String> shapes = new ArrayList<>();
        for (Found f : all) {
            Hydrology.Mouth m = f.mouth();
            for (int b = 0; b < m.bar.length; b += 4) {
                bars++;
                f.engine().sample((int) Math.floor(m.bar[b]), (int) Math.floor(m.bar[b + 1]), c);
                if (c.height > EngineSettings.SEA_LEVEL + 1) highBars++;
            }
            if (!m.delta) continue;
            int mains = 0, creeks = 0;
            for (int q = 0; q < m.seg.length; q += S) {
                if (m.seg[q + 8] == 0) {
                    if (m.seg[q + 10] > 0) creeks++;
                    else mains++;
                }
                // Along every main channel: water at sea level over a bed below it.
                if (m.seg[q + 10] > 0 || m.seg[q + 6] < 0.1) continue;
                f.engine().sample((int) Math.floor(m.seg[q + 2]), (int) Math.floor(m.seg[q + 3]), c);
                points++;
                if (c.waterTop != EngineSettings.SEA_LEVEL - 1 || c.height >= EngineSettings.SEA_LEVEL - 1) {
                    dry++;
                    if (dry <= 5) System.out.printf("  dry channel at %.0f %.0f: height %.1f water %d%n", m.seg[q + 2], m.seg[q + 3], c.height, c.waterTop);
                }
            }
            shapes.add(String.format("%d mains %d creeks reach %.0f fan %.2f", mains, creeks, m.reach, m.fan));
            assertTrue(mains >= 2, "a delta with one channel at " + m.apexX + " " + m.apexZ);
        }
        System.out.printf("delta channel points %d, not open water %d; bars %d, above the sea %d%n", points, dry, bars, highBars);
        shapes.forEach(s -> System.out.println("  delta: " + s));
        assertTrue(dry * 50 <= points, "delta channels blocked: " + dry + " of " + points);
        // Most bars are shoals; only a few break the surface.
        assertTrue(highBars * 3 <= bars, "too many bars stand above the sea: " + highBars + " of " + bars);
        // No two deltas alike.
        assertEquals(shapes.size(), shapes.stream().distinct().count(), "two deltas with the same shape");
    }
}
