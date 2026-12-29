package dev.tellus.engine;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Rocky shores: on open coasts below steep country the land ends in a cliff, with capes, clefts, a shelf of rock at
 * its foot, stacks and arches in the water and caves the waves have cut. Behind the cliff the land falls gently to
 * what it was. By rivers, lakes and fjords there is none of it: there the valley runs out to the sea.
 */
final class SeaCliffs {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();

    /** At most one stack, and at most one cave, in each square of so many blocks. */
    private static final int STACK = 52, CAVE = 64, ROCK = 8;
    /** How far a stack, and a cave from its mouth, reaches. */
    private static final double WIDEST = 24, DEEPEST = 34;
    private static final int SEA = EngineSettings.SEA_LEVEL;
    private static final double[] NONE = {};

    private final long seed;
    private final TerrainEngine engine;
    private final Noise where, line, high, fine;
    private final ConcurrentHashMap<Long, double[]> stacks = new ConcurrentHashMap<>(), caves = new ConcurrentHashMap<>(), rocks = new ConcurrentHashMap<>();
    /** The land without hills and detail on a coarse grid: smoothed, it tells where the water's edge is and which way it runs. */
    private static final int STEP = 24, SIDE = 16;
    private final ConcurrentHashMap<Long, float[]> land = new ConcurrentHashMap<>();

    /** What belongs to a column: the tile it last used, and the last answer of {@link #look}. (By thread it kept every world alive that had been looked at.) */
    static final class Near {
        Object owner;
        final TerrainEngine.Column column = new TerrainEngine.Column();
        long key;
        float[] tile;
        double height, gx, gz;
    }

    SeaCliffs(long seed, TerrainEngine engine) {
        this.seed = seed;
        this.engine = engine;
        this.where = new Noise(Hash.derive(seed, 1));
        this.line = new Noise(Hash.derive(seed, 2));
        this.high = new Noise(Hash.derive(seed, 3));
        this.fine = new Noise(Hash.derive(seed, 4));
    }

    void release() {
        stacks.clear();
        caves.clear();
        rocks.clear();
        land.clear();
    }

    /** How much of a rocky coast it is here, 0..1, by the kind of country alone. */
    double much(double x, double z, double steep, double flats) {
        return MathUtil.smoothstep(0.02, 0.22, where.fbm(x, z, 1.0 / 1700, 2) + 0.3 * (steep - 0.45) - 0.35 * flats);
    }

    /** Blocks from the edge of the cliff inland (out at sea negative), where the coast itself lies {@code d} blocks away: with capes, coves and clefts. */
    private double edge(double x, double z, double d, double much) {
        double cleft = MathUtil.smoothstep(0.1, 0.02, Math.abs(line.sample(x / 74.0 + 31.7, z / 74.0 - 8.3)));
        return d + much * (46 * line.fbm(x, z, 1.0 / 190, 2) + 4 * fine.sample(x / 17.0, z / 17.0)
                - 15 * cleft * MathUtil.smoothstep(34, 8, Math.abs(d)));
    }

    private float land(int i, int j, Near n) {
        int ti = Math.floorDiv(i, SIDE), tj = Math.floorDiv(j, SIDE);
        long key = Hash.key(ti, tj);
        if (n.tile == null || n.key != key) {
            float[] t = land.get(key);
            if (t == null) {
                t = new float[SIDE * SIDE];
                for (int a = 0; a < SIDE; a++) {
                    for (int b = 0; b < SIDE; b++) t[a * SIDE + b] = (float) engine.bare((ti * SIDE + a) * STEP, (tj * SIDE + b) * STEP, n.column);
                }
                if (land.size() > 4096) land.clear();
                land.put(key, t);
            }
            n.tile = t;
            n.key = key;
        }
        return n.tile[(i - ti * SIDE) * SIDE + j - tj * SIDE];
    }

    /** The smoothed land at a place and how it rises. */
    private Near look(double x, double z, TerrainEngine.Column out) {
        Near n = out.shoreline;
        if (n == null) n = out.shoreline = new Near();
        if (n.owner != mark) {
            n.owner = mark;
            n.tile = null;
        }
        double px = x / STEP, pz = z / STEP;
        int ci = (int) Math.floor(px), cj = (int) Math.floor(pz);
        double u = px - ci, w = pz - cj, y = 0, gx = 0, gz = 0;
        for (int a = 0; a < 4; a++) {
            double wu = weight(a, u), lu = lean(a, u);
            for (int b = 0; b < 4; b++) {
                double v = land(ci + a - 1, cj + b - 1, n);
                y += v * wu * weight(b, w);
                gx += v * lu * weight(b, w);
                gz += v * wu * lean(b, w);
            }
        }
        n.height = y;
        n.gx = gx / STEP;
        n.gz = gz / STEP;
        return n;
    }

    /** Weights of a cubic spline, and how fast they change. */
    private static double weight(int a, double t) {
        return switch (a) {
            case 0 -> (1 - t) * (1 - t) * (1 - t) / 6;
            case 1 -> (3 * t * t * t - 6 * t * t + 4) / 6;
            case 2 -> (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6;
            default -> t * t * t / 6;
        };
    }

    private static double lean(int a, double t) {
        return switch (a) {
            case 0 -> -(1 - t) * (1 - t) / 2;
            case 1 -> (3 * t * t - 4 * t) / 2;
            case 2 -> (-3 * t * t + 2 * t + 1) / 2;
            default -> t * t / 2;
        };
    }

    /** Blocks from the water's edge inland, without capes and coves. */
    private static double away(Near n) {
        return (n.height - SEA + 0.5) / Math.max(Math.hypot(n.gx, n.gz), 0.03);
    }

    /** Height of the cliff above the sea. */
    private double height(double x, double z) {
        double usual = MathUtil.clamp(23 + 26 * high.fbm(x, z, 1.0 / 460, 2), 8, 46);
        // Here and there a stretch of really high ones.
        double great = MathUtil.smoothstep(0.2, 0.42, where.fbm(x + 9000, z - 4000, 1.0 / 1300, 2));
        return great == 0 ? usual : MathUtil.lerp(great, usual, MathUtil.clamp(62 + 18 * high.fbm(x, z, 1.0 / 460, 2), 54, 70));
    }

    /**
     * The ground with the cliffs. {@code much}: how much of them there is, see {@link #much}, less by rivers, lakes and fjords.
     * Where a cave or an arch goes through, its floor, water and roof go into the column like those of a river under a hill.
     */
    double shape(int x, int z, double ground, double much, TerrainEngine.Column out) {
        Near n = look(x, z, out);
        double d = away(n), bare = n.height;
        if (d < -120 || d > 330) return ground;
        d = edge(x, z, d, much);
        double tall = height(x, z) * much;
        double keep = MathUtil.smoothstep(0, 0.3, much);
        // The shelf the waves have cut: just under water, with knobs of rock, out to where the floor falls away.
        double shelf = SEA - 2.6 + 0.03 * Math.min(0, d) + MathUtil.smoothstep(-24, -9, d) * (1.5 * fine.sample(x / 8.5 + 9.1, z / 8.5) + 1.2 * fine.sample(x / 23.0, z / 23.0 - 4.4));
        shelf = Math.min(shelf, SEA - 1.6); // (Never dry: what stood out were strips of grass.)
        double low = MathUtil.lerp(MathUtil.smoothstep(0, 0.08, much) * MathUtil.smoothstep(-105, -60, d), ground, Math.min(ground, shelf)); // (From so far out: a cove goes up to sixty blocks into low land, and a bar of it stayed.)
        double y = low;
        if (d > -14 && d < 30) out.seaCliff = true;
        if (d > 0) {
            // Higher at the edge than behind, uneven on top.
            double back = MathUtil.smoothstep(270, 30, d) * MathUtil.smoothstep(SEA + 64, SEA + 14, bare);
            double top = Math.max(ground, SEA + 0.6 * keep) + tall * back * (1 + 0.1 * fine.sample(x / 31.0 - 7.7, z / 31.0));
            // The rim goes up and down, and water that ran over it has cut notches.
            double rim = MathUtil.smoothstep(110, 20, d) * MathUtil.smoothstep(9, 20, tall) * back;
            if (rim > 0) top += rim * (8 * line.sample(x / 52.0 + 3.3, z / 52.0 - 27.1)
                    - 5.5 * MathUtil.smoothstep(0.13, 0.03, Math.abs(fine.sample(x / 34.0 - 15.5, z / 34.0 + 2.9))) * MathUtil.smoothstep(16, 5, d));
            top = Math.max(top, Math.max(ground, SEA + 0.6 * keep));
            // The wall: some parts sheer, others in two or three steps.
            double run = 2 + 0.16 * tall * (1 + line.sample(x / 41.0, z / 41.0 + 17.7)), t = Math.min(1, d / run);
            double steps = 0.5 + 0.5 * line.sample(x / 63.0 - 12.1, z / 63.0);
            t = MathUtil.lerp(steps * MathUtil.smoothstep(8, 20, tall), t, (Math.floor(3 * t) + MathUtil.smoothstep(0.45, 1, 3 * t - Math.floor(3 * t))) / 3);
            y = MathUtil.lerp(t, low, top);
            // Its layers stand out like those of the walls in the mountains.
            double face = 0.9 * MathUtil.smoothstep(9, 16, tall * back) * MathUtil.smoothstep(run + 5, run + 1, d);
            if (face > 0.3 && out.face == 0) {
                out.face = face;
                out.plain = y;
                out.fold = Strata.fold(x, z);
                y = Strata.top(y, face, out.fold);
            }
        }
        if (d > -8 && d < 6 && tall > 9 && y < SEA + 3) out.seaRock = true;
        if (d < 1 && d > -16 && tall > 11) y = rocks(x, z, y, low, keep, out);
        if (d < 6 && d > -90) y = stack(x, z, y, low, keep, out);
        if (d > -10 && d < DEEPEST + 6 && y > SEA + 7) cave(x, z, y, out);
        return y;
    }

    // ---- stacks and arches

    private double stack(int x, int z, double y, double low, double keep, TerrainEngine.Column out) {
        int ci = Math.floorDiv(x, STACK), cj = Math.floorDiv(z, STACK);
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                double[] s = made(stacks, i, j, true, out);
                if (s.length == 0) continue;
                double dx = x - s[0], dz = z - s[1];
                if (dx * dx + dz * dz > WIDEST * WIDEST) continue;
                double u = dx * s[2] + dz * s[3], v = dz * s[2] - dx * s[3];
                double q = Math.hypot(u / s[4], v / s[5]) * (1 + 0.22 * fine.sample(x / 6.5 + 40.3, z / 6.5));
                if (q < 2) out.seaCliff = true;
                // (At the foot it is some blocks wider than above.)
                double foot = q * s[5] / (s[5] + 3.5);
                if (foot >= 1) continue;
                double top = s[6] * (1 - 0.18 * q) + 1.5 * fine.sample(x / 5.0, z / 5.0 + 60.6);
                double h = MathUtil.lerp(keep * Math.max(MathUtil.smoothstep(1, 0.62, q), 0.3 * MathUtil.smoothstep(1, 0.7, foot)), low, SEA + top);
                if (h <= y) continue;
                y = h;
                out.seaCliff = true;
                out.seaRock = y < SEA + 5 && q > 0.6;
                // The layers of the cliff it was cut from.
                double face = 0.9 * keep * MathUtil.smoothstep(7, 12, s[6]);
                if (face > 0.3 && s[7] == 0 && q > 0.3) {
                    out.face = face;
                    out.plain = y;
                    out.fold = Strata.fold(x, z);
                    y = Strata.top(y, face, out.fold);
                }
                if (s[7] > 0 && out.caveTop == 0) {
                    // The arch: a vault across the length of the rock.
                    double k = u / s[7];
                    if (k * k < 1) open(out, y, low, SEA + s[8] * Math.sqrt(1 - k * k), 3, Math.abs(v) < 2 ? 2 : 1);
                }
            }
        }
        return y;
    }

    // ---- blocks fallen from the wall

    private double rocks(int x, int z, double y, double low, double keep, TerrainEngine.Column out) {
        int ci = Math.floorDiv(x, ROCK), cj = Math.floorDiv(z, ROCK);
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                long key = Hash.key(i, j);
                double[] s = rocks.get(key);
                if (s == null) {
                    s = newRock(i, j, out);
                    if (rocks.size() > 32768) rocks.clear();
                    rocks.put(key, s);
                }
                if (s.length == 0) continue;
                double dx = x - s[0], dz = z - s[1], u = (dx * s[2] + dz * s[3]) / s[4], v = (dz * s[2] - dx * s[3]) / s[5];
                double q = Math.max(Math.abs(u), Math.abs(v)) * 0.6 + 0.4 * Math.hypot(u, v);
                if (q < 3) out.seaCliff = true;
                if (q >= 1) continue;
                double h = MathUtil.lerp(keep, low, SEA + s[6] + 0.9 * u - 0.8 * q * q);
                if (h <= y) continue;
                y = h;
                out.seaRock = true;
            }
        }
        return y;
    }

    /** A block 2 to 4 across, some blocks out from the wall, tilted; in heaps, with bare stretches between them. */
    private double[] newRock(int i, int j, TerrainEngine.Column out) {
        long h = Hash.mix(seed ^ Hash.mix(i * 0x9E3779B97F4A7C15L + j * 0xC2B2AE3D27D4EB4FL + 73));
        double x = (i + Hash.unit(Hash.mix(h + 1))) * ROCK, z = (j + Hash.unit(Hash.mix(h + 2))) * ROCK;
        if (Hash.unit(Hash.mix(h + 3)) > 0.5 + 1.5 * high.fbm(x - 3000, z + 900, 1.0 / 90, 2)) return NONE;
        double d = coast(x, z, new double[2], out);
        if (d > -3 || d < -11) return NONE;
        double turn = Math.PI * Hash.unit(Hash.mix(h + 4)), r = 1.1 + 1.3 * Hash.unit(Hash.mix(h + 5));
        return new double[]{x, z, Math.cos(turn), Math.sin(turn), r, r * (0.7 + 0.3 * Hash.unit(Hash.mix(h + 6))), -0.4 + 2.8 * Hash.unit(Hash.mix(h + 7))};
    }

    // ---- caves of the waves

    private void cave(int x, int z, double y, TerrainEngine.Column out) {
        int ci = Math.floorDiv(x, CAVE), cj = Math.floorDiv(z, CAVE);
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                double[] s = made(caves, i, j, false, out);
                if (s.length == 0 || out.caveTop != 0) continue;
                double dx = x - s[0], dz = z - s[1], u = dx * s[2] + dz * s[3];
                if (u < -12 || u > s[4]) continue;
                double t = Math.max(0, u / s[4]);
                double v = dz * s[2] - dx * s[3] + 3 * t * line.sample(u / 11.0 + s[0], s[1]);
                double wide = s[5] * (1 - 0.6 * t * t) * (1 + 0.25 * fine.sample(x / 5.5, z / 5.5 - 21.9)), k = v / wide;
                if (k * k >= 1) continue;
                // Its floor comes up out of the water towards the end, the roof comes down.
                open(out, y, SEA - 3.4 + 4 * MathUtil.smoothstep(0.45, 0.95, t), SEA + (s[6] * (1 - 0.55 * t)) * Math.sqrt(1 - k * k), 4, (int) Math.max(1, Math.min(20, u + 1)));
            }
        }
    }

    /** Writes a hollow into the column when enough rock stays above it. */
    private static void open(TerrainEngine.Column out, double y, double floor, double roof, int cover, int in) {
        int top = (int) Math.floor(roof), bottom = (int) Math.floor(floor);
        if (top > y - cover || top < SEA + 1 || top < bottom + 2) return;
        out.caveFloor = bottom;
        out.caveWater = Math.max(bottom, SEA - 1);
        out.caveTop = top;
        out.caveSlide = 8;
        out.caveSoil = (byte) (bottom >= SEA - 1 ? Surface.GRAVEL : Surface.STONE);
        out.caveIn = (byte) in;
    }

    // ---- where they are

    /** The stack or the cave of a square, or nothing. Worked out from the coast alone, so that every column knows the same. */
    private double[] made(ConcurrentHashMap<Long, double[]> all, int i, int j, boolean stack, TerrainEngine.Column out) {
        long key = Hash.key(i, j);
        double[] s = all.get(key);
        if (s == null) {
            s = stack ? newStack(i, j, out) : newCave(i, j, out);
            if (all.size() > 16384) all.clear();
            all.put(key, s);
        }
        return s;
    }

    /** Distance from the edge at a point, and into {@code way} the direction inland. */
    private double coast(double x, double z, double[] way, TerrainEngine.Column out) {
        Near n = look(x, z, out);
        double g = Math.max(Math.hypot(n.gx, n.gz), 1e-9);
        way[0] = n.gx / g;
        way[1] = n.gz / g;
        return edge(x, z, away(n), 1);
    }

    private double[] newStack(int i, int j, TerrainEngine.Column out) {
        long h = Hash.mix(seed ^ Hash.mix(i * 0x9E3779B97F4A7C15L + j * 0xC2B2AE3D27D4EB4FL + 71));
        // (They stand in groups off some capes; long stretches have none.)
        double x = (i + Hash.unit(Hash.mix(h + 1))) * STACK, z = (j + Hash.unit(Hash.mix(h + 2))) * STACK;
        if (Hash.unit(Hash.mix(h + 3)) > 0.25 + 1.1 * high.fbm(x + 5000, z, 1.0 / 380, 2)) return NONE;
        double[] way = new double[2];
        double d = coast(x, z, way, out);
        if (d > -9 || d < -64) return NONE;
        boolean arch = Hash.unit(Hash.mix(h + 4)) < 0.28 && d > -40;
        double r = 3.6 + 4.6 * Hash.unit(Hash.mix(h + 5)), tall = height(x, z) * (0.5 + 0.6 * Hash.unit(Hash.mix(h + 6))) * MathUtil.lerp(MathUtil.smoothstep(-30, -64, d), 1, 0.6);
        // (An arch points out to sea like the cape it was.)
        if (arch) {
            tall = Math.max(tall, 13);
            return new double[]{x, z, way[0], way[1], 12 + 3 * Hash.unit(Hash.mix(h + 7)), 4.6 + 1.6 * Hash.unit(Hash.mix(h + 8)), Math.min(tall, 24), 4.2, Math.min(tall, 24) * 0.55};
        }
        return new double[]{x, z, way[0], way[1], r * (1 + 0.5 * Hash.unit(Hash.mix(h + 7))), r, Math.max(4, Math.min(tall, 4.2 * r)), 0, 0};
    }

    private double[] newCave(int i, int j, TerrainEngine.Column out) {
        long h = Hash.mix(seed ^ Hash.mix(i * 0x9E3779B97F4A7C15L + j * 0xC2B2AE3D27D4EB4FL + 72));
        if (Hash.unit(Hash.mix(h)) > 0.6) return NONE;
        double[] way = new double[2];
        for (int q = 0; q < 6; q++) {
            double x = (i + Hash.unit(Hash.mix(h + 1 + 2 * q))) * CAVE, z = (j + Hash.unit(Hash.mix(h + 2 + 2 * q))) * CAVE, d = coast(x, z, way, out);
            // From where the search fell on the shore to the foot of the wall.
            if (Math.abs(d) > 9) continue;
            return new double[]{x - d * way[0], z - d * way[1], way[0], way[1], 12 + (DEEPEST - 12) * Hash.unit(Hash.mix(h + 31)), 3.6 + 2.8 * Hash.unit(Hash.mix(h + 32)), 6.5 + 5.5 * Hash.unit(Hash.mix(h + 33))};
        }
        return NONE;
    }
}
