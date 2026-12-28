package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** How much water comes together at a node, how high the river stands there, and how broad and deep its valley is. */
final class RiverLevels {
    private final Hydrology hub;
    private final long seed;
    private final Noise courseNoise;

    RiverLevels(Hydrology hub) {
        this.hub = hub;
        this.seed = hub.seed;
        this.courseNoise = hub.courseNoise;
    }

    // ------------------------------------------------- discharge and surface

    /** Water gathered at this node from everything upstream, in node areas of rain. */
    double acc(long n) {
        Tile t = hub.nodes.tile(n);
        float v = (float) FLOATS.getAcquire(t.acc, idx(n));
        return Float.isNaN(v) ? solve(n, new HashMap<>())[0] : v;
    }

    /** River surface Y at this node; never higher than upstream. */
    double surf(long n) {
        float v = hub.nodes.tile(n).level[idx(n)];
        return Float.isNaN(v) ? grade(n) : v;
    }

    /**
     * The level a river really has at a node. Just under the ground everywhere it would step down a
     * block every hundred blocks even on a plain, like a mountain stream. A real river in calm
     * country keeps one level for a long way, cutting into rising land (its valley gets deeper
     * upstream), and comes down in short rapids between such reaches. So: going up from the sea or
     * a lake, the river keeps the level of the node below for as long as it can cut that deep,
     * and then climbs up to its land again.
     */
    private double grade(long n) {
        List<Long> path = new ArrayList<>();
        long cur = n;
        double below = Double.NEGATIVE_INFINITY;
        while (true) {
            float v = hub.nodes.tile(cur).level[idx(cur)];
            if (!Float.isNaN(v)) {
                below = v;
                break;
            }
            path.add(cur);
            if (hub.drainage.wetLakeAt(cur) != null || path.size() > 8192) break;
            long d = hub.drainage.next(cur);
            if (d == NONE) break;
            if (hub.drainage.ocean(d)) {
                below = EngineSettings.SEA_LEVEL - 1;
                break;
            }
            cur = d;
        }
        Map<Long, double[]> done = new HashMap<>();
        for (int i = path.size() - 1; i >= 0; i--) {
            long m = path.get(i);
            double[] u = known(m, done);
            if (u == null) u = solve(m, done);
            double top = hub.drainage.wetLakeAt(m) != null || below == Double.NEGATIVE_INFINITY ? u[1] : Math.min(u[1], valleyLevel(m, u[0]));
            float v = (float) levelAt(m, u[0], top, below);
            Tile t = hub.nodes.tile(m);
            t.level[idx(m)] = v; // the same value whoever computes it, so a race does no harm
            below = v;
        }
        return below;
    }

    /**
     * The highest a stream can lie at a node (discharge a) in the valley of a bigger river: on the
     * floodplain it runs at that river's level, and it comes down the valley's side like the land.
     * Infinite where no bigger river is near. (A bigger river never asks for a smaller one's
     * level, so this always ends.)
     */
    double valleyLevel(long n, double a) {
        return valleyLevel(n, hub.nodes.nodeX(n), hub.nodes.nodeZ(n), a);
    }

    /** The same for a stream that passes node n at (x, z). */
    double valleyLevel(long n, double x, double z, double a) {
        double best = Double.POSITIVE_INFINITY, land = Double.NaN;
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                if (i == 0 && j == 0) continue;
                long m = id(ni(n) + i, nj(n) + j);
                if (hub.drainage.ocean(m) || hub.drainage.wetLakeAt(m) != null) continue;
                double am = acc(m);
                if (am <= 1.3 * a || !hub.streams.runs(m)) continue;
                long d = hub.drainage.next(m);
                if (d == NONE) continue;
                double ax = hub.nodes.nodeX(m), az = hub.nodes.nodeZ(m), vx = hub.nodes.nodeX(d) - ax, vz = hub.nodes.nodeZ(d) - az;
                double t = MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / Math.max(1, vx * vx + vz * vz), 0, 1);
                double ox = x - ax - t * vx, oz = z - az - t * vz, dist = Math.hypot(ox, oz), w = hub.streams.wide(am);
                double from = surf(m), to = hub.drainage.ocean(d) ? EngineSettings.SEA_LEVEL - 1 : surf(d);
                double level = MathUtil.lerp(t, from, to);
                if (level >= best) continue;
                if (Double.isNaN(land)) land = hub.drainage.ground(n);
                boolean left = vx * oz - vz * ox > 0;
                double out = Math.max(0, dist - (hub.drainage.ocean(d) ? valleyFoot(m, left) : MathUtil.lerp(t, valleyFoot(m, left), valleyFoot(d, left))));
                best = Math.min(best, level + Channels.upFrom(out) * Math.max(hub.nodes.steep(m), (land - level - 1) / (VALLEY_CLIMB + 3 * w)));
            }
        }
        return best;
    }

    /** How far the level ground of the valley of the river at node n, with its terraces, reaches from the river's course on one side. */
    double valleyFoot(long n, boolean left) {
        double w = hub.streams.wide(acc(n)), wide = floor(n, left);
        return Math.max(w * 0.5 + Mouths.floodplain(w, hub.nodes.steep(n), wetness(n)), wide <= 0 ? 0 : wide + terraces(vale(n, w), wide) + 10);
    }

    /** Level at node n with discharge a, its highest possible level and the level downstream. */
    private double levelAt(long n, double a, double top, double below) {
        if (below == Double.NEGATIVE_INFINITY || hub.drainage.wetLakeAt(n) != null) return top;
        double w = hub.streams.wide(a), cut = incision(n, w);
        if (below >= top - cut) return below;
        // Up a stretch of rapids: sometimes most of the way that the valley's depth allows, sometimes
        // less, so valleys differ in depth.
        double r = Hash.unit(Hash.mix(n ^ seed ^ 0x9A71D5L)), calm = 1 - MathUtil.smoothstep(0.32, 0.8, hub.nodes.steep(n));
        double least = MathUtil.lerp(calm, 0, Math.min(cut, Math.max(0, shallowest(cut(n)) - bankCut(w))));
        double level = MathUtil.lerp(calm, Math.max(top - cut, MathUtil.lerp(Math.min(1, 0.45 + 0.9 * r), below, top)), MathUtil.lerp(0.15 + 0.55 * r, top - cut, top - least));
        // (Into a plateau it has cut as deep as it could, all the way.)
        double canyon = Math.min(1, 2 * canyon(n, w));
        if (canyon > 0) level = MathUtil.lerp(canyon, level, top - cut);
        // In calm country half a block above a whole level: far from flickering between two.
        if (calm > 0.5) {
            level = Math.floor(level) + 0.5;
            if (level > top) level -= 1;
        }
        // (Over a long steep drop it has cut itself a gorge from the edge back: less steep, and it does not begin all at once.)
        return Math.max(below, level - (1 - calm) * MathUtil.clamp(0.4 * (level - below - 22), 0, 9));
    }

    /** How far the water of a river of width w always lies below its land. */
    private static double bankCut(double w) {
        return 1.2 + 0.04 * w;
    }

    /**
     * How strong the valley of a river of width w is at node n: 0 none to speak of, the water a block or two below
     * the land; 1/2 an ordinary one, two to five blocks deep with a small floodplain; 1 a deep one, five to ten
     * blocks, with a broad floor and terraces. Nothing here is left to chance: it takes water, land that stands high
     * over the sea or the lake the river runs to, and a slope on the way there. (Streams between mountains 1/2:
     * there the slopes decide.)
     */
    double vale(long n, double w) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        float drive = t.vale[k];
        if (Float.isNaN(drive)) t.vale[k] = drive = (float) drive(n); // the same value whoever computes it
        double v = drive * (0.5 + 0.6 * MathUtil.smoothstep(2, 12, w));
        return MathUtil.lerp(MathUtil.smoothstep(0.34, 0.7, t.steep[k]) * (1 - MathUtil.smoothstep(8, 20, w)), MathUtil.clamp(v, 0, 1) * MathUtil.smoothstep(1.2, 4.5, w), 0.5);
    }

    /** What drives the rivers around node n to cut into their land. */
    private double drive(long n) {
        double land = hub.drainage.ground(n), high = land - Math.max(EngineSettings.SEA_LEVEL - 1, hub.drainage.lakeBelow(n));
        // How far the land falls within about two thousand blocks down the river, or until its lake.
        long at = n;
        for (int i = 0; i < 16; i++) {
            long d = hub.drainage.next(at);
            if (d == NONE) break;
            at = d;
            if (hub.drainage.ocean(d) || hub.drainage.wetLakeAt(d) != null) break;
        }
        double fall = land - (hub.drainage.ocean(at) ? EngineSettings.SEA_LEVEL - 1 : hub.drainage.ground(at));
        // (High level country is cut deep as well, not only slopes; low plains by the sea never.)
        return 0.5 * MathUtil.smoothstep(2, 14, high) + 0.35 * MathUtil.smoothstep(14, 30, high) + 0.6 * MathUtil.smoothstep(1, 12, fall) + hub.nodes.wise(n).lift[idx(n)];
    }

    /**
     * The same as the depth of the valley follows it: a river that has cut deep further up has done so here as well,
     * or it could not flow. (A weak place down the river held up all of the valley above it.) Cached.
     */
    private double cut(long n) {
        List<Long> path = new ArrayList<>();
        float v = 0;
        for (long cur = n; cur != NONE && hub.drainage.wetLakeAt(cur) == null; cur = hub.courses.mainUpstream(cur)) {
            float c = hub.nodes.tile(cur).cut[idx(cur)];
            if (!Float.isNaN(c)) {
                v = c;
                break;
            }
            path.add(cur);
        }
        for (int i = path.size() - 1; i >= 0; i--) {
            long m = path.get(i);
            v = (float) Math.max(vale(m, hub.streams.wide(acc(m))), v - 0.012);
            hub.nodes.tile(m).cut[idx(m)] = v; // the same value whoever computes it
        }
        return v;
    }

    /** The least and the greatest depth of such a valley, in blocks from the land down to the water. */
    private static double shallowest(double vale) {
        return vale < 0.5 ? 4 * vale : 2 + 6 * (vale - 0.5);
    }

    private static double deepest(double vale) {
        return vale < 0.5 ? 2 + 6 * vale : 5 + 10 * (vale - 0.5);
    }

    /**
     * How far the level floor of the valley reaches from the river's course on its left or right: as far as the
     * river's bends swing where the valley is strong, broader in soft rock and old quiet land than in hard rock and
     * young land, and seldom alike on both sides. Another river of about the same size keeps its own land. Cached.
     */
    double floor(long n, boolean left) {
        Tile t = hub.nodes.wise(n);
        int k = idx(n);
        float v = left ? t.floorL[k] : t.floorR[k];
        if (!Float.isNaN(v)) return v;
        double l = 0, r = 0, a = acc(n), w = hub.streams.wide(a), x = hub.nodes.nodeX(n), z = hub.nodes.nodeZ(n);
        double wide = hub.streams.stream(n) != WATER ? 0 : MathUtil.smoothstep(0.25, 0.95, vale(n, w)) * (1 - MathUtil.smoothstep(0.34, 0.62, t.steep[k]));
        long d = hub.drainage.next(n), m = hub.courses.mainUpstream(n);
        if (wide > 0 && d != NONE && m != NONE) {
            // (A river of middle size has mostly cut straight down: the sides of its valley follow every bend of it. Only
            // in soft rock, or when it is big, it has swept a broad floor.)
            wide *= (0.85 * Courses.bendSize(Courses.bendLength(w), w) + 0.5 * w + 6) * MathUtil.lerp(MathUtil.smoothstep(10, 22, w), 0.7 * MathUtil.smoothstep(0.42, 0.2, t.hard[k]), MathUtil.lerp(t.hard[k], 1.25, 0.65));
            // (Towards the sea the land is too low for a valley.)
            if (hub.drainage.ocean(d)) wide *= 0.35;
            else if (hub.drainage.next(d) != NONE && hub.drainage.ocean(hub.drainage.next(d))) wide *= 0.7;
            double tilt = MathUtil.clamp(1.7 * courseNoise.sample(x / 900 + 3.3, z / 900 - 77.1), -1, 1);
            l = Math.min(FLOOR, wide * (1 + 0.55 * tilt));
            r = Math.min(FLOOR, wide * (1 - 0.55 * tilt));
            long dd = hub.drainage.next(d), mm = hub.courses.mainUpstream(m);
            double vx = hub.nodes.nodeX(d) - hub.nodes.nodeX(m), vz = hub.nodes.nodeZ(d) - hub.nodes.nodeZ(m);
            for (int i = -2; i <= 2; i++) {
                for (int j = -2; j <= 2; j++) {
                    long o = id(ni(n) + i, nj(n) + j);
                    if (o == n || o == d || o == m || o == dd || o == mm || hub.drainage.ocean(o) || !hub.streams.runs(o) || 1.3 * acc(o) < a) continue;
                    double ox = hub.nodes.nodeX(o) - x, oz = hub.nodes.nodeZ(o) - z, most = Math.max(0, 0.42 * Math.hypot(ox, oz) - w);
                    if (vx * oz - vz * ox > 0) l = Math.min(l, most);
                    else r = Math.min(r, most);
                }
            }
        }
        t.floorL[k] = (float) l;
        t.floorR[k] = (float) r;
        return left ? (float) l : (float) r;
    }

    /** The widest that floor may be on one side, and the widest its terraces there. */
    private static final double FLOOR = 130, TERRACES = 80;

    /** The widest that the terraces of such a valley are on one side, all together. */
    static double terraces(double vale, double floor) {
        return floor <= 0 ? 0 : MathUtil.smoothstep(0.52, 0.95, vale) * Math.min(TERRACES, 14 + 0.6 * floor);
    }

    /** How wet the country around a node is, 0 dry .. 1 marshy. */
    double wetness(long n) {
        return MathUtil.smoothstep(0.2, 0.9, hub.nodes.rain(n));
    }

    /** From 0 in a desert to 1 in meadows and forests: how well the banks here are held by grass. Up to 2 where the country is a swamp (see {@link #boggy}). */
    double green(long n) {
        Tile t = hub.nodes.wise(n);
        int k = idx(n);
        // (As the swamps of {@link Biomes}: warm, hardly above the sea, and wet, also by what the river itself gives: see {@link LakeShores#moisten}.)
        double bog = MathUtil.smoothstep(7.5, 8.3, t.heat[k]) * MathUtil.smoothstep(0.6, 0.45, t.steep[k]);
        if (bog > 0) bog *= MathUtil.smoothstep(8, 6.5, surf(n) - EngineSettings.SEA_LEVEL);
        if (bog > 0) {
            double wet = Math.sqrt(Math.max(0, t.rain[k] - 0.12 - 0.5 * Math.max(0, t.steep[k] - 0.22)) / 1.25);
            wet += MathUtil.lerp(MathUtil.smoothstep(1.5, 12, 0.5 * hub.streams.wide(acc(n))), 0.11, 0.3) * (1 - MathUtil.smoothstep(0.4, 0.6, wet));
            bog *= MathUtil.smoothstep(0.62, 0.66, wet);
        }
        return MathUtil.smoothstep(0.16, 0.56, hub.nodes.moist(n)) + bog;
    }

    /**
     * How high the land beside a river stands over its water in a swamp, where it is {@code rise} elsewhere: a third of
     * it lies under water, up to a block deep. {@code green}: see {@link #green}.
     */
    static double boggy(double rise, double green, double lie) {
        return green <= 1 ? rise : MathUtil.lerp(green - 1, rise, Math.min(rise, MathUtil.clamp(-0.2 + 1.5 * lie, -1.3, 1.2)));
    }

    /** How deep a river may run below its land here to keep its level. */
    private double incision(long n, double w) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        double calm = 1 - MathUtil.smoothstep(0.32, 0.8, t.steep[k]);
        // (A brook has no strength for a deep cut: that would be a crack in the plain.)
        double strong = MathUtil.smoothstep(1.8, 4, w);
        // (A big river goes on cutting where it breaks through a range of hills: that is how it drains the land behind.)
        return MathUtil.lerp(Math.max(calm, MathUtil.smoothstep(8, 20, w)), 2, Math.max(0.7, deepest(cut(n)) - bankCut(w))) + 9 * t.plateau[k] * (0.3 + 0.7 * strong) + CANYON * canyon(n, w);
    }

    /** How deep a river cuts into a plateau where the country is one of canyons. */
    private static final double CANYON = 78;

    /** How much of a canyon a river of width w has made at node n, 0..1: on plateaus, not on all of them, and rather in dry country. A brook has cut no deep one. */
    double canyon(long n, double w) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        double often = hub.engine.settings().country().canyons();
        if (t.plateau[k] <= 0.1 || often <= 0 || w < 0.9) return 0;
        // (By a lake the river lies at the lake's level, or it would drain it.)
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) if (hub.drainage.wetLakeAt(id(ni(n) + i, nj(n) + j)) != null) return 0;
        double x = hub.nodes.nodeX(n), z = hub.nodes.nodeZ(n);
        double where = courseNoise.sample(x / 5200 - 41.7, z / 5200 + 17.3) + 0.3 * (0.45 - wetness(n)) + 0.35 * (often - 1);
        return Math.min(1.4, 0.4 + 0.6 * often) * MathUtil.smoothstep(-0.12, 0.2, where) * MathUtil.smoothstep(0.1, 0.55, t.plateau[k]) * MathUtil.clamp((w - 0.6) / 4.2, 0, 1);
    }

    /** Known {acc, surface} of a node: from its tile, or from this solve if the tile was evicted. */
    private double[] known(long n, Map<Long, double[]> done) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        float a = (float) FLOATS.getAcquire(t.acc, k);
        if (!Float.isNaN(a)) return new double[]{a, t.surf[k]};
        return done.get(n);
    }

    /**
     * Computes discharge and surface for n and everything above it (iterative post-order). Results
     * also stay in a local map, so a tile evicted from the cache mid-way loses nothing.
     */
    private double[] solve(long n, Map<Long, double[]> done) {
        ArrayDeque<Long> stack = new ArrayDeque<>();
        HashSet<Long> onStack = new HashSet<>();
        List<Long> ups = new ArrayList<>(8);
        stack.push(n);
        onStack.add(n);
        while (!stack.isEmpty()) {
            long cur = stack.peek();
            if (known(cur, done) != null) {
                stack.pop();
                onStack.remove(cur);
                continue;
            }
            ups.clear();
            hub.streams.upstream(cur, ups);
            boolean ready = true;
            for (long u : ups) {
                if (known(u, done) == null && !onStack.contains(u)) {
                    stack.push(u);
                    onStack.add(u);
                    ready = false;
                }
            }
            if (!ready) continue;
            double sum = hub.nodes.runoff(cur);
            double upSurf = Double.MAX_VALUE;
            for (long u : ups) {
                double[] uk = known(u, done);
                if (uk == null) continue; // only on a cycle, which the rules should prevent
                sum += (float) uk[0];
                upSurf = Math.min(upSurf, (float) uk[1]);
            }
            double s;
            Lake wet = hub.drainage.wetLakeAt(cur);
            if (wet != null) {
                // (The height the lake's water really has, or its outlet would start a block above it.)
                s = Math.min(Math.floor(wet.water) - 0.01, upSurf);
            } else {
                s = Math.min(Math.max(hub.drainage.ground(cur) - bankCut(hub.streams.wide(sum)), hub.drainage.lakeBelow(cur)), upSurf);
            }
            float fs = (float) Math.max(EngineSettings.SEA_LEVEL - 1, s);
            float fa = (float) sum;
            done.put(cur, new double[]{fa, fs});
            Tile t = hub.nodes.tile(cur);
            int k = idx(cur);
            t.surf[k] = fs;
            FLOATS.setRelease(t.acc, k, fa); // last: a reader that sees acc also sees surf
            stack.pop();
            onStack.remove(cur);
        }
        return known(n, done);
    }
}
