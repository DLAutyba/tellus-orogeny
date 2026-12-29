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
    private static final int WAY = 0, ROOM = 1, MOUTH = 2, GORGE = 3, SHAFT = 4, PILLARS = 5, BELL = 6, GEMS = 7, BRIDGE = 8;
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
        if (y < -12 && v > 0.5 - 0.1 * MathUtil.smoothstep(-20, -90, y)) return DARK;
        if (u > 0.42 - 0.34 * (damp - 0.4) && y > -90) return LUSH;
        return u < -0.48 ? DRIPSTONE : PLAIN;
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
        if (!wet && y < DEEP && kind < 0.055) {
            p[3] = 15 + 17 * size * size;
            p[4] = Math.min(18, p[3] * (0.5 + 0.3 * Hash.unit(Hash.mix(h + 7))));
        } else if (kind < (wet ? 0.1 : 0.34)) {
            p[3] = 4.5 + 5 * size;
            p[4] = Math.max(3, p[3] * (0.55 + 0.35 * Hash.unit(Hash.mix(h + 7))));
        }
        // (No hall may come near the water above, nor out of the ground, nor into one of the great places.)
        if (p[3] > 0 && (y + p[4] + 2 > most || great(Math.floorDiv((int) x, GREAT), Math.floorDiv((int) z, GREAT), c).near(x, y, z))) p[3] = p[4] = 0;
        if (p[4] > 3) {
            double pool = Hash.unit(Hash.mix(h + 8));
            boolean hot = land(i, j, c).volcano > 0.35;
            if (pool < (hot ? 0.7 : y < DEEP ? 0.52 : 0.4)) {
                p[5] = Math.floor(y - Math.max(1.9, 0.5 * p[4]));
                p[6] = hot && pool < 0.55 || y < DEEP && pool < 0.32 ? LAVA : WATER;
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
        double id = (h & 0xffff) + 1;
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
        double kind = Hash.unit(Hash.mix(h + 1)), rx, ry;
        double u2 = Hash.unit(Hash.mix(h + 2)), u3 = Hash.unit(Hash.mix(h + 3));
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
        double swing = Math.min(16, 0.24 * len) * (kind >= 0.3 && kind < 0.62 ? 1.25 : 0.95), f1 = 46 + 34 * Hash.unit(Hash.mix(h + 4)), f2 = 12 + 8 * Hash.unit(Hash.mix(h + 5));
        double a1 = 2 * Hash.unit(Hash.mix(h + 6)) - 1, ph = 900 * Hash.unit(Hash.mix(h + 8));
        double nx = -dz / len, nz = dx / len, step = Math.max(1, 0.6 * rx);
        // (Level inside a room: a way that went down at once cut a hole into its floor.)
        double from = Math.min(0.4, (p[3] + 1.5) / len), to = Math.max(0.6, 1 - (q[3] + 1.5) / len);
        int n = (int) Math.ceil(whole * 1.35 / step);
        for (int k = 0; k <= n; k++) {
            double t = (double) k / n, ends = Math.sin(Math.PI * t);
            double at = t * whole, off = swing * Math.min(1, 1.6 * ends) * (0.6 * a1 + 1.3 * bend.sample(at / f1, ph) + 0.22 * bend.sample(at / f2, ph + 70));
            double x = p[0] + t * dx + off * nx, z = p[2] + t * dz + off * nz;
            double y = p[1] + dy * MathUtil.smoothstep(from, to, t) + 1.6 * ends * Math.sin(9 * t + ph);
            double size = 1 + 0.32 * bend.sample(x / 26 + 0.05 * y, z / 26 - 0.05 * y);
            squeeze(out, x, y, z, rx * size, ry * (1 + 0.3 * bend.sample(at / 31, ph + 140)), c);
        }
    }

    /** A ball of a way; it gets small and ends where it comes near the ground or the water above. */
    private void squeeze(Balls out, double x, double y, double z, double rx, double ry, TerrainEngine.Column c) {
        double room = most(x, z, c) - y - ry, f = MathUtil.smoothstep(-3, 4, room);
        if (f < 0.35 || y - ry < bottom + 5) return;
        out.add(x, y, z, Math.max(1.1, rx * f), Math.max(1.3, ry * f), WAY, DRY, 0, 0);
    }

    // ---- great places

    /** What a great place is, for {@link #greats}. */
    public static final String[] GREATS = {"gorge", "shaft", "pillars", "bells", "flooded", "gems"};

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
        int kind = u < 0.38 ? 0 : u < 0.54 ? 1 : u < 0.7 ? 2 : u < 0.83 ? 3 : u < 0.91 ? 4 : 5;
        double half = 0, wide, high, top = 60;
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
            default -> {
                wide = 7 + 3 * size;
                high = 6 + 2 * tall;
                top = -18;
            }
        }
        double ax = Math.cos(turn), az = Math.sin(turn);
        double x = (i + 0.5) * GREAT + 60 * (Hash.unit(Hash.mix(h + 6)) - 0.5), z = (j + 0.5) * GREAT + 60 * (Hash.unit(Hash.mix(h + 7)) - 0.5), most = 1e9;
        for (int k = -6; k <= 6; k++) {
            for (int side = -1; side <= 1; side++) {
                double px = x + (half + wide) * k / 6 * ax - side * wide * az, pz = z + (half + wide) * k / 6 * az + side * wide * ax;
                if (underWater(px, pz, c)) return NO_GREAT;
                most = Math.min(most, most(px, pz, c));
            }
        }
        double low = bottom + high + 11, up = Math.min(top, most - high - 9);
        if (up < low) return NO_GREAT;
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
        boolean hot = g.kind >= 0 && land(Math.floorDiv((int) g.x, CELL), Math.floorDiv((int) g.z, CELL), c).volcano > 0.35;
        double fluid = hot || g.y - g.high < DEEP && wet < 0.45 ? LAVA : WATER, base = Math.floor(g.y - g.high);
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

    /** Ways from a great place to the nearest places of the net, from both its ends if it is long. */
    private void links(Balls out, Great g, long h, TerrainEngine.Column c) {
        for (int k = 0; k < 4; k++) {
            double end = (k % 2 == 0 ? -0.8 : 0.8) * g.half, sx = g.x + end * g.ax, sz = g.z + end * g.az, sy = g.kind == 4 ? g.y + 0.55 * g.high : g.kind == 3 ? g.y - g.high + 2 : g.kind == 0 || g.kind == 1 ? g.y + (k < 2 ? -0.75 : 0.2) * g.high : g.y - 0.3 * g.high;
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
            if (to != null && least < 120) way(out, new double[]{sx, sy, sz, g.kind == 0 || g.kind == 3 ? 6 : g.wide, 0, DRY, 0}, to, Hash.mix(h + 200 + k), c);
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
            if (way < open) out.add(x, y, z, rx * size * wide, ry * size * (pit ? 1 : 0.9 + 0.4 * MathUtil.smoothstep(16, 2, way)), MOUTH, DRY, 0, 0);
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
                if (p.balls.length > 0) out.add(new double[]{p.balls[0], p.balls[1], p.balls[2], p.balls[N * 6], p.balls[N * 6 + 2]});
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
     * {@code wet} the pools of water in the chunk and right beside it: x, level, z, half width of each. */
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
                if (wet != null && b[q + 6] > DRY && b[q + 7] == WATER) wet.add(new float[]{b[q], b[q + 6], b[q + 2], b[q + 3]});
            }
        }
        for (int k = 0; k < count; k++) if (of[k][at[k] + 5] == BRIDGE) ball(of[k], at[k], bx, bz, minY, roof, parts, out, range);
        for (int k = 0; k < count; k++) if (of[k][at[k] + 6] > DRY) pool(of[k], at[k], bx, bz, minY, roof, parts, out, range);
        for (int k = 0; k < count; k++) if (of[k][at[k] + 5] != BRIDGE) ball(of[k], at[k], bx, bz, minY, of[k][at[k] + 5] == MOUTH ? open : roof, parts, out, range);
        if (rim != null) for (int k = 0; k < count; k++) if (of[k][at[k] + 5] == MOUTH) rim(of[k], at[k], bx, bz, h, rim);
        return range[0] > range[1] ? null : range;
    }

    private static void rim(float[] b, int q, int bx, int bz, double[] h, float[] rim) {
        double r = b[q + 3] + 6;
        if (b[q] + r < bx || b[q] - r > bx + 16 || b[q + 2] + r < bz || b[q + 2] - r > bz + 16) return;
        for (int k = 0; k < 256; k++) {
            double dx = bx + k % 16 + 0.5 - b[q], dz = bz + k / 16 + 0.5 - b[q + 2], dy = Math.max(0, Math.abs(h[(k / 16 + 1) * 18 + k % 16 + 1] - b[q + 1]) - b[q + 4]);
            rim[k] = (float) Math.min(rim[k], Math.max(0, 1 + Math.sqrt(dx * dx + dz * dz + dy * dy) - b[q + 3]));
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

    /** The same for every kind of ball. {@code flat}: how far out it lies on the map alone. */
    private double shape(float[] b, int q, double x, double y, double z, double flat) {
        int kind = (int) b[q + 5];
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
                double thick = (1.3 + 1.3 * u) * (1 + 0.55 * v * v);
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
                boolean round = b[q + 5] < GORGE || b[q + 5] > BELL;
                if (round) {
                    // (Out of reach even where the wall is hollowed out most.)
                    if (flat > OUT) continue;
                    least = Math.max(least, (int) Math.floor(b[q + 1] - b[q + 4] * Math.cbrt(OUT - flat)) - 1);
                    most = Math.min(most, (int) Math.ceil(b[q + 1] + b[q + 4] * Math.sqrt(OUT - flat)) + 1);
                }
                double pillar = 9;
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
                    if (!keep.isEmpty() && kept(keep, bx + lx, y, bz + lz)) continue;
                    out[at] = b[q + 5] == BRIDGE ? KEPT : y <= minY + 9 ? LAVA : b[q + 5] == GEMS ? CRYSTAL : AIR;
                    range[0] = Math.min(range[0], y);
                    range[1] = Math.max(range[1], y);
                }
            }
        }
    }
}
