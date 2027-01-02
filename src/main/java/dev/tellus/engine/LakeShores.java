package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Lakes and their shores: outline, floor, shelves, wet hollows, and the damp air around open water. */
final class LakeShores {
    private final Hydrology hub;
    private final TerrainEngine engine;
    private final long seed;
    private final Noise bedNoise;
    private final Noise courseNoise;

    LakeShores(Hydrology hub) {
        this.hub = hub;
        this.engine = hub.engine;
        this.seed = hub.seed;
        this.bedNoise = hub.bedNoise;
        this.courseNoise = hub.courseNoise;
    }

    /** Whether there is a lake at one of the nodes around: a spring among rocks would stand in the middle of its water. */
    boolean byLake(double x, double z) {
        int i = (int) Math.floor(x / G), j = (int) Math.floor(z / G);
        for (int q = 0; q < 16; q++) {
            long m = id(i - 1 + q / 4, j - 1 + q % 4);
            if (!hub.drainage.ocean(m) && hub.drainage.wetLakeAt(m) != null) return true;
        }
        return false;
    }

    /** The highest ground so many blocks around a point. */
    double rim(double x, double z, double r) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double top = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) top = Math.max(top, hub.falls.groundAt(x + r * StrictMath.cos(i * Math.PI / 4), z + r * StrictMath.sin(i * Math.PI / 4), c));
        return top;
    }

    /** How much wider or narrower than its circle the pool at a source is at this place. */
    double poolShore(double x, double z) {
        return 1 + POOL_SHORE * MathUtil.clamp(1.3 * courseNoise.sample(x / 11 - 14.2, z / 11 + 6.1), -1, 1);
    }

    static final double POOL_SHORE = 0.32;
    /** How far the wet hollow around a spring reaches on each side of the first water, in blocks. */
    static final double SEEP = 3.2;

    /**
     * How the edge of the water leaves its smooth line here, -1..1: one value for every river near a
     * column. Mostly not at all; now and then a bay (positive) or a point of land. (Small bites
     * everywhere looked like noise, and every bank the same.)
     */
    double raggedAt(double x, double z) {
        double v = bedNoise.sample(x / 47 - 71.3, z / 47 + 8.9) + 0.12 * bedNoise.sample(x / 15 + 14.6, z / 15 - 52.2);
        return v == 0 ? 1e-9 : v;
    }

    /** The same for a river of this half width: a small stream grows wider and narrower by degrees. */
    private static double rag(double v, double half) {
        double big = MathUtil.smoothstep(2.4, 5, half);
        return MathUtil.lerp(big, MathUtil.clamp(1.1 * v, -0.5, 0.8), big == 0 ? 0 : Math.signum(v) * MathUtil.smoothstep(0.26, 0.62, Math.abs(v)));
    }

    /** The most that the edge of a river of this half width leaves its smooth line, in blocks. */
    static double ragSize(double half) {
        return MathUtil.lerp(MathUtil.smoothstep(2.2, 3.2, half), 0.46 + 0.26 * half, Math.min(0.35 + 0.1 * half, 3));
    }

    /** How far a point of land reaches into the water here, beyond its smooth edge. */
    static double point(double rag, double d, double half) {
        return rag >= 0 || half < 0.72 ? 0 : -rag(rag, half) * ragSize(half) * MathUtil.smoothstep(half + 9, half + 3, d);
    }

    /**
     * Half width of the water for a column d blocks from its middle. Its edge has small bites and
     * points, on either side its own. (A brook is never pinched: its water would break up.)
     */
    static double ragged(double rag, double d, double half) {
        if (rag == 0 || half < 0.72 || d > half + 9) return half;
        return Math.max(Math.min(half, 1.4), half + rag(rag, half) * ragSize(half) * MathUtil.smoothstep(half + 9, half + 3, d));
    }

    /** Little bays in the banks of a brook, a block deep and a few long, on either side its own. (Between two even lines it was a canal.) */
    double brookBay(double x, double z, double d, double half) {
        if (half < 0.72 || half > 3.4 || d > half + 5) return 0;
        double n = bedNoise.sample(x / 8.5 + 33.7, z / 8.5 + 71.9);
        // (None on the first trickle of a brook: it began as a square puddle.)
        return n < 0.12 ? 0 : Math.min(1.1, 3 * (n - 0.12)) * MathUtil.smoothstep(0.85, 1.25, half) * MathUtil.smoothstep(3.4, 2.6, half) * MathUtil.smoothstep(half + 5, half + 2, d);
    }

    /** That width factor d blocks from the middle of water with this half width: only by its shore. */
    static double poolAt(double pool, double d, double half) {
        return pool == 1 || half <= 2 ? 1 : MathUtil.lerp(MathUtil.smoothstep(1.35 * half, 1.35 * half + 5, d), pool, 1);
    }

    /**
     * Height of a river's bank at a column beside it: a mean of the points of the river about as
     * near as the nearest one. (Of the nearest alone, the bank would jump inside a bend where a
     * steep stream passes twice at different heights.)
     */
    static double bankNear(RiverPiece p, double x, double z, double nearD) {
        double sum = 0, all = 0, soft = 0.3 + 0.16 * nearD;
        for (int k = 0; k < p.segs; k++) {
            double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
            double len2 = vx * vx + vz * vz;
            double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
            double t = MathUtil.clamp(tRaw, 0, 1);
            double qx = ax + t * vx - x, qz = az + t * vz - z;
            double past = (Math.sqrt(qx * qx + qz * qz) - nearD) / soft;
            if (past >= 4) continue;
            double w = Math.max(0, 1 - past / 4);
            w *= w * w * w;
            boolean capped = (k == 0 && tRaw < 0) || (k == p.segs - 1 && tRaw > 1);
            sum += w * p.bank((k + (capped ? tRaw : t)) / p.segs);
            all += w;
        }
        return sum / all;
    }

    /**
     * How many blocks further up or down the river its plain takes its level from: where the river comes down by a
     * block, the plain does so along a winding line and not straight across the valley.
     */
    double astray(double x, double z, double away, Water out) {
        if (away <= 5) return 0;
        if (Double.isNaN(out.stray)) out.stray = 18 * bedNoise.sample(x / 90 + 7.7, z / 90 - 21.9) + 3 * bedNoise.sample(x / 24 - 4.1, z / 24 + 9.6);
        return Math.min(1, (away - 5) / 25) * out.stray;
    }

    /** v, or cap when it is higher; free (0..1) lets that share of what is over the cap through. */
    static double atMost(double v, double cap, double free) {
        return v <= cap ? v : cap + (v - cap) * free;
    }

    /** Works out how a steep brook comes down to its lake, point by point along it: see {@link RiverPiece#lakeCap}. */
    void downToLake(RiverPiece p, TerrainEngine.Column c) {
        double[] cap = new double[p.segs + 1], free = new double[p.segs + 1];
        Water w = new Water();
        double len = 0;
        for (int k = 0; k <= p.segs; k++) {
            double x = p.x[k], z = p.z[k];
            if (k > 0) len += Math.hypot(x - p.x[k - 1], z - p.z[k - 1]);
            cap[k] = 1e9;
            Lake wet = lakeAround(x, z, hub.falls.groundAt(x, z, c), 0, Math.floorDiv((int) Math.floor(x), G) - 1, Math.floorDiv((int) Math.floor(z), G) - 1, List.of(), NO_NEAR, w);
            if (wet == null || p.lakeAt != Math.floor(wet.water)) continue;
            double off = Math.max(0, w.wetDist - LAKE_REACH);
            cap[k] = p.lakeAt + overLake(off);
            free[k] = freeOfLake(off, w.lakeOff);
        }
        // (No limit yet where the lake is far: from there on it begins at the level the river has.)
        for (int k = p.segs - 1; k >= 0; k--) if (cap[k] == 1e9) {
            cap[k] = cap[k + 1];
            free[k] = 1;
        }
        if (cap[p.segs] == 1e9) return;
        // (A brook a few blocks over the lake that comes by its shore stays down from there on: it climbed again behind it.)
        if (p.surface(p.spring ? 0.5 : 0, 0, true) <= p.lakeAt + 6) for (int k = 1; k <= p.segs; k++) {
            cap[k] = Math.min(cap[k], cap[k - 1]);
            free[k] = Math.min(free[k], free[k - 1]);
        }
        // (And never lower than further down.)
        for (int k = p.segs - 1; k >= 0; k--) {
            cap[k] = Math.max(cap[k], cap[k + 1]);
            free[k] = Math.max(free[k], free[k + 1]);
        }
        p.length = len;
        p.lakeCap = cap;
        p.lakeFree = free;
    }

    private static final double[] NO_NEAR = {};

    /** The level a river {@code off} blocks from the shore of the lake it runs into has at most, over the lake. */
    static double overLake(double off) {
        return 0.12 * off + 0.02 * off * off - 0.01;
    }

    /** How much of what is over that level stays. (Less of a limit towards the end of the lake's surroundings: a brook may come from high above.) */
    static double freeOfLake(double off, double lakeOff) {
        return Math.max(lakeOff, MathUtil.smoothstep(0.25, 1, off / LAKE_BANK));
    }

    /**
     * On its steep way down to a lake the water stands in pools with small falls between them, higher ones where it is
     * steeper: the level over the lake of the pool for a slope that is {@code over} the lake here, or {@code over} itself
     * close above the lake, where the river glides down to it. Into {@code out} goes how high over the lake that pool's edge
     * lies on the slope, and the next one's.
     */
    static double ledge(double over, Water out) {
        if (!(over >= 2)) return over;
        double edge = 2;
        for (int j = 1; ; j++) {
            double next = edge + Math.min(4, 1.6 + 0.4 * j);
            if (over < next) {
                out.poolFrom = edge;
                out.poolTo = next;
                return Math.floor(edge) + 0.02;
            }
            edge = next;
        }
    }

    /** Whether a lake or sediment may reach a column of the block box. */
    boolean filled(int x0, int z0, int x1, int z1) {
        for (int i = Math.floorDiv(x0, G) - 1; i <= Math.floorDiv(x1, G) + 2; i++) {
            for (int j = Math.floorDiv(z0, G) - 1; j <= Math.floorDiv(z1, G) + 2; j++) {
                long n = id(i, j);
                if (!hub.drainage.ocean(n) && (hub.drainage.wetLakeAt(n) != null || hub.drainage.sediment(n) != Double.NEGATIVE_INFINITY)) return true;
            }
        }
        return false;
    }

    /**
     * How much the coast here is one of the real sea, 0..1. The sea of the plates alone does not tell: a hollow in the land may lie as low,
     * and is filled with sediment or a lake.
     */
    double seaside(double x, double z) {
        double px = x / G, pz = z / G;
        int i = (int) Math.floor(px), j = (int) Math.floor(pz);
        double u = px - i, w = pz - j;
        u = u * u * (3 - 2 * u);
        w = w * w * (3 - 2 * w);
        return MathUtil.lerp(u, MathUtil.lerp(w, seaside(i, j), seaside(i, j + 1)), MathUtil.lerp(w, seaside(i + 1, j), seaside(i + 1, j + 1)));
    }

    private double seaside(int i, int j) {
        long n = id(i, j);
        Float known = seaside.get(Hash.mix(n));
        if (known != null) return known;
        double sea = 0, hollow = 0;
        for (int a = -5; a <= 5; a++) {
            for (int b = -5; b <= 5; b++) {
                double d = Math.hypot(a, b);
                if (d > 5) continue;
                long m = id(i + a, j + b);
                if (hub.drainage.ocean(m)) sea = Math.max(sea, MathUtil.smoothstep(5, 3, d));
                else if (hub.nodes.h(m) < EngineSettings.SEA_LEVEL - 1 || hub.drainage.sediment(m) != Double.NEGATIVE_INFINITY) hollow = Math.max(hollow, MathUtil.smoothstep(4.5, 1.5, d));
            }
        }
        float s = (float) (sea * (1 - hollow));
        if (seaside.size() > 65536) seaside.clear();
        seaside.put(Hash.mix(n), s);
        return s;
    }

    private final java.util.concurrent.ConcurrentHashMap<Long, Float> seaside = new java.util.concurrent.ConcurrentHashMap<>();

    void forget() {
        seaside.clear();
    }

    /** Hills keep this far from lakes at most. */
    private static final double LAKE_ROOM = 300;

    /** Lake nodes that may keep hills away from columns of the block box: x, z of each. */
    double[] lakesNear(int x0, int z0, int x1, int z1) {
        double r = LAKE_ROOM;
        int i0 = (int) Math.floor((x0 - r) / G) - 1, i1 = (int) Math.floor((x1 + r) / G) + 1;
        int j0 = (int) Math.floor((z0 - r) / G) - 1, j1 = (int) Math.floor((z1 + r) / G) + 1;
        double[] out = NO_NODES;
        int n = 0;
        for (int i = i0; i <= i1; i++) {
            for (int j = j0; j <= j1; j++) {
                long m = id(i, j);
                if (hub.drainage.wetLakeAt(m) == null) continue;
                double x = hub.nodes.nodeX(m), z = hub.nodes.nodeZ(m);
                if (x < x0 - r || x > x1 + r || z < z0 - r || z > z1 + r) continue;
                if (n + 2 > out.length) out = Arrays.copyOf(out, Math.max(16, out.length * 2));
                out[n++] = x;
                out[n++] = z;
            }
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    private static final double[] NO_NODES = new double[0];

    /** How much wetter the country is by lakes: 0 a few hundred blocks away, about 0.1 by a small one, 0.2 on the shore of a big one. */
    static double lakeAir(double x, double z, double[] lakes) {
        double sum = 0;
        for (int k = 0; k < lakes.length; k += 2) {
            double dx = lakes[k] - x, dz = lakes[k + 1] - z;
            double near = 1 - (dx * dx + dz * dz) / (LAKE_ROOM * LAKE_ROOM);
            if (near > 0) sum += near * near;
        }
        return 0.3 * sum / (sum + 1.6);
    }

    /** How far the air of a lake is felt down the wind and up the wind, in blocks, and the size of a tile of {@link #lakeWind}. */
    private static final double PLUME = 900, UPWIND = 300;
    private static final int AIR = 128, AIRS = 8, AIR_SLOTS = 32;

    private record Airs(int ti, int tj, float[] wet) {}

    final AtomicReferenceArray<Airs> airs = new AtomicReferenceArray<>(AIR_SLOTS * AIR_SLOTS);

    /** How much wetter the wind that has blown over lakes makes the country behind them, 0..0.2: a long tongue down the wind. */
    double lakeWind(double x, double z) {
        double gx = x / AIR, gz = z / AIR;
        int i = (int) Math.floor(gx), j = (int) Math.floor(gz), ti = Math.floorDiv(i, AIRS), tj = Math.floorDiv(j, AIRS);
        int slot = (ti & AIR_SLOTS - 1) * AIR_SLOTS + (tj & AIR_SLOTS - 1);
        Airs t = airs.get(slot);
        if (t == null || t.ti != ti || t.tj != tj) airs.set(slot, t = blow(ti, tj));
        int k = (i - ti * AIRS) * (AIRS + 1) + j - tj * AIRS;
        return MathUtil.lerp(gx - i, MathUtil.lerp(gz - j, t.wet[k], t.wet[k + 1]), MathUtil.lerp(gz - j, t.wet[k + AIRS + 1], t.wet[k + AIRS + 2]));
    }

    private Airs blow(int ti, int tj) {
        float[] wet = new float[(AIRS + 1) * (AIRS + 1)];
        double size = AIRS * AIR, x0 = ti * size, z0 = tj * size;
        // (Every second node is enough to tell a big lake from a small one.)
        double[] lakes = NO_NODES;
        int n = 0;
        for (int i = 2 * (int) Math.floor((x0 - PLUME) / (2 * G)); i * (double) G < x0 + size + PLUME; i += 2) {
            for (int j = 2 * (int) Math.floor((z0 - PLUME) / (2 * G)); j * (double) G < z0 + size + PLUME; j += 2) {
                long m = id(i, j);
                if (hub.drainage.ocean(m) || hub.drainage.wetLakeAt(m) == null) continue;
                if (n + 2 > lakes.length) lakes = Arrays.copyOf(lakes, Math.max(16, lakes.length * 2));
                lakes[n++] = hub.nodes.nodeX(m);
                lakes[n++] = hub.nodes.nodeZ(m);
            }
        }
        for (int q = 0; n > 0 && q < wet.length; q++) {
            double x = x0 + q / (AIRS + 1) * AIR, z = z0 + q % (AIRS + 1) * AIR, wind = engine.climate().wind(x, z), wx = StrictMath.cos(wind), wz = StrictMath.sin(wind), plume = PLUME * MathUtil.clamp(engine.climate().windForce(x, z), 0.5, 1), sum = 0;
            for (int k = 0; k < n; k += 2) {
                double dx = x - lakes[k], dz = z - lakes[k + 1], along = dx * wx + dz * wz, across = dx * wz - dz * wx;
                double far = along / (along > 0 ? plume : UPWIND), side = across / (280 + 0.25 * Math.max(0, along));
                sum += Math.max(0, 1 - far * far - side * side);
            }
            wet[q] = (float) (0.22 * sum / (sum + 1.2));
        }
        return new Airs(ti, tj, wet);
    }

    /**
     * How moist rivers keep the ground at a column of that height. Water stands in the ground of a valley at the
     * level of its river: the lower the land over it, and the nearer, the more of it reaches the roots. A big
     * river waters a broad strip even in the desert, a brook a narrow one. Sand and gravel let it through, loam does
     * not: so the woods along a river stand in groves, here broad, there none at all. (By the distance alone they
     * were a ribbon of one width.)
     */
    static void moisten(double x, double z, Water w, double ground) {
        double moist = 0, floor = 0, roots = 0, loam = Double.NaN;
        for (int k = 0; k < w.near; k++) {
            double over = ground - w.nearRiver[5 * k + 4], low = 1 - MathUtil.smoothstep(1.5, 8, over), deep = 1 - MathUtil.smoothstep(2, 17, over);
            if (deep <= 0) continue;
            // (With small tongues: the border of sand and grass was a smooth line.)
            if (Double.isNaN(loam)) loam = MathUtil.clamp(2.9 * Surface.islands(0x960FEL, x, z, 85) - 0.7 + 0.5 * (Surface.blob(0x9610EL, (0.8 * x + 0.6 * z) / 12, (0.8 * z - 0.6 * x) / 12) - 0.5)
                    + 0.3 * (Surface.blob(0x9611EL, (0.36 * x - 0.93 * z) / 5, (0.93 * x + 0.36 * z) / 5) - 0.5), 0.05, 1.5);
            // (The edge of a valley's floor is not drawn with a ruler, either.)
            double half = w.nearRiver[5 * k + 1], inside = 1 - MathUtil.smoothstep(-8, 8, w.nearRiver[5 * k + 3] + 24 * (0.75 - loam)), wide = (8 + 5.6 * Math.min(half, 30)) * loam;
            double close = Math.max(inside, 1 - MathUtil.smoothstep(0.4 * wide, wide, w.nearRiver[5 * k]));
            moist = Math.max(moist, low * close * MathUtil.lerp(MathUtil.smoothstep(1.5, 12, half), 0.11, 0.3) * MathUtil.smoothstep(0.1, 0.75, loam));
            floor = Math.max(floor, low * inside);
            // (Further out they thin away slowly: a belt of semi-desert lies between them and the sand.)
            double fade = Math.max(inside, 1 - MathUtil.smoothstep(0.2 * wide, Math.max(0.2 * wide + 4, Math.min(2.1 * wide, w.nearRiver[5 * k + 2] - half - 5)), w.nearRiver[5 * k]));
            roots = Math.max(roots, deep * fade * MathUtil.lerp(MathUtil.smoothstep(1, 2.5, half), 0.6, 1) * MathUtil.smoothstep(0.1, 0.6, loam));
        }
        w.moist = moist;
        w.roots = roots;
        w.floor = floor;
    }

    /**
     * How much of its hills a column keeps, 0..1: none by rivers and lakes, so they lie in open
     * valleys, and all of them a little further out. The higher the hills, the wider the valley,
     * which keeps its sides walkable. Between two rivers what is left is a rounded ridge: by the nearer
     * one alone it had an edge as straight as a knife's.
     */
    double hillRoom(double x, double z, double size, Water w, double[] lakes) {
        return hillRoom(x, z, size, size, w, lakes);
    }

    /** {@code floor}: how high the hills count for the way they keep from the floor of a broad valley. (It is not known everywhere: what reached as far as a gentle mountain's stood in steps.) */
    double hillRoom(double x, double z, double size, double floor, Water w, double[] lakes) {
        double wide = MathUtil.clamp(50 + 2.3 * size, 60, 320), flat = 0.8 * MathUtil.clamp(50 + 2.3 * floor, 60, 320);
        double taken = 0;
        for (int k = 0; k < w.near; k++) {
            double d = w.nearRiver[5 * k], half = w.nearRiver[5 * k + 1], beyond = w.nearRiver[5 * k + 3];
            // The floodplain grows with the river; a brook runs in a narrow valley between the
            // hills. (Everything ends before the piece's reach.)
            double brook = 1 - MathUtil.smoothstep(0.85, 1.9, half);
            double from = MathUtil.lerp(brook, 13, 4) + 1.5 * Math.min(half, 40);
            double reach = w.nearRiver[5 * k + 2] - half - 5, to = Math.min(from + wide * (1 - 0.45 * brook), reach);
            double room = MathUtil.smoothstep(from, to, d);
            // (Nor do they stand on the floor of its broad valley or on the terraces.)
            if (beyond < flat) room = Math.min(room, MathUtil.lerp(MathUtil.smoothstep(reach - 110, reach, d), MathUtil.smoothstep(0, flat, beyond), 1));
            if (room <= 0) return 0;
            taken += taken(room);
        }
        double from = LAKE_REACH + 12, room = 1;
        double to = Math.min(LAKE_ROOM, from + wide);
        for (int k = 0; k < lakes.length; k += 2) {
            double dx = lakes[k] - x, dz = lakes[k + 1] - z;
            double d2 = dx * dx + dz * dz;
            if (d2 < to * to) room = Math.min(room, MathUtil.smoothstep(from, to, Math.sqrt(d2)));
        }
        if (room <= 0) return 0;
        taken += taken(room);
        return taken == 0 ? 1 : 1 / Math.sqrt(Math.sqrt(1 + taken));
    }

    /**
     * What stands of hills {@code tall} blocks high, where {@code room} is left for them. By a tunnel under a gentle mountain they go up
     * evenly from the open rivers around: between two of them a thin tooth was left.
     */
    double stands(double x, double z, double tall, double room, double size, Water w, double[] lakes) {
        if (w.close <= 0 || tall <= 1) return tall * room;
        double sum = 1;
        for (int k = 0; k < w.near; k++) {
            double d = Math.max(0, w.nearRiver[5 * k] - 6), reach = w.nearRiver[5 * k + 2];
            double q = tall * (1 - MathUtil.smoothstep(0.6 * reach, 0.95 * reach, d)) / (0.5 + 1.38 * d);
            sum += q * q * q * q;
        }
        int rivers = w.near;
        w.near = 0;
        double even = tall / Math.sqrt(Math.sqrt(sum)) * hillRoom(x, z, size, w, lakes);
        w.near = rivers;
        return MathUtil.lerp(w.close, tall * room, even);
    }

    private static double taken(double room) {
        double q = 1 / (room * room);
        return q * q - 1;
    }

    /**
     * The shore of a lake at (x, z): bays, a beach, rocks, and what the ground there is made of
     * (shore, salt and damp of {@code out}; smooth is the ground without the rocks). Returns the ground.
     * (Not part of {@link Hydrology#apply}: no method may pass 8000 bytes of bytecode, for Java never
     * compiles a longer method, and everything would be many times slower. MethodSizeTest checks it.)
     */
    private double lakeShore(double x, double z, int ci, int cj, Lake wet, double wetDist, double level, double rim,
                             double byShore, double rough, double base, Water out) {
        double up = base - (level - 1);
        double bays = 5 * courseNoise.sample(x / 83 + 3.9, z / 83 + 71.2) + 1.7 * courseNoise.sample(x / 31 - 52.6, z / 31 - 4.4);
        // On nearly level ground every bump of a block would be an island and every dip a
        // puddle, hundreds of blocks wide. There the lie of the land as the nodes know it
        // draws one clean line, and the bays move that line instead of the ground.
        shoreLine(x, z, ci, cj, level - 1, out.line);
        // (Only by the water's edge: a slope high above the lake is left as it is.)
        double level0 = (1 - MathUtil.smoothstep(0.05, 0.13, out.line[1])) * (1 - MathUtil.smoothstep(4, 9, Math.abs(out.line[0])));
        double even = byShore * level0 * (1 - MathUtil.smoothstep(5, 11, Math.abs(up - out.line[0])));
        double toLand = out.line[0] / Math.max(out.line[1], 0.012) + 2.6 * bays; // blocks, negative on the water
        if (even > 0) {
            double line = drowned(wet) ? hummocks(wet, x, z, out.line[0], toLand)
                    : toLand < 0 ? Math.min(out.line[0], Math.max(-3.5, 0.11 * toLand)) : Math.max(out.line[0], Math.min(1.7, 0.1 + 0.05 * toLand));
            up = MathUtil.lerp(even, up, line);
        }
        up += byShore * (1 - even) * bays * (0.2 + 0.8 * rough) * (1 - MathUtil.smoothstep(3, 13, Math.abs(up)));
        out.lakeside = 0.6 * Math.max(0, up) / Math.max(out.line[1], 0.05);
        double beach = up >= 0 ? -0.55 * Math.min(up, 3) * (1 - MathUtil.smoothstep(6, 28, up))
                : 0.5 * Math.min(-up, 4) * (1 - MathUtil.smoothstep(4, 14, -up));
        // (Rocks lie in groups, here and there.)
        double group = rough <= 0 ? 0 : rough * MathUtil.smoothstep(0.12, 0.4, courseNoise.sample(x / 74 - 88.3, z / 74 + 27.5));
        double rocks = group <= 0 ? 0 : Math.min(2.4, Math.max(0, bedNoise.sample(x / 9 + 12.7, z / 9 - 66.1) - 0.4) * 8) * group
                * (1 - MathUtil.smoothstep(1, 7, Math.abs(up)))
                * (1 - level0 * MathUtil.smoothstep(5, 15, Math.abs(toLand))); // (a strip, however flat the ground)
        up += byShore * beach;
        out.smooth = Math.max(rim, level - 1 + up);
        up += byShore * rocks;
        base = Math.max(rim, level - 1 + up);
        out.shore = rough > 0.35 && wetDist < LAKE_REACH + 12 && up >= 0 && base < level + 1.9
                && toLand < MathUtil.lerp(level0, 40, 12) + 9 * courseNoise.sample(x / 41 + 11.2, z / 41 - 27.6);
        // Where the lake stood in wetter years it left a narrow band of salt and clay.
        out.salt = wet.outlet == NONE && wet.area < FLOOD_CAP / 2 && up >= 0 && base < level + 1.7
                && toLand < 14 + 16 * courseNoise.sample(x / 58 + 23.1, z / 58 + 90.7);
        out.damp = !out.shore && !out.salt && up >= 0 && base < level + 1.9 && toLand < 7 + 8 * courseNoise.sample(x / 23 - 40.3, z / 23 + 66.8);
        return base;
    }

    /** Some lakes in cool country are meltwater that drowned a land of low hills: islands, creeks and ponds. */
    private boolean drowned(Lake l) {
        return hub.nodes.wise(l.pit).heat[idx(l.pit)] < 9 && Hash.unit(Hash.mix(l.pit ^ seed ^ 0xD40B1L)) < 0.4;
    }

    /**
     * The flat edge of such a lake: height over the water of a ground that lies at {@code line}
     * and {@code toLand} blocks from the shore. The hills are all drawn out one way, as ice leaves
     * them, large and small together; on a large lake they are larger. (Nothing smaller than about
     * 15 blocks, or the islands would be crumbs again.)
     */
    private double hummocks(Lake l, double x, double z, double line, double toLand) {
        double way = Math.PI * Hash.unit(Hash.mix(l.pit ^ seed ^ 0x1CEL)), cos = StrictMath.cos(way), sin = StrictMath.sin(way);
        double size = MathUtil.clamp(StrictMath.pow(l.area / 12.0, 0.22), 1, 2.6);
        double along = (x * cos + z * sin) / (1.9 * size), across = (z * cos - x * sin) / (0.85 * size);
        double hill = 5.6 * courseNoise.sample(along / 78 - 7.9, across / 78 + 55.1) + 3 * courseNoise.sample(along / 34 + 81.4, across / 34 - 33.3);
        // Far out only the tops look out of the water, and well inland only the deepest hollows hold any.
        return toLand < 0 ? Math.min(line, Math.max(-2.6, 0.02 * toLand)) + hill : Math.max(line, Math.min(3, 0.03 * toLand)) + hill;
    }

    /** Whether the soil at (x, z), at height ground, is kept damp by a stream or river beside it. */
    boolean soaked(double x, double z, double ground, List<RiverPiece> pieces, double[] near, int count) {
        for (int i = 0; i < count; i++) {
            RiverPiece p = pieces.get(i);
            if (p.seep != null) {
                // The wet patch around a spring, before there is any open water.
                double away = Courses.half(x, z, p.x[p.segs / 2], p.z[p.segs / 2]);
                if (away < 11 && ground < p.pb.top + 2.5 && away < 5 + 7 * bedNoise.sample(x / 11 - 8.3, z / 11 + 71.9)) return true;
            }
            double half = near[i * 3 + 2], gap = near[i * 3] - half;
            if (gap > 8 || half < 0.72 || pieces.get(i).dry || ground >= Math.floor(near[i * 3 + 1] + 1e-4) + 2) continue;
            // (Widest where the brook begins: it comes out of wet ground, not out of a slot in dry sand.)
            if (gap < 1.6 + Math.min(3, 0.2 * half) + 3.4 * (1 - MathUtil.smoothstep(1.3, 2.1, half)) + 2.6 * bedNoise.sample(x / 13 + 51.1, z / 13 - 20.4)) return true;
        }
        return false;
    }

    /**
     * The land around (x, z) as the nodes know it, without anything smaller: into out[0] its height
     * over {@code level}, into out[1] how steeply it rises (blocks per block). (ci, cj) is the
     * corner of the 4x4 window of nodes.
     */
    private void shoreLine(double x, double z, int ci, int cj, double level, double[] out) {
        double r2 = FILL_WIDE * FILL_WIDE, sw = 0, sh = 0, wx = 0, wz = 0, hx = 0, hz = 0;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                long m = id(ci + a, cj + b);
                double dx = x - hub.nodes.nodeX(m), dz = z - hub.nodes.nodeZ(m), q = 1 - (dx * dx + dz * dz) / r2;
                if (q <= 0) continue;
                double w = q * q, up = MathUtil.clamp(Math.max(hub.nodes.h(m), hub.drainage.sediment(m)) - level, -30, 30);
                double gx = -4 * q * dx / r2, gz = -4 * q * dz / r2; // the weight's own slope
                sw += w;
                sh += w * up;
                wx += gx;
                wz += gz;
                hx += gx * up;
                hz += gz * up;
            }
        }
        if (sw < 1e-6) {
            out[0] = 0;
            out[1] = 1;
            return;
        }
        double s = sh / sw;
        out[0] = s;
        out[1] = Math.hypot(hx - s * wx, hz - s * wz) / sw;
    }

    /** Second step: the lake at the column, or by it, and its shore. Null if there is none. */
    Lake lakeAround(double x, double z, double h, double detail, int ci, int cj, List<RiverPiece> pieces, double[] near, Water out) {
        out.lakeside = 99;
        double ground = h, surface = Double.NaN;
        boolean lake = false;
        // Lakes: the distance to the nearest wet node shapes a tent-like rim (the bed rises to the
        // level at the edge of the nodes' reach, then a bank slopes down to the land).
        Lake wet = null;
        double shoreRim = Double.NEGATIVE_INFINITY;
        boolean stony = false, salt = false, soaked = false;
        double outDist = 1e9; // to the nearest river
        // How far rivers here are left alone by the lake they run to (see lakeCap); how far this is the country of one lake only.
        double lakeOff = 0, alone = 1;
        double wetDist = LAKE_REACH + LAKE_BANK, lowDist = Double.MAX_VALUE;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                long m = id(ci + a, cj + b);
                Lake l = hub.drainage.wetLakeAt(m);
                if (l == null) continue;
                double dx = hub.nodes.nodeX(m) - x, dz = hub.nodes.nodeZ(m) - z;
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d < wetDist) {
                    wet = l;
                    wetDist = d;
                }
            }
        }
        if (wet != null) {
            // Halfway to a lake at another level neither of the two pulls a river down to it, or
            // the valley would have a straight step there. And the river comes down to the shore,
            // not to a place in the hills behind it.
            double other = 1e9;
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    Lake l = hub.drainage.wetLakeAt(m);
                    if (l != null && Math.floor(l.water) != Math.floor(wet.water)) other = Math.min(other, Courses.half(hub.nodes.nodeX(m), hub.nodes.nodeZ(m), x, z));
                }
            }
            alone = 1 - (1 - MathUtil.smoothstep(4, 44, other - wetDist)) * (1 - MathUtil.smoothstep(170, 205, other));
            lakeOff = Math.max(1 - alone, MathUtil.smoothstep(6, 40, h - detail - wet.water));
            // Land lower than the lake close by (the valley its river leaves through): the shore
            // lies halfway to it, or the lake would hang over the valley like a shelf.
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    // (A river that leaves the lake counts with its water, below the land there.)
                    if (hub.drainage.wetLakeAt(m) != null || hub.drainage.ocean(m) && hub.drainage.ground(m) >= wet.water - 2
                            || !hub.drainage.ocean(m) && Math.min(hub.drainage.ground(m), hub.streams.stream(m) == WATER ? hub.levels.surf(m) : hub.drainage.ground(m)) >= wet.water - 2) continue;
                    double dx = hub.nodes.nodeX(m) - x, dz = hub.nodes.nodeZ(m) - z;
                    lowDist = Math.min(lowDist, Math.sqrt(dx * dx + dz * dz));
                }
            }
            // (Far nodes have no effect, so nothing jumps when the window moves on.)
            if (lowDist < 127) {
                // (Behind the shore the land goes down gently, like an old moraine.)
                double off = lowDist - wetDist + 15 * courseNoise.sample(x / 46 + 5.7, z / 46 - 33.2) + 6 * courseNoise.sample(x / 17 - 9.4, z / 17 + 2.9);
                double shore = LAKE_REACH - (off > 0 ? 0.8 : 0.4) * off;
                if (shore > wetDist) wetDist += (shore - wetDist) * (1 - MathUtil.smoothstep(98, 127, lowDist));
            }
            // The same beside a river that runs lower than the lake, for instance in the gap it cut
            // through the rim: a rim stays between them. (By degrees, as the river comes down.)
            // (Every segment counts, not only the nearest point of a river: that one can jump.)
            for (int i = 0; i < pieces.size(); i++) {
                RiverPiece p = pieces.get(i);
                outDist = Math.min(outDist, near[i * 3] - near[i * 3 + 2]);
                if (p.bankLow >= wet.water - 1 || near[i * 3] - near[i * 3 + 2] > 0.5 * LAKE_BANK + LAKE_REACH) continue;
                for (int k = 0; k < p.segs; k++) {
                    double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                    double len2 = vx * vx + vz * vz;
                    double t = len2 == 0 ? 0 : MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / len2, 0, 1);
                    double lower = MathUtil.clamp((wet.water - MathUtil.lerp(t, p.bankAt[k], p.bankAt[k + 1]) - 1) / 4, 0, 1);
                    if (lower <= 0) continue;
                    double d = Math.hypot(ax + t * vx - x, az + t * vz - z) - 0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                    // (Gently: the outlet of a lake is a wide low gap, not a slot between walls.)
                    wetDist = Math.max(wetDist, LAKE_REACH + LAKE_BANK - 1.1 * d - 60 * (1 - lower));
                }
            }
            if (wetDist >= LAKE_REACH + LAKE_BANK) wet = null;
        }
        if (wet != null) {
            double level = Math.floor(wet.water), rough = wet.rough;
            // The land itself holds the lake (see spill). Only in the few places where the ground
            // behind the shore is lower after all there is a low uneven bank, gentle behind.
            double beyond = Math.max(0, wetDist - LAKE_REACH), past = Math.max(0, beyond - 7);
            double ridge = beyond <= 0 ? 0 : MathUtil.clamp(1.2 + 1.1 * courseNoise.sample(x / 67 + 61.3, z / 67 - 17.7)
                    + 0.5 * courseNoise.sample(x / 29 - 40.2, z / 29 + 8.4), 0.6, 2.2) * MathUtil.smoothstep(0, 10, beyond) * MathUtil.smoothstep(2, 22, outDist);
            double rim = wetDist < LAKE_REACH ? level - 0.5 * (LAKE_REACH - wetDist)
                    : level + ridge - 0.3 * past - 0.01 * past * past - 0.6 * MathUtil.sq(Math.max(0, beyond - 28));
            double base = Math.max(ground - detail, rim);
            // The line of the shore. Headlands and bays; a narrow beach just above the water and a
            // shallow shelf just under it, then the slope goes on; rocks standing at the edge.
            // (Nor does it flatten the higher land halfway to the other one: that ended in a ledge as straight as a ruler.)
            double byShore = (1 - MathUtil.smoothstep(LAKE_REACH, LAKE_REACH + 22, wetDist)) * MathUtil.lerp(MathUtil.smoothstep(1, 4, base - level), 1, alone);
            double smooth = base; // without the rocks
            if (byShore > 0 && base - (level - 1) > -16 && base - (level - 1) < 30) {
                base = lakeShore(x, z, ci, cj, wet, wetDist, level, rim, byShore, rough, base, out);
                smooth = out.smooth;
                stony = out.shore;
                salt = out.salt;
                soaked = out.damp;
            }
            if (wetDist < LAKE_REACH && base < level - 1) {
                // Lake bed: bumps fade out towards the shore, at least one block of water.
                double fade = MathUtil.clamp((level - base) / 4, 0, 1);
                ground = Math.max(rim, Math.min(base + detail * fade, level - 1.01));
                surface = level - 0.01;
                lake = true;
                shoreRim = ground;
            } else {
                // Shore: bumps fade in away from the water line, so it is clean on both sides.
                double fade = Math.max(MathUtil.smoothstep(0, 7, smooth - level),
                        MathUtil.smoothstep(LAKE_REACH + LAKE_BANK - 16, LAKE_REACH + LAKE_BANK, wetDist));
                ground = Math.max(rim, base + detail * fade);
                // (The river may cut through the ridge, down to the lake's level.)
                shoreRim = wetDist < LAKE_REACH ? Math.max(rim, Math.min(ground, level)) : rim - ridge;
            }
        }
        out.ground = ground;
        out.surface = surface;
        out.lake = lake;
        out.wetDist = wetDist;
        out.lakeOff = lakeOff;
        out.shoreRim = shoreRim;
        out.stony = stony;
        out.crust = salt;
        out.soaked = soaked;
        return wet;
    }

    /** Third step: hollows that sediment has filled up. */
    void basinFloor(double x, double z, double h, double detail, int ci, int cj, Lake wet, List<RiverPiece> pieces, double[] near, Water out) {
        double ground = out.ground;
        boolean lake = out.lake, salt = out.crust;
        // The land that counts for how far from the sea a column is: a basin filled up with sediment
        // is land, however far below sea level its rock lies.
        double hEff = h;
        // Sediment-filled basins: a smooth blend of the filled nodes around, weighted by
        // distance. Towards the basin edge the floor sinks under the slopes instead of ending.
        double top = 0;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) top = Math.max(top, hub.drainage.sediment(id(ci + a, cj + b)));
        }
        // (The shelf of a lake in such a basin is that sediment too, and so is the shore of any lake:
        // cut down to the low land by the sea, it would leave the water standing as a wall.)
        // (Under the water as well: without it the shelf around an island broke off into the old sea floor.)
        if (wet != null) hEff = Math.max(h, ground);
        if (!lake) {
            double wAll = 0, wSed = 0, sum = 0, vAll = 0, vSed = 0, vSum = 0, vPan = 0, wHigh = 0;
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    double dx = hub.nodes.nodeX(m) - x, dz = hub.nodes.nodeZ(m) - z;
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d >= FILL_WIDE) continue;
                    double w = d >= FILL_REACH ? 0 : MathUtil.smoothstep(FILL_REACH, G * 0.5, d);
                    double v = MathUtil.sq(1 - d / FILL_WIDE);
                    wAll += w;
                    vAll += v;
                    double sed = hub.drainage.sediment(m);
                    if (sed == Double.NEGATIVE_INFINITY) {
                        // (Between high slopes the floor goes on to their foot: in a narrow valley it
                        // would sink on both sides of the river and leave it on a dam.)
                        if (top > 0 && !hub.drainage.ocean(m)) wHigh += w * MathUtil.smoothstep(top, top + 12, hub.nodes.h(m));
                        continue;
                    }
                    wSed += w;
                    sum += w * sed;
                    vSed += v;
                    vSum += v * sed;
                    if (hub.drainage.pan(m)) vPan += v;
                }
            }
            // Between nodes that stand far apart there is less than one node's worth of weight. The
            // nodes a little further off make up for it, or the floor would have holes there.
            if (wAll < 1 && vAll > 0) {
                double v = (1 - wAll) / vAll;
                wSed += v * vSed;
                sum += v * vSum;
            }
            if (wSed > 0) {
                double f = Math.min(1, (wSed + 0.6 * wHigh) / Math.max(wAll, 1));
                // (The last term has no lower limit: beside a deep drop the floor must fade out too.)
                double floor = sum / wSed, fill = floor - 50 * (1 - f) * (1 - f) - 12 * (1 - f) - 3 * (1 / f - 1) + 0.35 * detail;
                // The river that filled the basin runs on a broad plain of its own sediment, also where few nodes
                // are filled. (Without it, it ran over the hollows between them on a narrow dam.)
                for (int i = 0; i < pieces.size() && f < 1; i++) {
                    RiverPiece p = pieces.get(i);
                    double gap = near[i * 3] - near[i * 3 + 2];
                    if (p.fill == null || gap > 170) continue;
                    double tg = MathUtil.clamp(out.nearAt[i], 0, 1), part = tg < 0.5 ? MathUtil.lerp(2 * tg, p.fill[0], p.fill[1]) : MathUtil.lerp(2 * tg - 1, p.fill[1], p.fill[2]);
                    double most = Math.min(floor, near[i * 3 + 1] + 2.4) - 24 * (1 - part) + 0.35 * detail;
                    if (most <= fill) continue;
                    double past = Math.max(0, gap - 22 - 9 * bedNoise.sample(x / 60 + 33.8, z / 60 - 14.6));
                    fill = Math.max(fill, most - 0.0009 * past * past);
                }
                if (ground < fill) {
                    ground = fill;
                    // (Only the floor itself, with an uneven edge; the slopes around it stay sand.)
                    if (vPan > 0) salt = vPan / vAll > 0.62 + 0.2 * courseNoise.sample(x / 96 + 7.7, z / 96 - 81.3) + 0.08 * courseNoise.sample(x / 27 - 14.9, z / 27 + 36.2);
                }
                hEff = Math.max(hEff, fill + 0.65 * detail);
            }
        }
        out.ground = ground;
        out.hEff = hEff;
        out.crust = salt;
    }
}
