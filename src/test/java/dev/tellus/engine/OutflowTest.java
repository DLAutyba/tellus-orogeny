package dev.tellus.engine;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Where the water goes in the end: into the sea or, in dry country, into a lake without a way out. */
class OutflowTest {
    private static final int HALF = 6000 / RiverNodes.G;

    @Test
    void riversDoNotEndInSmallPits() {
        LongStream.of(8084459211682318131L, 502383406729115088L, 42).parallel().forEach(seed -> {
            TerrainEngine engine = new TerrainEngine(seed, EngineSettings.defaults());
            Hydrology h = engine.hydrology();
            for (int i = -HALF; i <= HALF; i++) {
                for (int j = -HALF; j <= HALF; j++) {
                    long n = RiverNodes.id(i, j);
                    if (h.drainage.ocean(n) || !h.streams.runs(n) || Streams.width(h.levels.acc(n)) < 8) continue;
                    long d = h.drainage.next(n);
                    if (d == RiverNodes.NONE || !h.drainage.ocean(d)) continue;
                    assertTrue(openWater(engine, h.nodes.nodeX(d), h.nodes.nodeZ(d)), "seed " + seed + ": river ends in a pit at " + h.nodes.nodeX(d) + "," + h.nodes.nodeZ(d));
                }
            }
        });
    }

    /** Whether low ground around here goes on for at least a quarter of a square kilometre. */
    private static boolean openWater(TerrainEngine engine, double x, double z) {
        int step = 16, need = 250_000 / (step * step);
        TerrainEngine.Column c = new TerrainEngine.Column();
        // The mouth may lie a little off the middle of its cell.
        for (int a = -5; a <= 5; a++) {
            for (int b = -5; b <= 5; b++) {
                int i0 = (int) Math.floor(x / step) + a, j0 = (int) Math.floor(z / step) + b;
                if (!low(engine, i0 * step, j0 * step, c)) continue;
                Set<Long> seen = new HashSet<>();
                ArrayDeque<int[]> open = new ArrayDeque<>();
                open.add(new int[]{i0, j0});
                seen.add(RiverNodes.id(i0, j0));
                while (!open.isEmpty() && seen.size() < need) {
                    int[] p = open.poll();
                    for (int q = 0; q < 4; q++) {
                        int i = p[0] + (q == 0 ? 1 : q == 1 ? -1 : 0), j = p[1] + (q == 2 ? 1 : q == 3 ? -1 : 0);
                        if (low(engine, i * step, j * step, c) && seen.add(RiverNodes.id(i, j))) open.add(new int[]{i, j});
                    }
                }
                if (seen.size() >= need) return true; // (else a puddle beside the mouth)
            }
        }
        return false;
    }

    private static boolean low(TerrainEngine engine, int x, int z, TerrainEngine.Column c) {
        engine.sample(x, z, c);
        return c.height < EngineSettings.SEA_LEVEL && !c.lake;
    }

    @Test
    void someLakesInDryCountryHaveNoWayOut() {
        TerrainEngine engine = new TerrainEngine(115, EngineSettings.defaults());
        Hydrology h = engine.hydrology();
        TerrainEngine.Column c = new TerrainEngine.Column();
        Set<Long> closed = new HashSet<>();
        for (int i = -8000 / RiverNodes.G; i <= 8000 / RiverNodes.G; i++) {
            for (int j = -8000 / RiverNodes.G; j <= 8000 / RiverNodes.G; j++) {
                long n = RiverNodes.id(i, j);
                if (h.drainage.ocean(n)) continue;
                RiverNodes.Lake lake = h.drainage.wetLakeAt(n);
                if (lake == null || lake.outlet != RiverNodes.NONE || !closed.add(lake.pit)) continue;
                assertTrue(h.nodes.rain(lake.pit) < 0.42, "a lake without a way out in wet country");
                engine.sample((int) h.nodes.nodeX(lake.pit), (int) h.nodes.nodeZ(lake.pit), c);
                assertTrue(c.waterTop > Math.floor(c.height), "no water in the lake at " + h.nodes.nodeX(lake.pit) + "," + h.nodes.nodeZ(lake.pit));
            }
        }
        assertFalse(closed.isEmpty(), "no such lake around the origin of seed 115");
    }
}
