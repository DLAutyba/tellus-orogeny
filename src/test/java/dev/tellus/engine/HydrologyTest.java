package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HydrologyTest {
    private static final long SEED = 12345;

    @Test
    void waterNeverFlowsUphillAndAlwaysEnds() {
        Hydrology h = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        int rivers = 0;
        for (int i = -60; i < 60; i += 3) {
            for (int j = -60; j < 60; j += 3) {
                long n = Hydrology.id(i, j);
                if (h.ocean(n)) continue;
                if (h.acc(n) >= Hydrology.RIVER_MIN_ACC) rivers++;
                int steps = 0;
                for (long cur = n; cur != Hydrology.NONE; cur = h.next(cur)) {
                    long nx = h.next(cur);
                    if (nx != Hydrology.NONE && !h.ocean(nx)) {
                        assertTrue(h.surf(nx) <= h.surf(cur) + 1e-3, "uphill at " + Hydrology.ni(cur) + "," + Hydrology.nj(cur));
                        assertTrue(h.acc(nx) >= h.acc(cur) - 1e-3, "water lost at " + Hydrology.ni(cur) + "," + Hydrology.nj(cur));
                    }
                    assertTrue(++steps < 5000, "endless river from " + i + "," + j);
                }
            }
        }
        assertTrue(rivers > 50, "too few rivers: " + rivers);
    }

    @Test
    void resultDoesNotDependOnGenerationOrder() {
        Hydrology a = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        Hydrology b = new TerrainEngine(SEED, EngineSettings.defaults()).hydrology();
        // Warm b up from a far corner first, so its caches fill in a different order.
        for (int i = 120; i > 40; i -= 7) b.acc(Hydrology.id(i, -i));
        for (int i = -50; i < 50; i += 4) {
            for (int j = 50; j > -50; j -= 4) {
                long n = Hydrology.id(i, j);
                if (a.ocean(n)) continue;
                assertEquals(a.next(n), b.next(n), "next at " + i + "," + j);
                assertEquals(a.acc(n), b.acc(n), 1e-3, "acc at " + i + "," + j);
                assertEquals(a.surf(n), b.surf(n), 1e-3, "surface at " + i + "," + j);
            }
        }
    }

    @Test
    void riverColumnsHoldWater() {
        TerrainEngine e = new TerrainEngine(SEED, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        int river = 0, dryChannel = 0;
        for (int x = -6000; x < 6000; x += 7) {
            for (int z = -2000; z < 2000; z += 97) {
                e.sample(x, z, c);
                if (c.riverWidth <= 0) continue;
                river++;
                if (c.waterTop <= Math.floor(c.height)) dryChannel++;
            }
        }
        assertTrue(river > 20, "no rivers met: " + river);
        assertTrue(dryChannel <= river / 20, dryChannel + " of " + river + " channel columns are dry");
    }
}
