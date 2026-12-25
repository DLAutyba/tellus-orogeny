package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Rivers seen along and across: the water falls downstream without steps up or long artificial
 * flats, the channel holds level water between banks above it, the floodplain does not sink
 * below the river, and rivers reach the sea at its level with no step and no dry gap. Checked
 * for each kind of river (mountain, plain, dry steppe, large, small) on several seeds.
 */
class RiverProfileTest {
    /** Test seeds: two plain ones and the engine seed of a world the user played. */
    private static final long[] SEEDS = {12345, 42, 144290830013914054L};
    private static final int SEA = EngineSettings.SEA_LEVEL;
    private static final int R = 9000;

    enum Kind { MOUNTAIN, PLAIN, STEPPE, LARGE, SMALL }

    private static List<Hydrology.Piece> pieces(TerrainEngine e) {
        List<Hydrology.Piece> all = new ArrayList<>();
        // (Dry beds have no water to check: see BrookTest.)
        e.hydrology().forEachRiver(-R, -R, R, R, p -> {
            if (!p.dry) all.add(p);
        });
        return all;
    }

    /** Big rivers of a wider area: there are few of them. */
    private static List<Hydrology.Piece> large(TerrainEngine e) {
        List<Hydrology.Piece> all = new ArrayList<>();
        Hydrology h = e.hydrology();
        for (int i = -200; i < 200; i++) {
            for (int j = -200; j < 200; j++) {
                long n = Hydrology.id(i, j);
                if (h.ocean(n) || Hydrology.width(h.acc(n)) < 30) continue;
                Hydrology.Piece p = h.cachedPiece(n);
                if (p != null) all.add(p);
            }
        }
        return all;
    }

    private static List<Kind> kinds(Hydrology h, Hydrology.Piece p) {
        List<Kind> k = new ArrayList<>();
        double s = p.surface(0.5, 0, true), w = p.w[p.segs / 2];
        if (p.steep >= 0.6 || s > SEA + 90) k.add(Kind.MOUNTAIN);
        if (p.steep < 0.3 && s < SEA + 40) k.add(Kind.PLAIN);
        if (h.rain(p.pb.node) < 0.3) k.add(Kind.STEPPE);
        if (w >= 30) k.add(Kind.LARGE);
        if (w <= 6) k.add(Kind.SMALL);
        return k;
    }

    /** Point and unit direction of the middle line at tg. */
    private static double[] at(Hydrology.Piece p, double tg) {
        double f = MathUtil.clamp(tg, 0, 1) * p.segs;
        int k = Math.min(p.segs - 1, (int) f);
        double t = f - k, vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(vx, vz));
        return new double[]{p.x[k] + vx * t, p.z[k] + vz * t, vx / l, vz / l};
    }

    private static boolean wet(TerrainEngine.Column c) {
        return c.waterTop > Math.floor(c.height);
    }

    @Test
    void longitudinalProfilesFallSteadily() {
        Map<Kind, int[]> seen = new EnumMap<>(Kind.class);
        List<String> rises = new ArrayList<>(), jumps = new ArrayList<>();
        long samples = 0, dry = 0, meets = 0;
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            List<Hydrology.Piece> all = new ArrayList<>(), some = pieces(e);
            for (int i = 0; i < some.size(); i += 3) all.add(some.get(i));
            all.addAll(large(e));
            for (Hydrology.Piece p : all) {
                for (Kind k : kinds(e.hydrology(), p)) seen.computeIfAbsent(k, x -> new int[1])[0]++;
                double step = 1.5 / Math.max(1, length(p));
                int low = Integer.MAX_VALUE, prev = Integer.MIN_VALUE;
                for (double tg = p.spring ? 0.5 : 0.03; tg < 0.97; tg += step) { // (a spring is in the middle of its piece)
                    double[] a = at(p, tg);
                    e.sample((int) Math.round(a[0]), (int) Math.round(a[1]), c);
                    samples++;
                    if (!wet(c)) {
                        dry++;
                        continue;
                    }
                    // A river meeting a lake joins the lake surface, which may stand a block above
                    // the river just upstream. Anything more is water climbing.
                    if (c.waterTop == low + 1 && c.lake) meets++;
                    else if (c.waterTop > low) rises.add(seed + " " + (int) a[0] + "," + (int) a[1] + " " + c.waterTop + " after " + low + (c.lake ? " lake" : "") + (c.delta ? " delta" : ""));
                    // (A steep reach comes down in small falls of up to five blocks, since 0.8.6.3.)
                    if (!p.falls() && prev != Integer.MIN_VALUE && prev - c.waterTop > 5) {
                        jumps.add(seed + " " + (int) a[0] + "," + (int) a[1] + " " + prev + "->" + c.waterTop);
                    }
                    low = Math.min(low, c.waterTop);
                    prev = c.waterTop;
                }
            }
        }
        System.out.printf("longitudinal: %d samples, %d dry, %d rivers joining a lake a block higher, %d rises (%d in lakes), %d jumps, kinds %s%n", samples, dry, meets, rises.size(),
                rises.stream().filter(r -> r.endsWith(" lake")).count(), jumps.size(), counts(seen));
        rises.stream().filter(r -> !r.endsWith(" lake")).limit(8).forEach(System.out::println);
        for (Kind k : Kind.values()) assertTrue(seen.containsKey(k) && seen.get(k)[0] >= 10, "too few " + k + " rivers: " + counts(seen));
        assertTrue(dry <= samples / 25, dry + " of " + samples + " middle-line columns are dry");
        // Rivers rising in a lake: a lake beside the river that stands higher than the river
        // passing it (the lake wins over the channel; the reverse stood walls of lake water
        // beside the river). Known and bounded; elsewhere water must not climb.
        List<String> inLakes = rises.stream().filter(r -> r.endsWith(" lake")).toList();
        List<String> elsewhere = rises.stream().filter(r -> !r.endsWith(" lake")).toList();
        assertTrue(inLakes.size() <= samples / 500, inLakes.size() + " rises in lakes, first: " + first(inLakes));
        assertTrue(elsewhere.size() <= samples / 4000, elsewhere.size() + " places where the water rises downstream, first: " + first(elsewhere));
        assertTrue(jumps.size() <= samples / 4000, jumps.size() + " steps of more than 5 blocks without a waterfall, first: " + first(jumps));
    }

    @Test
    void crossSectionsHoldLevelWaterAndDryFloodplains() {
        List<String> uneven = new ArrayList<>(), sunk = new ArrayList<>();
        long sections = 0, floodplain = 0, far = 0, farSunk = 0;
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            List<Hydrology.Piece> all = pieces(e);
            for (int i = 0; i < all.size(); i += 3) {
                Hydrology.Piece p = all.get(i);
                if (p.falls()) continue;
                for (double tg = p.spring ? 0.65 : 0.2; tg < 0.85; tg += 0.15) {
                    double[] a = at(p, tg);
                    double half = 0.5 * p.w[Math.min(p.segs, (int) Math.round(tg * p.segs))];
                    e.sample((int) Math.round(a[0]), (int) Math.round(a[1]), c);
                    if (!wet(c) || c.lake || c.delta || c.offshore || c.waterTop <= SEA) continue;
                    int water = c.waterTop;
                    sections++;
                    for (int o = (int) -half - 24; o <= half + 24; o++) {
                        int x = (int) Math.floor(a[0] - a[3] * o), z = (int) Math.floor(a[1] + a[2] * o);
                        e.sample(x, z, c);
                        double ao = Math.abs(o);
                        if (ao < half - 1.5 && wet(c) && c.waterTop != water && c.riverWidth > 0) {
                            uneven.add(seed + " " + x + "," + z + " " + c.waterTop + " in " + water);
                        }
                        if (ao > half + 2 && !wet(c)) {
                            // (A brook on a slope only holds a narrow bank: the slope goes on down behind it.)
                            boolean near = ao <= half + (half < 1.5 ? 6 : 10);
                            if (near) floodplain++;
                            else far++;
                            if (Math.floor(c.height) < water && !near) farSunk++;
                            if (Math.floor(c.height) < water && near) sunk.add(seed + " " + x + "," + z + " ground " + (int) Math.floor(c.height) + " beside water " + water);
                        }
                    }
                }
            }
        }
        System.out.printf("cross-sections: %d, %d near-bank columns, %d uneven, %d sunk near, %d of %d sunk 10-24 blocks out%n",
                sections, floodplain, uneven.size(), sunk.size(), farSunk, far);
        assertTrue(sections > 500, "too few sections: " + sections);
        assertTrue(uneven.size() <= sections / 50, uneven.size() + " uneven water surfaces, first: " + first(uneven));
        // (Some is natural: a stream winding over a meadow has built up its own banks, and the land
        // behind them lies lower. Compared with photos of such streams for 0.6.7, was 1 in 200.)
        assertTrue(sunk.size() <= floodplain / 150, sunk.size() + " dry floodplain columns below the river, first: " + first(sunk));
    }

    @Test
    void riversMeetTheSeaAtItsLevel() {
        List<String> gaps = new ArrayList<>(), steps = new ArrayList<>(), flats = new ArrayList<>();
        int mouths = 0;
        for (long seed : SEEDS) {
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (Hydrology.Piece p : pieces(e)) {
                if (!p.coastal || p.coastTg >= 1) continue;
                mouths++;
                double len = length(p), step = 1.0 / len;
                double from = Math.max(0.5, p.coastTg - 120 / len), to = Math.min(1, p.coastTg + 15 / len);
                // How long the river would naturally stay at the sea's level before the coast.
                double drop = p.surface(from, 0, true) - (SEA - 1);
                double natural = drop <= 0 ? len : Math.max(0, (p.coastTg - from) * len / drop); // (the coast may lie before the first point looked at)
                int flat = 0;
                boolean gap = false;
                for (double tg = from; tg <= to; tg += step) {
                    double[] a = at(p, tg);
                    e.sample((int) Math.round(a[0]), (int) Math.round(a[1]), c);
                    if (!wet(c)) {
                        if (tg > p.coastTg - 10 / len && !gap) {
                            gaps.add(seed + " " + (int) a[0] + "," + (int) a[1]);
                            gap = true;
                        }
                        continue;
                    }
                    if (tg >= p.coastTg && c.waterTop != SEA - 1 && !c.lake) {
                        steps.add(seed + " " + (int) a[0] + "," + (int) a[1] + " water " + c.waterTop);
                        break;
                    }
                    if (tg < p.coastTg && c.waterTop == SEA - 1 && !c.offshore && !c.delta) flat++;
                }
                if (flat > natural + 25) flats.add(seed + " " + (int) p.x[p.segs / 2] + "," + (int) p.z[p.segs / 2] + " " + flat + " blocks flat, natural " + (int) natural);
            }
        }
        System.out.printf("mouths: %d, %d dry gaps, %d steps, %d long flats%n", mouths, gaps.size(), steps.size(), flats.size());
        assertTrue(mouths >= 20, "too few river mouths: " + mouths);
        assertTrue(gaps.size() <= mouths / 20, gaps.size() + " dry gaps between river and sea, first: " + first(gaps));
        assertTrue(steps.size() <= mouths / 20, steps.size() + " mouths with water off the sea's level, first: " + first(steps));
        assertTrue(flats.size() <= mouths / 20, flats.size() + " artificial flats before the sea, first: " + first(flats));
    }

    @Test
    void coastsAndDeltasDoNotDependOnOrderOrCache() {
        for (long seed : SEEDS) {
            TerrainEngine probe = new TerrainEngine(seed, EngineSettings.defaults());
            List<double[]> spots = new ArrayList<>();
            double[] delta = null, estuary = null;
            Hydrology h = probe.hydrology();
            outer:
            for (int i = -150; i < 150; i += 2) {
                for (int j = -150; j < 150; j += 2) {
                    Hydrology.Mouth m = h.mouth(Hydrology.id(i, j));
                    if (m == null) continue;
                    if (m.delta && delta == null) delta = new double[]{m.apexX, m.apexZ};
                    if (!m.delta && estuary == null) estuary = new double[]{m.x + m.ux * m.coast, m.z + m.uz * m.coast};
                    if (delta != null && estuary != null) break outer;
                }
            }
            if (delta != null) spots.add(delta);
            if (estuary != null) spots.add(estuary);
            assertTrue(!spots.isEmpty(), "no river mouth near the origin of seed " + seed);
            for (double[] s : spots) {
                int n = 80, x0 = (int) s[0] - n / 2, z0 = (int) s[1] - n / 2;
                double[] cold = grid(new TerrainEngine(seed, EngineSettings.defaults()), x0, z0, n, 0);
                TerrainEngine warm = new TerrainEngine(seed, EngineSettings.defaults());
                grid(warm, x0 + 900, z0 - 700, 32, 0); // caches filled from elsewhere first
                double[] shuffled = grid(warm, x0, z0, n, 1);
                double[] parallel = grid(new TerrainEngine(seed, EngineSettings.defaults()), x0, z0, n, 2);
                for (int k = 0; k < cold.length; k++) {
                    assertEquals(cold[k], shuffled[k], "warm cache, shuffled chunks: differs at " + (x0 + k % n) + "," + (z0 + k / n) + " seed " + seed);
                    assertEquals(cold[k], parallel[k], "parallel: differs at " + (x0 + k % n) + "," + (z0 + k / n) + " seed " + seed);
                }
            }
        }
    }

    /** Samples an n x n block grid. Order 0: rows; 1: 16 x 16 chunks in a shuffled order; 2: parallel rows. */
    private static double[] grid(TerrainEngine e, int x0, int z0, int n, int order) {
        double[] out = new double[n * n];
        if (order == 2) {
            IntStream.range(0, n).parallel().forEach(j -> {
                TerrainEngine.Column c = new TerrainEngine.Column();
                for (int i = n - 1; i >= 0; i--) out[j * n + i] = key(e, x0 + i, z0 + j, c);
            });
            return out;
        }
        TerrainEngine.Column c = new TerrainEngine.Column();
        if (order == 0) {
            for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) out[j * n + i] = key(e, x0 + i, z0 + j, c);
            return out;
        }
        int cn = (n + 15) / 16;
        List<Integer> chunks = new ArrayList<>();
        for (int k = 0; k < cn * cn; k++) chunks.add(k);
        java.util.Collections.shuffle(chunks, new java.util.Random(7));
        for (int ch : chunks) {
            for (int j = (ch / cn) * 16; j < Math.min(n, (ch / cn) * 16 + 16); j++) {
                for (int i = (ch % cn) * 16; i < Math.min(n, (ch % cn) * 16 + 16); i++) out[j * n + i] = key(e, x0 + i, z0 + j, c);
            }
        }
        return out;
    }

    private static double key(TerrainEngine e, int x, int z, TerrainEngine.Column c) {
        e.sample(x, z, c);
        return c.height * 1e6 + c.waterTop * 100 + c.riverWidth + (c.delta ? 0.25 : 0) + (c.offshore ? 0.5 : 0);
    }

    private static double length(Hydrology.Piece p) {
        double l = 0;
        for (int k = 0; k < p.segs; k++) l += Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
        return l;
    }

    private static String counts(Map<Kind, int[]> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Kind, int[]> en : m.entrySet()) b.append(en.getKey()).append('=').append(en.getValue()[0]).append(' ');
        return b.toString().trim();
    }

    private static String first(List<String> l) {
        return l.isEmpty() ? "" : l.get(0);
    }
}
