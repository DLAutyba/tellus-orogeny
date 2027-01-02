package dev.tellus.engine;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caves under the ground: a net of places, some tens of blocks from each other on storeys one above the other, and winding
 * ways between them. Here and there a way ends blind, a place is a room, and deep down it may be a hall. All of it follows
 * from the seed and the number of a square alone, so every chunk cuts its own part and the parts fit.
 *
 * <p>Under seas, lakes and rivers there are few of them, with rock between them and the water. Mouths are planned: on steep
 * slopes, now and then a pit on level ground. Elsewhere a cave keeps some blocks below the grass.
 */
public final class Caves {
    /** What the cells of {@link #cut} hold. */
    public static final byte ROCK = 0, AIR = 1, WATER = 2, LAVA = 3, KEPT = 4, CRYSTAL = 5;
    /** And water that runs down a slope, or lava: these and how high it stands there, in eighths of a block, 1 to 7. */
    public static final byte RUN = 8, HOT_RUN = 16;
    /** What falls under them, so that no bare rock shows where the slope goes down a step. */
    public static final byte FALL = 24, HOT_FALL = 25;

    private static final int SEA = EngineSettings.SEA_LEVEL;
    /** Size of a square with one place on every storey, and how high a storey is. */
    private static final int CELL = 64, STOREY = 22;
    /** One mouth at most in a square of this size. */
    private static final int MOUTHS = 226;
    /** Below this the pools are lava, and halls are large. */
    private static final int DEEP = -65;
    /** So far from its square a plan reaches at most. */
    private static final int REACH = 150;
    /** Numbers of a ball: middle, half width, half height, what it is, level of its pool, what is in the pool, which room it belongs to. */
    private static final int N = 9;
    private static final int WAY = 0, ROOM = 1, MOUTH = 2, GORGE = 3, SHAFT = 4, PILLARS = 5, BELL = 6, GEMS = 7, BRIDGE = 8, STREAM = 9, SINK = 10, LIP = 11;
    /** One great place at most in a square of this size, and it lies inside but for the ways that lead there. */
    private static final int GREAT = 352;
    private static final float DRY = -1e6f;
    private static final int LAND = 16, SIDE = CELL / LAND;

    private final long seed;
    private final TerrainEngine engine;
    private final int bottom;
    private final Noise bend, rough, region;
    private final ConcurrentHashMap<Long, Land> lands = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, float[]> corners = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Plan> plans = new ConcurrentHashMap<>(), mouths = new ConcurrentHashMap<>(), greats = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Great> known = new ConcurrentHashMap<>();

    /** The ground over a square: up to where there may be caves, at points 16 blocks apart, and which of them have water above. */
    private record Land(float[] most, boolean[] wet, float volcano) {}

    /** Balls of the ways and rooms that belong to a square, and the box around them. */
    private record Plan(float[] balls, float x0, float y0, float z0, float x1, float y1, float z1) {}

    private static final Plan EMPTY = new Plan(new float[0], 1, 1, 1, 0, 0, 0);

    Caves(long seed, TerrainEngine engine, int bottom) {
        this.seed = seed;
        this.engine = engine;
        this.bottom = bottom;
        bend = new Noise(Hash.derive(seed, 1));
        rough = new Noise(Hash.derive(seed, 2));
        region = new Noise(Hash.derive(seed, 3));
    }

    void release() {
        lands.clear();
        corners.clear();
        plans.clear();
        mouths.clear();
        greats.clear();
        known.clear();
    }

    private static long key(int i, int j) {
        return Hash.key(i, j);
    }

    // ---- the ground above

    /** At the corner of a chunk: warmth of the land in degrees, how near a volcano is, 0..1, how green it is, its biome ({@link Biomes}), how near open water is, 0..1, and how near a salt lake or a salt pan, 0..1. */
    public float[] corner(int i, int j, TerrainEngine.Column c) {
        float[] f = corners.get(key(i, j));
        if (f != null) return f;
        engine.sample(i * 16, j * 16, c);
        double volcano = engine.volcanoAt(c);
        int biome = engine.biome(i * 16, j * 16, c);
        float warmth = (float) engine.temperatureAt(c), green = (float) c.green, wet = c.waterTop > c.height ? 1 : (float) MathUtil.smoothstep(70, 15, c.beside);
        f = new float[]{warmth, (float) volcano, green, biome, wet, salt(i * 16, j * 16, biome, c)};
        if (corners.size() > 8192) corners.clear();
        corners.put(key(i, j), f);
        return f;
    }

    /** Looked for in dry hot land only, at nine places round the corner. */
    private float salt(int x, int z, int biome, TerrainEngine.Column c) {
        if (!Biomes.salty(biome)) return 0;
        if (c.salt) return 1;
        float most = 0;
        for (int k = 0; k < 8; k++) {
            int r = k < 4 ? 22 : 40, a = k & 3;
            engine.sample(x + (k < 4 ? (a < 2 ? (2 * a - 1) * r : 0) : (a & 1) * 2 * r - r), z + (k < 4 ? (a > 1 ? (2 * a - 5) * r : 0) : (a >> 1) * 2 * r - r), c);
            if (c.salt) most = Math.max(most, k < 4 ? 0.85f : 0.55f);
        }
        return most;
    }

    // (Made by one thread while the others that want the same wait: neighbouring chunks all ask at once. These never ask in a ring.)
    private Land land(int i, int j, TerrainEngine.Column c) {
        Land l = lands.get(key(i, j));
        if (l != null) return l;
        if (lands.size() > 8192) lands.clear();
        return lands.computeIfAbsent(key(i, j), k -> landOf(i, j, c));
    }

    private Land landOf(int i, int j, TerrainEngine.Column c) {
        float[] most = new float[SIDE * SIDE];
        boolean[] wet = new boolean[SIDE * SIDE];
        double volcano = 0;
        for (int q = 0; q < most.length; q++) {
            engine.sample(i * CELL + (q % SIDE) * LAND, j * CELL + (q / SIDE) * LAND, c);
            double ground = c.height;
            boolean w = c.waterTop > Math.floor(ground) || ground < SEA + 1 || c.beside < 18 || c.lake;
            if (c.caveTop != 0) {
                ground = c.caveFloor;
                w = true;
            }
            if (c.volcano.volcano != null) {
                volcano = Math.max(volcano, c.volcano.part);
                if (c.volcano.inside < 1.6) w = true;
            }
            most[q] = (float) (ground - (w ? 13 : 7));
            wet[q] = w;
        }
        return new Land(most, wet, (float) volcano);
    }

    private float most(int a, int b, TerrainEngine.Column c) {
        return land(Math.floorDiv(a, SIDE), Math.floorDiv(b, SIDE), c).most[Math.floorMod(b, SIDE) * SIDE + Math.floorMod(a, SIDE)];
    }

    private boolean wet(int a, int b, TerrainEngine.Column c) {
        return land(Math.floorDiv(a, SIDE), Math.floorDiv(b, SIDE), c).wet[Math.floorMod(b, SIDE) * SIDE + Math.floorMod(a, SIDE)];
    }

    /** Up to which height there may be caves here: by water as low as under the deepest of it nearby. */
    private double most(double x, double z, TerrainEngine.Column c) {
        double u = x / LAND, v = z / LAND;
        int a = (int) Math.floor(u), b = (int) Math.floor(v);
        double fu = u - a, fv = v - b, dry = MathUtil.lerp(fv, MathUtil.lerp(fu, most(a, b, c), most(a + 1, b, c)), MathUtil.lerp(fu, most(a, b + 1, c), most(a + 1, b + 1, c)));
        for (int q = 0; q < 4; q++) {
            int m = a + (q & 1), n = b + (q >> 1);
            if (wet(m, n, c)) dry = Math.min(dry, most(m, n, c));
        }
        return dry;
    }

    private boolean underWater(double x, double z, TerrainEngine.Column c) {
        return wet((int) Math.floor(x / LAND + 0.5), (int) Math.floor(z / LAND + 0.5), c);
    }

    // ---- countries under the ground

    /** What a cave is like: plain rock, green and damp, full of dripstone, or the dark of the deep. */
    public static final int PLAIN = 0, LUSH = 1, DRIPSTONE = 2, DARK = 3;

    /** Which of them lies at a block under the ground. {@code damp}: how green the land above is, 0..1. */
    public int country(double x, double y, double z, double damp) {
        double u = region.sample(x / 330 + y / 420, z / 330 - y / 380), v = region.sample(x / 290 - y / 350 + 77, z / 290 + y / 440 - 31);
        // (The dark begins where the game puts its lost cities.)
        double dark = y < -12 ? 0.5 - 0.1 * MathUtil.smoothstep(-20, -90, y) : 9, lush = y > -90 ? 0.42 - 0.34 * (damp - 0.4) : 9;
        // (Near a border uneven to the last block, or it ran through a hall as a clean line. Far from one this is not asked.)
        if (Math.abs(v - dark) < 0.125 || Math.abs(u - lush) < 0.125 || Math.abs(u + 0.48) < 0.125) {
            double jag = 0.075 * rough.sample(x / 7 + 0.11 * y, z / 7 - 0.12 * y) + 0.05 * rough.sample(x / 3.1 - 0.3 * y, z / 3.1 + 0.27 * y);
            u += jag;
            v += jag;
        }
        if (v > dark) return DARK;
        if (u > lush) return LUSH;
        return u < -0.48 ? DRIPSTONE : PLAIN;
    }

    /** Whether a pool so deep down is of lava: that goes by broad stretches of land, so that lava and water do not lie side by side. */
    private boolean molten(double x, double y, double z) {
        return y < DEEP && region.sample(x / 310 + 140, z / 310 - 60) > -0.05 && country(x, y, z, 0.4) != LUSH && country(x + 14, y, z, 0.4) != LUSH && country(x - 14, y, z, 0.4) != LUSH
                && country(x, y, z + 14, 0.4) != LUSH && country(x, y, z - 14, 0.4) != LUSH;
    }

    private boolean hot(double x, double z, TerrainEngine.Column c) {
        return land(Math.floorDiv((int) Math.floor(x), CELL), Math.floorDiv((int) Math.floor(z), CELL), c).volcano > 0.35;
    }

    // ---- places

    /** A place of the net: x, y, z, half width and half height of its room, level of the pool in it, what the pool is; null where there is none. */
    private double[] place(int i, int j, int l, TerrainEngine.Column c) {
        long h = Hash.mix(Hash.cell(seed, i, j) + l * 0x9E3779B97F4A7C15L);
        double some = Hash.unit(Hash.mix(h + 4));
        if (some > 0.82) return null;
        double x = (i + 0.12 + 0.76 * Hash.unit(Hash.mix(h + 1))) * CELL, z = (j + 0.12 + 0.76 * Hash.unit(Hash.mix(h + 2))) * CELL;
        double y = bottom + 17 + STOREY * l + 17 * (Hash.unit(Hash.mix(h + 3)) - 0.38), most = most(x, z, c);
        if (y + 5 > most) return null;
        boolean wet = underWater(x, z, c);
        // (High up in the mountains there are fewer: else they would be a sponge.)
        if (some > (wet ? 0.22 : y > SEA + 20 ? 0.45 : 0.82)) return null;
        double[] p = {x, y, z, 0, 0, DRY, 0};
        double kind = Hash.unit(Hash.mix(h + 5)), size = Hash.unit(Hash.mix(h + 6));
        if (!wet && y < DEEP && kind < 0.065) {
            p[3] = 15 + 17 * size * size;
            p[4] = Math.min(18, p[3] * (0.5 + 0.3 * Hash.unit(Hash.mix(h + 7))));
        } else if (kind < (wet ? 0.1 : 0.34)) {
            p[3] = 5 + 7 * size;
            p[4] = Math.max(3, p[3] * (0.55 + 0.35 * Hash.unit(Hash.mix(h + 7))));
        }
        // (No hall may come near the water above, nor out of the ground, nor into one of the great places.)
        if (p[3] > 0 && (y + p[4] + 2 > most || great(Math.floorDiv((int) x, GREAT), Math.floorDiv((int) z, GREAT), c).near(x, y, z))) p[3] = p[4] = 0;
        if (p[4] > 3) {
            double pool = Hash.unit(Hash.mix(h + 8));
            boolean hot = land(i, j, c).volcano > 0.35;
            if (pool < (hot ? 0.7 : y < DEEP ? 0.52 : 0.4)) {
                p[5] = Math.floor(y - Math.max(1.9, 0.5 * p[4]));
                p[6] = hot || molten(x, y, z) ? LAVA : WATER;
            }
        }
        return p;
    }

    /** How many storeys there are under the highest ground of a square. */
    private int storeys(int i, int j, TerrainEngine.Column c) {
        float top = -1e9f;
        for (float m : land(i, j, c).most) top = Math.max(top, m);
        return Math.max(0, (int) ((top - bottom - 10) / STOREY) + 1);
    }

    // ---- plans

    /** Balls one after another. */
    private static final class Balls {
        float[] a = new float[N * 256];
        int n;

        void add(double x, double y, double z, double rx, double ry, int kind, double pool, double fluid, double room) {
            if (n + N > a.length) a = Arrays.copyOf(a, a.length * 2);
            a[n++] = (float) x;
            a[n++] = (float) y;
            a[n++] = (float) z;
            a[n++] = (float) rx;
            a[n++] = (float) ry;
            a[n++] = kind;
            a[n++] = (float) pool;
            a[n++] = (float) fluid;
            a[n++] = (float) room;
        }

        Plan plan() {
            if (n == 0) return EMPTY;
            float x0 = 1e9f, y0 = 1e9f, z0 = 1e9f, x1 = -1e9f, y1 = -1e9f, z1 = -1e9f;
            for (int q = 0; q < n; q += N) {
                float r = a[q + 3] * 1.6f + 3, t = a[q + 4] * 1.3f + 2;
                x0 = Math.min(x0, a[q] - r);
                x1 = Math.max(x1, a[q] + r);
                y0 = Math.min(y0, a[q + 1] - t);
                y1 = Math.max(y1, a[q + 1] + t);
                z0 = Math.min(z0, a[q + 2] - r);
                z1 = Math.max(z1, a[q + 2] + r);
            }
            return new Plan(Arrays.copyOf(a, n), x0, y0, z0, x1, y1, z1);
        }
    }

    private Plan plan(int i, int j, TerrainEngine.Column c) {
        Plan known = plans.get(key(i, j));
        if (known != null) return known;
        if (plans.size() > 4096) plans.clear();
        return plans.computeIfAbsent(key(i, j), k -> planOf(i, j, c));
    }

    private Plan planOf(int i, int j, TerrainEngine.Column c) {
        Balls out = new Balls();
        int storeys = storeys(i, j, c);
        for (int l = 0; l < storeys; l++) {
            double[] p = place(i, j, l, c);
            if (p == null) continue;
            long h = Hash.cell(Hash.derive(seed, 100 + l), i, j);
            if (p[3] > 0) room(out, p, h, c);
            // To the squares next to it, on the same storey or one up or down; and here and there straight to the one below.
            for (int side = 0; side < 2; side++) {
                double u = Hash.unit(Hash.mix(h + 10 + side));
                if (u > 0.62) continue;
                int up = u < 0.09 ? 1 : u < 0.2 ? -1 : 0;
                double[] q = l + up < 0 ? null : place(i + 1 - side, j + side, l + up, c);
                if (q == null && up != 0) q = place(i + 1 - side, j + side, l, c);
                if (q != null) way(out, p, q, Hash.mix(h + 20 + side), c);
            }
            if (l > 0 && Hash.unit(Hash.mix(h + 12)) < 0.3) {
                double[] q = place(i, j, l - 1, c);
                if (q != null) way(out, p, q, Hash.mix(h + 22), c);
            }
            if (Hash.unit(Hash.mix(h + 13)) < 0.3) {
                // One that ends blind, now and then in a chamber.
                double turn = 2 * Math.PI * Hash.unit(Hash.mix(h + 14)), far = 16 + 30 * Hash.unit(Hash.mix(h + 15));
                double[] q = {p[0] + far * Math.cos(turn), p[1] + 7 * (Hash.unit(Hash.mix(h + 16)) - 0.5), p[2] + far * Math.sin(turn), 0, 0, DRY, 0};
                if (q[1] > bottom + 14 && q[1] + 6 < most(q[0], q[2], c)) {
                    way(out, p, q, Hash.mix(h + 23), c);
                    if (Hash.unit(Hash.mix(h + 17)) < 0.4) {
                        q[3] = 3.5 + 2.5 * Hash.unit(Hash.mix(h + 18));
                        q[4] = 2.4 + Hash.unit(Hash.mix(h + 19));
                        room(out, q, Hash.mix(h + 24), c);
                    }
                }
            }
        }
        return out.plan();
    }

    /** A room of some balls grown together, the larger the more of them. */
    private void room(Balls out, double[] p, long h, TerrainEngine.Column c) {
        int more = p[3] > 14 ? 5 : 2;
        double id = (h & 0xffff) + 1, sort = Hash.unit(Hash.mix(h + 30));
        if (sort < 0.28) {
            // A long hall; without a pool its floor runs down from one end to the other.
            double turn = 2 * Math.PI * Hash.unit(Hash.mix(h + 31)), slope = p[5] > DRY ? 0 : 0.5 * (Hash.unit(Hash.mix(h + 32)) - 0.5);
            for (int k = -2; k <= 2; k++) {
                double off = 0.36 * k * p[3], side = 0.3 * p[3] * bend.sample(k * 0.9, h % 900), r = p[3] * (0.46 + 0.14 * Hash.unit(Hash.mix(h + 33 + k))), t = p[4] * (0.7 + 0.3 * Hash.unit(Hash.mix(h + 43 + k)));
                double x = p[0] + off * Math.cos(turn) - side * Math.sin(turn), z = p[2] + off * Math.sin(turn) + side * Math.cos(turn), y = p[1] + slope * off;
                if (y + t < most(x, z, c)) out.add(x, y, z, r, t, ROOM, p[5], p[6], id);
            }
            return;
        }
        if (sort < 0.46 && p[5] <= DRY) {
            // A low broad one, or a narrow one that goes up high.
            boolean low = sort < 0.36;
            double r = p[3] * (low ? 1.1 : 0.62), t = low ? Math.max(2.4, 0.55 * p[4]) : 1.5 * p[4], y = p[1] + (low ? 0 : 0.5 * p[4]);
            if (y + t < most(p[0], p[2], c)) {
                out.add(p[0], y, p[2], r, t, ROOM, DRY, 0, id);
                double turn = 2 * Math.PI * Hash.unit(Hash.mix(h + 31));
                out.add(p[0] + 0.5 * r * Math.cos(turn), p[1] - (low ? 0 : 0.15 * p[4]), p[2] + 0.5 * r * Math.sin(turn), 0.75 * r, low ? 0.8 * t : 0.7 * p[4], ROOM, DRY, 0, id);
                return;
            }
        }
        out.add(p[0], p[1], p[2], p[3] * 0.8, p[4], ROOM, p[5], p[6], id);
        for (int k = 0; k < more; k++) {
            double turn = 2 * Math.PI * (k + Hash.unit(Hash.mix(h + 40 + k))) / more, off = p[3] * (0.45 + 0.3 * Hash.unit(Hash.mix(h + 50 + k)));
            double r = p[3] * (0.4 + 0.25 * Hash.unit(Hash.mix(h + 60 + k))), t = p[4] * (0.6 + 0.35 * Hash.unit(Hash.mix(h + 70 + k)));
            double x = p[0] + off * Math.cos(turn), z = p[2] + off * Math.sin(turn);
            // (Every other one reaches up: a dome beside the first, so that no ceiling runs level.)
            double y = p[1] + (k % 2 == 0 ? -0.25 * (p[4] - t) : 0.45 * p[4]);
            if (y + t > most(x, z, c)) continue;
            out.add(x, y, z, r, t, ROOM, p[5], p[6], id);
        }
    }

    /** A winding way from one place to another, wide or narrow, high or low, each in its own manner. */
    private void way(Balls out, double[] p, double[] q, long h, TerrainEngine.Column c) {
        double dx = q[0] - p[0], dy = q[1] - p[1], dz = q[2] - p[2], len = Math.max(1, Math.hypot(dx, dz)), whole = Math.hypot(len, dy);
        double kind = Hash.unit(Hash.mix(h + 1)), u2 = Hash.unit(Hash.mix(h + 2)), u3 = Hash.unit(Hash.mix(h + 3));
        double[] one = manner(kind, u2, u3), two = Hash.unit(Hash.mix(h + 9)) < 0.55 ? manner(Hash.unit(Hash.mix(h + 30)), u3, u2) : one;
        if (hot(p[0], p[2], c)) {
            // (Lava leaves broader tubes than water does.)
            one = new double[]{1.35 * one[0], 1.2 * one[1]};
            two = new double[]{1.35 * two[0], 1.2 * two[1]};
        }
        double rx = Math.min(one[0], two[0]);
        double swing = Math.min(16, 0.24 * len) * (kind >= 0.3 && kind < 0.62 ? 1.25 : 0.95), f1 = 46 + 34 * Hash.unit(Hash.mix(h + 4)), f2 = 12 + 8 * Hash.unit(Hash.mix(h + 5));
        double a1 = 2 * Hash.unit(Hash.mix(h + 6)) - 1, ph = 900 * Hash.unit(Hash.mix(h + 8));
        double nx = -dz / len, nz = dx / len, step = Math.max(1, 0.6 * rx);
        // (Level inside a room: a way that went down at once cut a hole into its floor.)
        double from = Math.min(0.4, (p[3] + 1.5) / len), to = Math.max(0.6, 1 - (q[3] + 1.5) / len);
        // (A steep way swings out to one side, so that one can walk it.)
        double round = Math.min(20, 0.5 * Math.sqrt(Math.max(0, 2.6 * dy * dy - len * len))) * (u2 < 0.5 ? -1 : 1);
        whole = Math.hypot(whole, 2 * round);
        int n = (int) Math.ceil(whole * 1.35 / step);
        for (int k = 0; k <= n; k++) {
            double t = (double) k / n, ends = Math.sin(Math.PI * t);
            double at = t * whole, off = swing * Math.min(1, 1.6 * ends) * (0.6 * a1 + 1.3 * bend.sample(at / f1, ph) + 0.22 * bend.sample(at / f2, ph + 70)) + round * ends;
            double x = p[0] + t * dx + off * nx, z = p[2] + t * dz + off * nz;
            double y = p[1] + dy * MathUtil.smoothstep(from, to, t) + 1.6 * ends * Math.sin(9 * t + ph);
            double size = 1 + 0.36 * bend.sample(x / 26 + 0.05 * y, z / 26 - 0.05 * y), turned = MathUtil.smoothstep(0.35, 0.65, t);
            squeeze(out, x, y, z, MathUtil.lerp(turned, one[0], two[0]) * size, MathUtil.lerp(turned, one[1], two[1]) * (1 + 0.3 * bend.sample(at / 31, ph + 140)), c);
        }
    }

    /** Half width and half height of a way. */
    private static double[] manner(double kind, double u2, double u3) {
        double rx, ry;
        if (kind < 0.3) { // a tube to walk in
            rx = 2.1 + 1.2 * u2;
            ry = rx * (0.95 + 0.2 * u3);
        } else if (kind < 0.42) { // a crack to squeeze through, winding much
            rx = 1.5 + 0.4 * u2;
            ry = 1.8 + 1.2 * u3;
        } else if (kind < 0.62) { // cut down by a stream: narrow and high
            rx = 1.8 + 1.1 * u2;
            ry = 4.5 + 5 * u3;
        } else if (kind < 0.84) { // a broad gallery under a vault
            rx = 3.8 + 2.2 * u2;
            ry = 2.8 + 1.5 * u3;
        } else { // a great tunnel, as high as it is broad
            rx = 4.2 + 2.3 * u2;
            ry = rx * (0.85 + 0.25 * u3);
        }
        return new double[]{rx, ry};
    }

    /** A ball of a way; it gets small and ends where it comes near the ground or the water above. */
    private void squeeze(Balls out, double x, double y, double z, double rx, double ry, TerrainEngine.Column c) {
        double room = most(x, z, c) - y - ry, f = MathUtil.smoothstep(-3, 4, room);
        if (f < 0.35 || y - ry < bottom + 5) return;
        out.add(x, y, z, Math.max(1.1, rx * f), Math.max(1.3, ry * f), WAY, DRY, 0, 0);
    }

    // ---- great places

    /** What a great place is, for {@link #greats}. */
    public static final String[] GREATS = {"gorge", "shaft", "pillars", "bells", "flooded", "gems", "river", "columns", "ice"};

    /** A great place: which, its middle, which way it runs, half its length, half its width, half its height. {@code kind} -1: none. */
    private record Great(int kind, double x, double y, double z, double ax, double az, double half, double wide, double high) {
        boolean near(double px, double py, double pz) {
            if (kind < 0 || Math.abs(py - y) > high + 16) return false;
            double dx = px - x, dz = pz - z;
            return Math.abs(dx * ax + dz * az) < half + wide + 16 && Math.abs(dx * az - dz * ax) < wide + (kind == 0 ? 34 : 16);
        }
    }

    private static final Great NO_GREAT = new Great(-1, 0, 0, 0, 0, 0, 0, 0, 0);

    private Great great(int i, int j, TerrainEngine.Column c) {
        Great g = known.get(key(i, j));
        if (g != null) return g;
        if (known.size() > 1024) known.clear();
        return known.computeIfAbsent(key(i, j), k -> found(i, j, c));
    }

    private Great found(int i, int j, TerrainEngine.Column c) {
        long h = Hash.cell(seed ^ 0x6A7EL, i, j);
        double u = Hash.unit(Hash.mix(h + 1)), size = Hash.unit(Hash.mix(h + 2)), tall = Hash.unit(Hash.mix(h + 3)), turn = Math.PI * Hash.unit(Hash.mix(h + 4));
        int kind = u < 0.29 ? 0 : u < 0.42 ? 1 : u < 0.52 ? 2 : u < 0.62 ? 3 : u < 0.69 ? 4 : u < 0.77 ? 5 : u < 0.91 ? 6 : 7;
        double half = 0, wide, high, top = 60, x = (i + 0.5) * GREAT + 60 * (Hash.unit(Hash.mix(h + 6)) - 0.5), z = (j + 0.5) * GREAT + 60 * (Hash.unit(Hash.mix(h + 7)) - 0.5), most = 1e9;
        // (Under cold land about every third is a hall of ice, by a volcano most are tubes in which lava runs, or halls with a lake of it.)
        double other = Hash.unit(Hash.mix(h + 20));
        if (other < 0.75) {
            float[] land = corner(Math.floorDiv((int) x, LAND), Math.floorDiv((int) z, LAND), c);
            if (land[1] > 0.3) kind = other < 0.5 ? 6 : 7;
            else if (land[0] < -3 && land[1] < 0.05 && other < 0.35) kind = 8;
        }
        switch (kind) {
            case 0 -> {
                half = 62 + 45 * size;
                wide = 8.5 + 4 * tall;
                high = 19 + 13 * Hash.unit(Hash.mix(h + 5));
            }
            case 1 -> {
                wide = 8 + 3 * size;
                high = 17 + 10 * tall;
            }
            case 2 -> {
                wide = 21 + 9 * size;
                high = 6 + 2.5 * tall;
                top = 20;
            }
            case 3 -> {
                half = 40 + 15 * size;
                wide = 12;
                high = 15;
            }
            case 4 -> {
                wide = 14 + 5 * size;
                high = 8 + 2 * tall;
            }
            case 6 -> {
                half = 62 + 24 * size;
                wide = 9;
                high = 20;
            }
            case 7 -> {
                wide = 23 + 9 * size;
                high = 12 + 4 * tall;
                top = 30;
            }
            case 8 -> {
                wide = 20 + 9 * size;
                high = 9 + 4 * tall;
                top = 400;
            }
            default -> {
                wide = 7 + 3 * size;
                high = 6 + 2 * tall;
                top = -18;
            }
        }
        double ax = Math.cos(turn), az = Math.sin(turn);
        for (int k = -6; k <= 6; k++) {
            for (int side = -1; side <= 1; side++) {
                double px = x + (half + wide) * k / 6 * ax - side * wide * az, pz = z + (half + wide) * k / 6 * az + side * wide * ax;
                if (underWater(px, pz, c)) return NO_GREAT;
                most = Math.min(most, most(px, pz, c));
            }
        }
        double low = bottom + high + 11, up = Math.min(top, most - high - 9);
        if (up < low) return NO_GREAT;
        // (Ice only where the cold of the ground comes down to.)
        if (kind == 8) low = Math.max(low, up - 12);
        double y = low + (up - low) * Hash.unit(Hash.mix(h + 8));
        // (Crystals rather not in the dark, where sculk would grow over them.)
        for (int k = 0; k < 6 && kind == 5 && country(x, y, z, 0.4) == DARK; k++) y = low + (up - low) * Hash.unit(Hash.mix(h + 9 + k));
        return new Great(kind, x, y, z, ax, az, half, wide, high);
    }

    private Plan greatPlan(int i, int j, TerrainEngine.Column c) {
        Plan made = greats.get(key(i, j));
        if (made != null) return made;
        if (greats.size() > 256) greats.clear();
        return greats.computeIfAbsent(key(i, j), k -> greatOf(i, j, c));
    }

    private Plan greatOf(int i, int j, TerrainEngine.Column c) {
        Great g = great(i, j, c);
        Balls out = new Balls();
        long h = Hash.cell(seed ^ 0x6A7FL, i, j);
        double wet = Hash.unit(Hash.mix(h + 1)), id = (h & 0xffff) + 70000, ph = 900 * Hash.unit(Hash.mix(h + 2));
        boolean hot = g.kind >= 0 && hot(g.x, g.z, c);
        double base = Math.floor(g.y - g.high), fluid = hot || molten(g.x, base, g.z) ? LAVA : WATER;
        switch (g.kind) {
            case 0 -> gorge(out, g, h, ph, wet < 0.8 ? base + 1 : DRY, fluid, id);
            case 1 -> out.add(g.x, g.y, g.z, g.wide, g.high, SHAFT, wet < 0.7 ? base + 2 : DRY, fluid, id);
            case 2 -> out.add(g.x, g.y, g.z, g.wide, g.high, PILLARS, DRY, 0, id);
            case 3 -> {
                double at = -g.half;
                for (int k = 0; at <= g.half && k < 6; k++) {
                    double r = 8.5 + 4.5 * Hash.unit(Hash.mix(h + 10 + k)), side = 7 * (Hash.unit(Hash.mix(h + 20 + k)) - 0.5);
                    out.add(g.x + at * g.ax - side * g.az, g.y - g.high, g.z + at * g.az + side * g.ax, r, 15 + 13 * Hash.unit(Hash.mix(h + 30 + k)), BELL, DRY, 0, id);
                    at += r + 9 + 5 * Hash.unit(Hash.mix(h + 40 + k));
                }
                // (Low necks between the domes.)
                for (double t = -g.half; t < at - 14; t += 1.8) out.add(g.x + t * g.ax, g.y - g.high + 1.6, g.z + t * g.az, 2.9, 2.6, WAY, DRY, 0, 0);
            }
            case 6 -> river(out, g, h, hot ? LAVA : WATER, id);
            case 7 -> out.add(g.x, g.y, g.z, g.wide, g.high, PILLARS, hot ? base + 5 : wet < 0.45 ? base + 4 : DRY, fluid, id);
            case 8 -> out.add(g.x, g.y, g.z, g.wide, g.high, PILLARS, wet < 0.7 ? base + 3 : DRY, WATER, id);
            case 4 -> room(out, new double[]{g.x, g.y, g.z, g.wide, g.high, Math.floor(g.y + 0.2 * g.high), WATER}, h, c);
            case 5 -> {
                for (int k = 0; k < 4; k++) {
                    double turn = 2 * Math.PI * (k + Hash.unit(Hash.mix(h + 10 + k))) / 4, off = k == 0 ? 0 : 0.6 * g.wide;
                    out.add(g.x + off * Math.cos(turn), g.y + (k == 0 ? 0 : 3 * Hash.unit(Hash.mix(h + 20 + k)) - 1), g.z + off * Math.sin(turn), g.wide * (k == 0 ? 0.85 : 0.6), g.high * (k == 0 ? 1 : 0.75), GEMS, DRY, 0, id);
                }
            }
            default -> {
            }
        }
        if (g.kind >= 0) links(out, g, h, c);
        return out.plan();
    }

    /** A great cleft wholly under the ground: ledges along its walls, bridges of rock from side to side, a brook or lava in its bed. */
    private void gorge(Balls out, Great g, long h, double ph, double pool, double fluid, double id) {
        double next = -g.half + 18 + 25 * Hash.unit(Hash.mix(h + 5));
        int bridges = 0;
        for (double at = -g.half; at <= g.half; at += 2.6) {
            double ends = MathUtil.smoothstep(0, 26, g.half - Math.abs(at)), off = ends * (24 * bend.sample(at / 62, ph) + 5 * bend.sample(at / 21, ph + 40));
            double x = g.x + at * g.ax - off * g.az, z = g.z + at * g.az + off * g.ax, r = g.wide * (0.45 + 0.55 * ends) * (1 + 0.3 * bend.sample(at / 34, ph + 90));
            out.add(x, g.y, z, r, g.high * (0.86 + 0.14 * ends), GORGE, pool, fluid, id);
            if (at < next || ends < 1) continue;
            next = at + 32 + 34 * Hash.unit(Hash.mix(h + 50 + bridges));
            double y = g.y + g.high * (0.75 * Hash.unit(Hash.mix(h + 60 + bridges)) - 0.4), thick = 1.7 + 1.1 * Hash.unit(Hash.mix(h + 70 + bridges)), slant = 0.7 * (Hash.unit(Hash.mix(h + 80 + bridges)) - 0.5);
            bridges++;
            for (double s = -1.35 * r; s <= 1.35 * r; s += 1.2) {
                double arch = 1 - s * s / (1.8 * r * r);
                out.add(x - s * g.az + slant * s * g.ax, y + 2.2 * arch, z + s * g.ax + slant * s * g.az, thick * (1.5 - 0.5 * arch), thick * (1.35 - 0.35 * arch), BRIDGE, DRY, 0, 0);
            }
        }
    }

    /** Where the bed of an underground river runs, {@code at} blocks from its middle. */
    private double[] bed(Great g, double at) {
        double off = 15 * bend.sample(at / 55, g.x % 997) + 3 * bend.sample(at / 17, g.x % 997 + 40);
        return new double[]{g.x + at * g.ax - off * g.az, g.z + at * g.az + off * g.ax};
    }

    /** So long is the slope from one reach to the next. */
    private static double slope(double drop) {
        return 13 + 1.6 * drop;
    }

    /** The still reaches of an underground river: from, to, height of the middle of the tunnel, how far down it goes to the next. */
    private java.util.List<double[]> reaches(Great g, long h) {
        java.util.List<double[]> out = new java.util.ArrayList<>();
        double at = -g.half, y = 0;
        for (int k = 0; at < g.half - 10; k++) {
            double to = Math.min(g.half, at + 14 + 15 * Hash.unit(Hash.mix(h + 60 + k))), drop = 3 + Math.floor(6 * Hash.unit(Hash.mix(h + 70 + k)));
            out.add(new double[]{at, to, y, drop});
            at = to + slope(drop);
            y -= drop;
        }
        for (double[] r : out) r[2] += Math.floor(g.y - 0.5 * out.getLast()[2]);
        return out;
    }

    /** A river under the ground: quiet reaches between banks, and from each the water runs down a smooth slope into the next, as it does above the ground. */
    private void river(Balls out, Great g, long h, double fluid, double id) {
        java.util.List<double[]> all = reaches(g, h);
        for (int k = 0; k < all.size(); k++) {
            double[] r = all.get(k);
            double level = r[2] - 2;
            for (double at = r[0]; at < r[1] + 2.2; at += 2.2) {
                double[] p = bed(g, Math.min(at, r[1]));
                // (The water has dug out a broader basin where it comes down.)
                double wide = 5.6 * (1 + 0.28 * bend.sample(at / 19, h % 800)) * (k > 0 ? 1 + 0.4 * MathUtil.smoothstep(11, 2, at - r[0]) : 1), high = 5.4 * (1 + 0.5 * bend.sample(at / 17, h % 800 + 60));
                out.add(p[0], r[2], p[1], wide, high, STREAM, level, fluid, id + k);
            }
            if (k + 1 == all.size()) break;
            double drop = r[3], end = slope(drop);
            for (int pass = 0; pass < 2; pass++) {
                for (double off = 1.5; off <= end; off += pass == 0 ? 2 : 1) {
                    double[] p = bed(g, r[1] + off);
                    double down = level + 1 - drop * MathUtil.smoothstep(4, end - 7, off);
                    if (pass == 0) out.add(p[0], down + 1.6, p[1], 5.2 + 0.8 * bend.sample((r[1] + off) / 9, h % 800 + 90), 5 + 1.3 * bend.sample((r[1] + off) / 13, h % 800 + 30), WAY, DRY, 0, 0);
                    else out.add(p[0], down, p[1], 6, 1, LIP, DRY, fluid, 0);
                }
            }
        }
    }

    /** Ways from a great place to the nearest places of the net, from both its ends if it is long. */
    private void links(Balls out, Great g, long h, TerrainEngine.Column c) {
        for (int k = 0; k < 4; k++) {
            double end = (k % 2 == 0 ? -0.8 : 0.8) * g.half, sx = g.x + end * g.ax, sz = g.z + end * g.az, sy = g.kind == 4 ? g.y + 0.55 * g.high : g.kind == 3 ? g.y - g.high + 2 : g.kind == 0 || g.kind == 1 ? g.y + (k < 2 ? -0.75 : 0.2) * g.high : g.y - 0.3 * g.high;
            if (g.kind == 6) {
                java.util.List<double[]> all = reaches(g, h);
                double[] r = k % 2 == 0 ? all.getFirst() : all.getLast(), p = bed(g, 0.5 * (r[0] + r[1]));
                sx = p[0];
                sy = r[2] + 1.5;
                sz = p[1];
            }
            int ci = Math.floorDiv((int) sx, CELL), cj = Math.floorDiv((int) sz, CELL), l0 = (int) Math.floor((sy - bottom - 17) / STOREY);
            double[] to = null;
            double least = 1e9;
            for (int a = ci - 1; a <= ci + 1; a++) {
                for (int b = cj - 1; b <= cj + 1; b++) {
                    // (One link to each side, so that they do not all run into the same way.)
                    if (((a * CELL + CELL / 2 - g.x) * g.az - (b * CELL + CELL / 2 - g.z) * g.ax) * (k < 2 ? 1 : -1) < 0) continue;
                    for (int l = Math.max(0, l0 - 1); l <= l0 + 1; l++) {
                        double[] p = place(a, b, l, c);
                        if (p == null) continue;
                        double cost = Math.hypot(p[0] - sx, p[2] - sz) + 1.8 * Math.abs(p[1] - sy);
                        if (cost > g.wide + 6 && cost < least) {
                            least = cost;
                            to = p;
                        }
                    }
                }
            }
            if (to != null && least < 120) way(out, new double[]{sx, sy, sz, g.kind == 0 || g.kind == 3 || g.kind == 6 ? 6 : g.wide, 0, DRY, 0}, to, Hash.mix(h + 200 + k), c);
        }
    }

    /** Where the great places are around a block (for tests and pictures): kind, x, y, z, the way it runs, half length, half width, half height. */
    public java.util.List<double[]> greats(int x, int z, int r, TerrainEngine.Column c) {
        java.util.List<double[]> out = new java.util.ArrayList<>();
        for (int i = Math.floorDiv(x - r, GREAT); i <= Math.floorDiv(x + r, GREAT); i++) {
            for (int j = Math.floorDiv(z - r, GREAT); j <= Math.floorDiv(z + r, GREAT); j++) {
                Great g = great(i, j, c);
                if (g.kind >= 0) out.add(new double[]{g.kind, g.x, g.y, g.z, g.ax, g.az, g.half, g.wide, g.high});
            }
        }
        return out;
    }

    // ---- mouths

    private Plan mouth(int i, int j, TerrainEngine.Column c) {
        Plan known = mouths.get(key(i, j));
        if (known != null) return known;
        if (mouths.size() > 1024) mouths.clear();
        return mouths.computeIfAbsent(key(i, j), k -> dig(i, j, c));
    }

    private double dry(double x, double z, TerrainEngine.Column c) {
        engine.sample((int) Math.floor(x), (int) Math.floor(z), c);
        boolean bad = c.waterTop > Math.floor(c.height) || c.height < SEA + 3 || c.beside < 22 || c.lake || c.caveTop != 0 || c.hollowTop != 0 || c.volcano.volcano != null && c.volcano.inside < 1.6;
        return bad ? Double.NaN : c.height;
    }

    private Plan dig(int i, int j, TerrainEngine.Column c) {
        long h = Hash.cell(seed ^ 0x3A7L, i, j);
        double bx = 0, bz = 0, by = 0, gx = 0, gz = 0, best = 0;
        for (int k = 0; k < 26 && best < 1.1; k++) {
            double x = (i + Hash.unit(Hash.mix(h + 2 * k))) * MOUTHS, z = (j + Hash.unit(Hash.mix(h + 2 * k + 1))) * MOUTHS, y = dry(x, z, c);
            if (Double.isNaN(y)) continue;
            double e = dry(x + 7, z, c), w = dry(x - 7, z, c), s = dry(x, z + 7, c), n = dry(x, z - 7, c);
            if (Double.isNaN(e + w + s + n)) continue;
            double ax = (e - w) / 14, az = (s - n) / 14, steep = Math.hypot(ax, az);
            if (steep <= best) continue;
            best = steep;
            bx = x;
            by = y;
            bz = z;
            gx = ax / Math.max(1e-6, steep);
            gz = az / Math.max(1e-6, steep);
        }
        if (best == 0) return EMPTY;
        boolean pit = best < 0.42;
        if (pit && Hash.unit(Hash.mix(h + 90)) > 0.4) return EMPTY;
        // To the nearest place under the ground, rather into the hill than along its side.
        double[] to = null;
        double least = 1e9;
        int ci = Math.floorDiv((int) bx, CELL), cj = Math.floorDiv((int) bz, CELL);
        for (int a = ci - 1; a <= ci + 1; a++) {
            for (int b = cj - 1; b <= cj + 1; b++) {
                int top = Math.min(storeys(a, b, c), (int) ((by - 8 - bottom - 17) / STOREY) + 2);
                for (int l = Math.max(0, top - 4); l < top; l++) {
                    double[] p = place(a, b, l, c);
                    if (p == null || p[1] > by - 7) continue;
                    double dx = p[0] - bx, dz = p[2] - bz, off = Math.hypot(dx, dz), ahead = pit ? 0 : (dx * gx + dz * gz) / Math.max(1, off);
                    double cost = off + 1.2 * (by - p[1]) + 40 * Math.max(0, 0.3 - ahead) + (off < 12 && !pit ? 30 : 0);
                    if (cost < least) {
                        least = cost;
                        to = p;
                    }
                }
            }
        }
        if (to == null || least > 135) return EMPTY;
        Balls out = new Balls();
        if (best < 0.3 && Hash.unit(Hash.mix(h + 94)) < 0.45) {
            // A hole in level ground where the roof of a hall has fallen in: a lake far below, open to the sky.
            double r = 8 + 6 * Hash.unit(Hash.mix(h + 95)), deep = 17 + 15 * Hash.unit(Hash.mix(h + 96));
            boolean good = true;
            for (int k = 0; k < 8 && good; k++) {
                double y = dry(bx + (r + 5) * Math.cos(k * Math.PI / 4), bz + (r + 5) * Math.sin(k * Math.PI / 4), c);
                good = Math.abs(y - by) < 4.5;
            }
            if (good) {
                double low = Math.floor(by - deep), level = low + 3 + Math.floor(4 * Hash.unit(Hash.mix(h + 97))), off = Math.max(1, Math.hypot(to[0] - bx, to[2] - bz));
                out.add(bx, 0.5 * (low + by + 5), bz, r, 0.5 * (by + 5 - low), SINK, level, WATER, (h & 0xffff) + 140000);
                way(out, new double[]{bx + 0.6 * r * (to[0] - bx) / off, level + 3, bz + 0.6 * r * (to[2] - bz) / off, 0.4 * r, 0, DRY, 0}, to, Hash.mix(h + 98), c);
                return out.plan();
            }
        }
        // (In a cliff a high cleft, in a slope a broad shelter.)
        boolean cleft = best > 0.8 && Hash.unit(Hash.mix(h + 93)) < 0.6;
        double rx = cleft ? 1.8 + Hash.unit(Hash.mix(h + 91)) : 2.8 + 2 * Hash.unit(Hash.mix(h + 91)), ry = cleft ? 3 + 1.6 * Hash.unit(Hash.mix(h + 92)) : 2.2 + 1.1 * Hash.unit(Hash.mix(h + 92));
        double sx, sy, sz, mx, my, mz;
        if (pit) {
            sx = bx;
            sy = by + 1;
            sz = bz;
            mx = bx;
            my = Math.max(to[1], by - 26);
            mz = bz;
        } else {
            sx = bx - 5 * gx;
            sz = bz - 5 * gz;
            // (At the height of the real ground there: the slope is not even.)
            double foot = dry(sx, sz, c);
            if (Double.isNaN(foot)) return EMPTY;
            sy = foot + ry * 0.9 + 0.3;
            double in = Math.min(24, 10 + 0.35 * Math.hypot(to[0] - bx, to[2] - bz));
            mx = bx + in * gx;
            my = sy - 0.18 * in;
            mz = bz + in * gz;
        }
        double len = Math.hypot(Math.hypot(mx - sx, my - sy), mz - sz) + Math.hypot(Math.hypot(to[0] - mx, to[1] - my), to[2] - mz);
        int n = (int) Math.ceil(len / 1.4);
        double open = pit ? 14 : 13;
        for (int k = 0; k <= n; k++) {
            double t = (double) k / n, u = 1 - t, x = u * u * sx + 2 * u * t * mx + t * t * to[0], y = u * u * sy + 2 * u * t * my + t * t * to[1], z = u * u * sz + 2 * u * t * mz + t * t * to[2];
            double way = Math.sqrt((x - sx) * (x - sx) + (y - sy) * (y - sy) + (z - sz) * (z - sz)), sway = 3 * MathUtil.smoothstep(8, 24, way) * MathUtil.smoothstep(1, 0.8, t);
            x += sway * bend.sample(way / 17, h % 1000);
            z += sway * bend.sample(way / 17, h % 1000 + 50);
            double size = 0.85 + 0.35 * (0.5 + 0.5 * bend.sample(x / 11, z / 11 + 0.1 * y)), wide = pit ? 1.1 : 0.85 + 0.65 * MathUtil.smoothstep(16, 2, way);
            if (way < open) out.add(x, y, z, rx * size * wide, ry * size * (pit ? 1 : 0.9 + 0.4 * MathUtil.smoothstep(16, 2, way)), MOUTH, DRY, 0, pit ? 0 : 1);
            else {
                double most = most(x, z, c) - ry - 1;
                out.add(x, Math.min(y, Math.max(most, y - 6)), z, rx * size * 0.85, ry * size * 0.9, WAY, DRY, 0, 0);
            }
        }
        return out.plan();
    }

    /** Where the mouths are around a block (for tests and pictures): x, y, z of each. */
    java.util.List<double[]> mouths(int x, int z, int r, TerrainEngine.Column c) {
        java.util.List<double[]> out = new java.util.ArrayList<>();
        for (int i = Math.floorDiv(x - r, MOUTHS); i <= Math.floorDiv(x + r, MOUTHS); i++) {
            for (int j = Math.floorDiv(z - r, MOUTHS); j <= Math.floorDiv(z + r, MOUTHS); j++) {
                Plan p = mouth(i, j, c);
                int in = Math.min(6, p.balls.length / N - 1);
                if (in >= 0) out.add(new double[]{p.balls[0], p.balls[1], p.balls[2], p.balls[N * in], p.balls[N * in + 2]});
            }
        }
        return out;
    }

    // ---- cutting

    /**
     * Cuts the caves of a chunk into {@code out}, which holds 256 cells for every height from {@code minY} on and has to be
     * empty. {@code h} and {@code water}: ground and water of the chunk and one column around it. {@code keep}: boxes of
     * buildings to stay away from, six numbers each. Gives the lowest and the highest height it has cut, or null.
     */
    public int[] cut(int bx, int bz, int minY, double[] h, int[] water, java.util.List<int[]> keep, byte[] out, TerrainEngine.Column c) {
        return cut(bx, bz, minY, h, water, keep, out, null, null, c);
    }

    /** The same; {@code rim}, 256 numbers, gets how far out of a mouth the ground of a column lies: up to 1 inside, 9 far away;
     * {@code wet} the pools in the chunk and right beside it: x, level, z, half width of each, that of lava below nought. */
    public int[] cut(int bx, int bz, int minY, double[] h, int[] water, java.util.List<int[]> keep, byte[] out, float[] rim, java.util.List<float[]> wet, TerrainEngine.Column c) {
        if (rim != null) Arrays.fill(rim, 9);
        java.util.List<Plan> near = null;
        for (int pass = 0; pass < 3; pass++) {
            int size = pass == 0 ? CELL : pass == 1 ? MOUTHS : GREAT, low = pass == 2 ? 90 : REACH, up = pass == 2 ? 90 : REACH / 3;
            for (int i = Math.floorDiv(bx - low, size); i <= Math.floorDiv(bx + 15 + up, size); i++) {
                for (int j = Math.floorDiv(bz - low, size); j <= Math.floorDiv(bz + 15 + up, size); j++) {
                    Plan p = pass == 0 ? plan(i, j, c) : pass == 1 ? mouth(i, j, c) : greatPlan(i, j, c);
                    if (p.x1 < bx || p.x0 > bx + 16 || p.z1 < bz || p.z0 > bz + 16) continue;
                    if (near == null) near = new java.util.ArrayList<>();
                    near.add(p);
                }
            }
        }
        if (near == null) return null;
        // (Of a large building only the parts that reach into this chunk.)
        java.util.List<int[]> parts = new java.util.ArrayList<>();
        for (int[] b : keep) if (b[3] >= bx && b[0] <= bx + 15 && b[5] >= bz && b[2] <= bz + 15) parts.add(b);
        // Up to which height each column may be cut; a mouth goes through to the open unless there is water by it.
        int[] roof = new int[256], open = new int[256];
        for (int q = 0; q < 256; q++) {
            int k = (q / 16 + 1) * 18 + q % 16 + 1, top = (int) Math.floor(h[k]);
            roof[q] = top - 5;
            open[q] = top;
            for (int m : new int[]{k, k - 1, k + 1, k - 18, k + 18}) {
                int bed = (int) Math.floor(h[m]);
                if (water[m] <= bed) continue;
                roof[q] = Math.min(roof[q], bed - 8);
                open[q] = Math.min(open[q], bed - 8);
            }
        }
        int[] range = {Integer.MAX_VALUE, Integer.MIN_VALUE};
        // (Once for all: which balls reach into this chunk. A mouth's rim reaches farthest.)
        int count = 0;
        float[][] of = new float[64][];
        int[] at = new int[64];
        for (Plan p : near) {
            float[] b = p.balls;
            for (int q = 0; q < b.length; q += N) {
                float r = b[q + 3] * 1.6f + 6;
                if (b[q] + r < bx || b[q] - r > bx + 16 || b[q + 2] + r < bz || b[q + 2] - r > bz + 16) continue;
                if (count == at.length) {
                    of = Arrays.copyOf(of, 2 * count);
                    at = Arrays.copyOf(at, 2 * count);
                }
                of[count] = b;
                at[count++] = q;
                if (wet != null && b[q + 6] > DRY) wet.add(new float[]{b[q], b[q + 6], b[q + 2], b[q + 7] == WATER ? b[q + 3] : -b[q + 3]});
            }
        }
        for (int k = 0; k < count; k++) if (of[k][at[k] + 5] == BRIDGE) ball(of[k], at[k], bx, bz, minY, roof, parts, out, range);
        for (int k = 0; k < count; k++) if (of[k][at[k] + 6] > DRY) pool(of[k], at[k], bx, bz, minY, roof, parts, out, range);
        for (int k = 0; k < count; k++) {
            float kind = of[k][at[k] + 5];
            if (kind != BRIDGE && kind != LIP) ball(of[k], at[k], bx, bz, minY, kind == MOUTH || kind == SINK ? open : roof, parts, out, range);
        }
        float[] run = null;
        for (int k = 0; k < count; k++) if (of[k][at[k] + 5] == LIP) run = lip(of[k], at[k], bx, bz, run);
        if (run != null) run(run, bx, bz, minY, parts, out, range);
        if (rim != null) for (int k = 0; k < count; k++) if (of[k][at[k] + 5] == MOUTH || of[k][at[k] + 5] == SINK) rim(of[k], at[k], bx, bz, h, rim);
        return range[0] > range[1] ? null : range;
    }

    /** For each column how far it lies from the middle of water that runs down here, how high that stands, and what it is. */
    private static float[] lip(float[] b, int q, int bx, int bz, float[] run) {
        if (q + N >= b.length || b[q + N + 5] != LIP) return run;
        double x = b[q], z = b[q + 2], dx = b[q + N] - x, dz = b[q + N + 2] - z, all = dx * dx + dz * dz;
        // (To the next slope of the same river there is no water between.)
        if (all > 9) return run;
        if (run == null) {
            run = new float[768];
            Arrays.fill(run, 0, 256, 1e9f);
        }
        boolean first = q < N || b[q - N + 5] != LIP, last = q + 2 * N >= b.length || b[q + 2 * N + 5] != LIP;
        for (int k = 0; k < 256; k++) {
            double px = bx + k % 16 + 0.5 - x, pz = bz + k / 16 + 0.5 - z, t = (px * dx + pz * dz) / all;
            // (Open at both ends, or its bank would close across the river.)
            if (t < 0 && first || t > 1 && last) continue;
            t = Math.clamp(t, 0, 1);
            double far = Math.hypot(px - t * dx, pz - t * dz);
            if (far >= run[k]) continue;
            run[k] = (float) far;
            run[256 + k] = (float) MathUtil.lerp(t, b[q + 1], b[q + N + 1]);
            run[512 + k] = b[q + 7];
        }
        return run;
    }

    /** The slope itself: water two blocks deep over rock, a bank on both sides, room above. */
    private void run(float[] run, int bx, int bz, int minY, java.util.List<int[]> keep, byte[] out, int[] range) {
        for (int k = 0; k < 256; k++) {
            if (run[k] > 5) continue;
            int x = bx + k % 16, z = bz + k / 16;
            double wide = 2.5 + 0.9 * rough.sample(x / 6.0 + 410, z / 6.0), high = run[256 + k];
            boolean water = run[k] < wide;
            if (!water && run[k] > wide + 1.6) continue;
            int top = (int) Math.ceil(water ? high - 0.12 : high + 0.6) - 1, at = (top - minY) * 256 + k;
            if (fluid(out[at]) || kept(keep, x, top, z)) continue;
            boolean pool = fluid(out[at - 256]);
            if (pool && !water) continue;
            if (!pool) for (int d = 1; d < 5 && !fluid(out[at - d * 256]); d++) out[at - d * 256] = !water || d > 1 ? KEPT : run[512 + k] == LAVA ? HOT_FALL : FALL;
            // (At its foot it is one with the pool.)
            out[at] = !water ? KEPT : pool ? AIR : (byte) ((run[512 + k] == LAVA ? HOT_RUN : RUN) + Math.clamp(Math.round((high - top) * 8), 1, 7));
            for (int d = 1; d < (water ? 5 : 4); d++) if (out[at + d * 256] == ROCK || out[at + d * 256] == KEPT) out[at + d * 256] = AIR;
            range[0] = Math.min(range[0], top - 4);
            range[1] = Math.max(range[1], top + 4);
        }
    }

    private static boolean fluid(byte what) {
        return what == WATER || what == LAVA;
    }

    private static void rim(float[] b, int q, int bx, int bz, double[] h, float[] rim) {
        // (Of a hole in level ground only a narrow and broken edge is bare.)
        double r = b[q + 3] + 6, less = b[q + 5] == SINK ? 2.4 : 0;
        if (b[q] + r < bx || b[q] - r > bx + 16 || b[q + 2] + r < bz || b[q + 2] - r > bz + 16) return;
        for (int k = 0; k < 256; k++) {
            double dx = bx + k % 16 + 0.5 - b[q], dz = bz + k / 16 + 0.5 - b[q + 2], dy = Math.max(0, Math.abs(h[(k / 16 + 1) * 18 + k % 16 + 1] - b[q + 1]) - b[q + 4]);
            rim[k] = (float) Math.min(rim[k], Math.max(0, 1 + less + Math.sqrt(dx * dx + dz * dz + dy * dy) - b[q + 3]));
        }
    }

    private static boolean kept(java.util.List<int[]> keep, int x, int y, int z) {
        for (int[] b : keep) if (x >= b[0] && x <= b[3] && y >= b[1] && y <= b[4] && z >= b[2] && z <= b[5]) return true;
        return false;
    }

    /** How far out a cell lies in a ball: 1 at its wall. Round above, below a hollow that is a little flatter. */
    private static double inside(float[] b, int q, double x, double y, double z) {
        double dx = (x - b[q]) / b[q + 3], dy = (y - b[q + 1]) / b[q + 4], dz = (z - b[q + 2]) / b[q + 3], yy = dy * dy;
        return dx * dx + dz * dz + (dy > 0 ? yy : -yy * dy);
    }

    /** Farther out than this no wall reaches, however uneven. */
    private static final double OUT = 1.53;

    /**
     * A way in through a wall: a cleft that leans and closes upwards, or a low shelter under a broken roof, never wider than
     * the ball. (Plain balls in a row looked like a hole from a drill.) Its floor is that of the ball.
     */
    private double gap(float[] b, int q, double x, double y, double z, double flat) {
        double v = (y - b[q + 1]) / b[q + 4];
        if (v <= 0) return inside(b, q, x, y, z);
        if (b[q + 4] > b[q + 3]) {
            double w = 1 - 0.45 * Math.min(1, v), dx = (x - b[q] - 0.2 * v * b[q + 4]) / b[q + 3], dz = (z - b[q + 2] + 0.2 * v * b[q + 4]) / b[q + 3];
            flat = (dx * dx + dz * dz) / (w * w);
        } else if (v > 0.62 + 0.18 * rough.sample(x / 6 + 700, z / 6)) return 9;
        return (flat + v * v) * (1 + 0.45 * Math.min(1, 2 * v) * Math.max(0, rough.sample(x / 4 + y / 5, z / 4 - y / 5 + 750)));
    }

    /** The same for every kind of ball. {@code flat}: how far out it lies on the map alone. */
    private double shape(float[] b, int q, double x, double y, double z, double flat) {
        int kind = (int) b[q + 5];
        if (kind == STREAM && y - 0.5 <= b[q + 6]) return Math.max(inside(b, q, x, y, z), flat * (2 + 0.9 * rough.sample(x / 14 + 150, z / 14)));
        if (kind == SINK) {
            // (Broader below than at its mouth.)
            double v = (y - b[q + 1]) / b[q + 4], w = 0.8 + 0.32 * rough.sample(x / 12 + 900, z / 12 + 0.03 * y) + 0.16 * MathUtil.smoothstep(0.7, -0.2, v);
            return v > 1 || y < b[q + 1] - b[q + 4] + 3 * flat ? 9 : flat / (w * w);
        }
        if (kind == MOUTH && b[q + 8] == 1) return gap(b, q, x, y, z, flat);
        if (kind < GORGE || kind > BELL) return inside(b, q, x, y, z);
        double v = (y - b[q + 1]) / b[q + 4], r = b[q + 3];
        if (flat > (kind == SHAFT ? 2.4 : 1.5) || v > 1 || v < -1) return 9;
        switch (kind) {
            case GORGE -> {
                // (A bed that rises to the walls; ledges where the wall steps back; closed by a vault.)
                double bed = b[q + 1] - b[q + 4] + 3 * flat + Math.max(0, 3.4 * rough.sample(x / 19 + 300, z / 19) + 0.6);
                if (y < bed) return 9;
                double s = (y + 6 * rough.sample(x / 45 + 400, z / 45)) / 11, w = 0.58 + 0.34 * MathUtil.smoothstep(-1, 0.3, v) + 0.3 * (0.5 - (s - Math.floor(s)));
                if (v > 0.5) w *= Math.sqrt(1 - 4 * (v - 0.5) * (v - 0.5));
                return w < 0.05 ? 9 : flat / (w * w);
            }
            case SHAFT -> {
                // (A chasm that leans to and fro, now wide, now narrow; fallen stones lie at its foot.)
                double id = b[q + 8] % 977, dx = x - b[q] - 3.2 * rough.sample(y / 17, id), dz = z - b[q + 2] - 3.2 * rough.sample(y / 17, id + 40);
                double turn = Math.PI * Hash.unit(Hash.mix((long) b[q + 8])), u = dx * Math.cos(turn) + dz * Math.sin(turn), w = dz * Math.cos(turn) - dx * Math.sin(turn);
                double wide = r * (0.82 + 0.28 * rough.sample(y / 13 + 90, id)), far = u * u / (wide * wide * 1.35) + w * w / (wide * wide * 0.7);
                if (y < b[q + 1] - b[q + 4] + 5.5 * far * (0.6 + 0.6 * rough.sample(x / 7 + 800, z / 7)) || shelf(b, q, x, y, z, Math.sqrt(far))) return 9;
                return v > 0.6 ? far / Math.max(0.001, 1 - (v - 0.6) * (v - 0.6) / 0.16) : far;
            }
            case PILLARS -> {
                double px = x / 12, pz = z / 12;
                long h = Hash.cell(seed ^ 0x911AL, (int) Math.floor(px), (int) Math.floor(pz));
                double u = Hash.unit(Hash.mix(h)), dx = x - (Math.floor(px) + 0.34 + 0.32 * Hash.unit(Hash.mix(h + 1))) * 12, dz = z - (Math.floor(pz) + 0.34 + 0.32 * Hash.unit(Hash.mix(h + 2))) * 12;
                double thick = (1.3 + 1.3 * u) * (1 + 0.55 * v * v), broken = Hash.unit(Hash.mix(h + 3));
                if (b[q + 4] > 8.7 && broken < 0.55) {
                    // (In high halls many do not reach through: one stands, one hangs over it.)
                    double low = -0.8 + 1.5 * broken, up = low + 0.35 + broken;
                    if (v > low && v < up) thick = 0;
                    else thick *= Math.sqrt(v <= low ? (low - v) / (low + 1) : (v - up) / Math.max(0.05, 1 - up));
                }
                if (u > 0.2 && dx * dx + dz * dz < thick * thick) return 9;
                return flat + Math.abs(v * v * v) * (v > 0 ? 1 : 1.4);
            }
            default -> {
                if (v < -0.04 + 0.05 * rough.sample(x / 9 + 500, z / 9)) return 9;
                double w = 1 - 0.3 * MathUtil.smoothstep(0.05, 0.6, v);
                if (v > 0.55) w *= Math.sqrt(Math.max(0, 1 - (v - 0.55) * (v - 0.55) / 0.2025));
                return w < 0.05 ? 9 : flat / (w * w);
            }
        }
    }

    /** Broken shelves on the wall of a shaft: short, each at its own height and of its own depth, never one above the other in a row. */
    private boolean shelf(float[] b, int q, double x, double y, double z, double out) {
        int n = (int) Math.floor((y - 1) / 8);
        long h = Hash.cell(seed ^ 0x5E1FL, n, (int) b[q + 8]);
        double low = n * 8 + 1 + 5 * Hash.unit(Hash.mix(h)), thick = 1 + 1.8 * Hash.unit(Hash.mix(h + 1)), span = 0.16 + 0.26 * Hash.unit(Hash.mix(h + 2));
        if (y < low || y > low + thick || Hash.unit(Hash.mix(h + 3)) < 0.2) return false;
        double turn = Math.atan2(z - b[q + 2], x - b[q]) / (2 * Math.PI) - Hash.unit(Hash.mix(h + 4)), t = (turn - Math.floor(turn)) / span;
        return t < 1 && out > 1 - (0.2 + 0.45 * Hash.unit(Hash.mix(h + 5))) * Math.sqrt(4 * t * (1 - t)) * (1 + 0.5 * rough.sample(x / 5 + 700, z / 5 + 0.2 * y));
    }

    /** The water or lava in a room, and the rock that holds it: a cave that comes by may not let it out. */
    private void pool(float[] b, int q, int bx, int bz, int minY, int[] roof, java.util.List<int[]> keep, byte[] out, int[] range) {
        float level = b[q + 6], r = b[q + 3] * (b[q + 5] == SHAFT ? 1.6f : 1.3f) + 2, id = b[q + 8];
        if (b[q] + r < bx || b[q] - r > bx + 16 || b[q + 2] + r < bz || b[q + 2] - r > bz + 16) return;
        int y0 = Math.max(minY + 5, (int) Math.floor(b[q + 1] - b[q + 4] * (b[q + 5] == ROOM ? 1.2 : 1) - 2)), y1 = (int) level;
        for (int lz = Math.max(0, (int) Math.floor(b[q + 2] - r) - bz); lz <= Math.min(15, (int) Math.ceil(b[q + 2] + r) - bz); lz++) {
            for (int lx = Math.max(0, (int) Math.floor(b[q] - r) - bx); lx <= Math.min(15, (int) Math.ceil(b[q] + r) - bx); lx++) {
                for (int y = y0; y <= y1; y++) {
                    int at = (y - minY) * 256 + lz * 16 + lx;
                    if (out[at] == WATER || out[at] == LAVA) continue;
                    double in = least(b, q, id, bx + lx + 0.5, y + 0.5, bz + lz + 0.5);
                    // (A ragged shore: as a circle a pool looks like a coin.)
                    if (in < 0.92 && in > 0.4) in *= 1 + 0.6 * Math.max(0, 0.25 + rough.sample((bx + lx) / 7.0 + 510, (bz + lz) / 7.0));
                    if (in < 0.92 && y <= roof[lz * 16 + lx] && !kept(keep, bx + lx, y, bz + lz)) {
                        out[at] = (byte) b[q + 7];
                        range[0] = Math.min(range[0], y);
                        range[1] = Math.max(range[1], y);
                    } else {
                        out[at] = KEPT;
                        range[0] = Math.min(range[0], y);
                        range[1] = Math.max(range[1], y);
                    }
                }
            }
        }
    }

    /** The same for a whole room of several balls, which follow each other. */
    private double least(float[] b, int q, float id, double x, double y, double z) {
        // (In a long chain only those near by can matter.)
        int last = Math.min(b.length, q + 8 * N);
        for (int k = 0; k < 8 && q >= N && b[q - N + 8] == id; k++) q -= N;
        double least = 1e9;
        for (; q < last && b[q + 8] == id; q += N) {
            double dx = (x - b[q]) / b[q + 3], dz = (z - b[q + 2]) / b[q + 3], flat = dx * dx + dz * dz;
            if (flat < 2.4) least = Math.min(least, shape(b, q, x, y, z, flat));
        }
        return least;
    }

    private void ball(float[] b, int q, int bx, int bz, int minY, int[] roof, java.util.List<int[]> keep, byte[] out, int[] range) {
        float r = b[q + 3] * (b[q + 5] == SHAFT ? 1.6f : 1.35f), t = b[q + 4] * 1.25f;
        if (b[q] + r < bx || b[q] - r > bx + 16 || b[q + 2] + r < bz || b[q + 2] - r > bz + 16) return;
        int y0 = Math.max(minY + 5, (int) Math.floor(b[q + 1] - t)), y1 = (int) Math.ceil(b[q + 1] + t);
        for (int lz = Math.max(0, (int) Math.floor(b[q + 2] - r) - bz); lz <= Math.min(15, (int) Math.ceil(b[q + 2] + r) - bz); lz++) {
            for (int lx = Math.max(0, (int) Math.floor(b[q] - r) - bx); lx <= Math.min(15, (int) Math.ceil(b[q] + r) - bx); lx++) {
                double x = bx + lx + 0.5, z = bz + lz + 0.5, dx = (x - b[q]) / b[q + 3], dz = (z - b[q + 2]) / b[q + 3], flat = dx * dx + dz * dz;
                if (flat > (b[q + 5] == SHAFT ? 2.4 : 1.8)) continue;
                int least = y0, most = Math.min(y1, roof[lz * 16 + lx]);
                boolean round = b[q + 5] < GORGE || b[q + 5] > BELL && b[q + 5] != SINK;
                if (round) {
                    // (Out of reach even where the wall is hollowed out most.)
                    if (flat > OUT) continue;
                    least = Math.max(least, (int) Math.floor(b[q + 1] - b[q + 4] * Math.cbrt(OUT - flat)) - 1);
                    most = Math.min(most, (int) Math.ceil(b[q + 1] + b[q + 4] * Math.sqrt(OUT - flat)) + 1);
                }
                double pillar = 9;
                // (Asked once for a column: most have no building near.)
                boolean held = false;
                for (int[] k : keep) held |= bx + lx >= k[0] && bx + lx <= k[3] && bz + lz >= k[2] && bz + lz <= k[5];
                for (int y = least; y <= most; y++) {
                    int at = (y - minY) * 256 + lz * 16 + lx;
                    if (out[at] != ROCK) continue;
                    double in = shape(b, q, x, y + 0.5, z, flat);
                    if (in > OUT) continue;
                    // (Uneven walls; the noise, which stays within 1, is asked only where it can decide.)
                    if (in > 0.74) {
                        double most1 = 1 + 0.14 * rough.sample(x / 11 + 0.09 * y, z / 11 - 0.08 * y);
                        if (in * (most1 - 0.202) > 1 || in * (most1 + 0.202) > 1 && in * (most1 + 0.2 * rough.sample(x / 17 - 0.08 * y + 60, z / 17 + 0.07 * y)) > 1) continue;
                    }
                    // (Pillars that were left standing in the large dry rooms, broader at their ends.)
                    if (pillar == 9) pillar = b[q + 5] == ROOM && b[q + 3] > 7 && b[q + 6] <= DRY ? rough.sample(x / 8 + 200, z / 8) : -9;
                    if (pillar > 0.6 - 0.12 * Math.abs(y + 0.5 - b[q + 1]) / b[q + 4]) continue;
                    if (held && kept(keep, bx + lx, y, bz + lz)) continue;
                    out[at] = b[q + 5] == BRIDGE ? KEPT : y <= minY + 9 ? LAVA : b[q + 5] == GEMS ? CRYSTAL : AIR;
                    range[0] = Math.min(range[0], y);
                    range[1] = Math.max(range[1], y);
                }
            }
        }
    }
}
