package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The big shapes of the sea floor: a shelf with an edge, a slope that canyons cut, plains of mud, hills, chains of ridges,
 * seamounts with round or flat tops, and now and then a trench. Before it more than half of the sea was one even floor.
 */
final class SeaFloor {
    private static final int SEA = EngineSettings.SEA_LEVEL;
    /** Side of a square with at most one seamount, and how far one reaches at most. */
    private static final int CELL = 1300, WIDE = 640;
    /** No mountain of the sea comes nearer to the surface than this. */
    private static final double UNDER = 9;
    /** The shelf bends the heights between these two. */
    private static final double SHELF = 48, FOOT = -14;

    private final long seed;
    private final Noise broad, fine;
    private final Macro macro;

    SeaFloor(long seed, Macro macro) {
        this.seed = seed;
        this.broad = new Noise(Hash.derive(seed, 1));
        this.fine = new Noise(Hash.derive(seed, 2));
        this.macro = macro;
    }

    /** How level the floor is here, 0 hills and rock .. 1 a plain of mud. */
    double plain(double x, double z) {
        return MathUtil.smoothstep(-0.02, 0.3, broad.fbm(x - 5200, z + 8100, 1.0 / 3100, 2));
    }

    /** The floor at (x, z) where it would lie at y without this; c is the continentalness. */
    double at(int x, int z, double y, double c) {
        double far = MathUtil.smoothstep(-0.03, -0.1, c);
        if (far <= 0 || y >= SHELF) return y;
        double g = y;
        if (y > FOOT) {
            // Out to its edge the shelf hardly sinks, then it goes down steeply; in some places it is broad, in others the slope begins by the coast.
            double t = (SHELF - y) / (SHELF - FOOT), edge = 0.36 + 0.42 * broad.fbm(x + 900, z - 400, 1.0 / 1700, 2) + 0.05 * fine.sample(x / 140.0, z / 140.0);
            edge = MathUtil.clamp(edge, 0.12, 0.66);
            double fall = MathUtil.smoothstep(edge, edge + 0.3, t);
            g = SHELF - (SHELF - FOOT) * MathUtil.lerp(fall, 0.26 * Math.min(1, t / edge), 1);
            // (Down to the foot of the slope at most, so that they open onto the plain: deeper ones ended as closed pits.)
            g -= (g - FOOT) * MathUtil.smoothstep(0, 0.16, t) * canyon(x, z);
        }
        double deep = MathUtil.smoothstep(14, -16, g);
        if (deep > 0) {
            double plain = plain(x, z), rough = 1 - plain;
            g += deep * (17 * broad.fbm(x + 3300, z + 700, 1.0 / 1500, 2) + rough * 11 * fine.fbm(x, z, 1.0 / 330, 3));
            g += deep * ridges(x, z) * (1 - 0.6 * plain);
            g -= deep * trench(x, z);
            g = mounts(x, z, g, deep);
        }
        g = MathUtil.lerp(far, y, g);
        return Math.min(g, Math.max(y, SEA - UNDER));
    }

    /** Chains of ridges beside each other, along belts a few thousand blocks long; between the belts none. */
    private double ridges(double x, double z) {
        double belt = MathUtil.smoothstep(0.34, 0.06, Math.abs(broad.sample(x / 4300.0 + 17.3, z / 4300.0 - 9.1)));
        if (belt <= 0) return 0;
        double r = broad.ridged(x - 7400 + 60 * fine.sample(x / 300.0, z / 300.0), z + 2600, 1.0 / 1050, 2);
        return belt * 50 * r * Math.sqrt(Math.max(0, r));
    }

    /** Long and narrow deeps, rare. */
    private double trench(double x, double z) {
        double where = MathUtil.smoothstep(0.3, 0.62, broad.sample(x / 6100.0 - 41.7, z / 6100.0 + 23.9));
        if (where <= 0) return 0;
        double line = Math.abs(broad.sample(x / 3700.0 + 63.2, z / 3700.0 + 5.5) + 0.05 * fine.sample(x / 520.0 + 9.4, z / 520.0) + 0.012 * fine.sample(x / 130.0, z / 130.0 - 7.7));
        // (Gentle shoulders and a narrow bottom, here broader and there tighter.)
        double wide = 0.11 + 0.06 * fine.sample(x / 900.0 - 4.4, z / 900.0 + 8.2), in = MathUtil.clamp(1 - line / wide, 0, 1);
        return where * 56 * in * in * (3 - 2 * in) * (0.75 + 0.35 * fine.sample(x / 700.0 + 2.9, z / 700.0));
    }

    /** Side of a square with at most one canyon, steps of one and their length, and the squares that remember which are near. */
    private static final int HEAD = 520, STEPS = 24, STEP = 44, NEAR = 256;
    private static final double[][][] NONE = new double[0][][];
    private final ConcurrentHashMap<Long, double[][]> lines = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, double[][][]> squares = new ConcurrentHashMap<>();
    private static final double[][] NO_LINE = new double[0][];

    void release() {
        lines.clear();
        squares.clear();
    }

    /** How deep a canyon is cut here, 0..1 of the way down to the foot of the slope. */
    private double canyon(double x, double z) {
        double most = 0;
        for (double[][] l : near((int) x, (int) z)) {
            for (int k = 0; k + 1 < l[0].length; k++) {
                double vx = l[0][k + 1] - l[0][k], vz = l[1][k + 1] - l[1][k], dx = x - l[0][k], dz = z - l[1][k];
                double t = MathUtil.clamp((dx * vx + dz * vz) / (vx * vx + vz * vz), 0, 1), d = Math.hypot(dx - t * vx, dz - t * vz), along = k + t;
                double half = (26 + 6 * Math.min(along, 9)) * (1 + 0.28 * fine.sample(x / 46.0 + 5.7, z / 46.0 - 19.2));
                if (d >= half) continue;
                most = Math.max(most, 0.85 * MathUtil.smoothstep(0, 2.4, along) * MathUtil.smoothstep(half, 0.12 * half, d));
            }
        }
        return most;
    }

    private double[][][] near(int x, int z) {
        int i = Math.floorDiv(x, NEAR), j = Math.floorDiv(z, NEAR);
        long key = (long) i << 32 | j & 0xffffffffL;
        double[][][] found = squares.get(key);
        if (found != null) return found;
        double x0 = i * (double) NEAR - 125, z0 = j * (double) NEAR - 125, x1 = x0 + NEAR + 250, z1 = z0 + NEAR + 250;
        int far = STEPS * STEP;
        List<double[][]> all = new ArrayList<>();
        for (int a = Math.floorDiv((int) x0 - far, HEAD); a <= Math.floorDiv((int) x1 + far, HEAD); a++) {
            for (int b = Math.floorDiv((int) z0 - far, HEAD); b <= Math.floorDiv((int) z1 + far, HEAD); b++) {
                double[][] l = line(a, b);
                if (l == NO_LINE) continue;
                boolean in = false;
                for (int k = 0; k < l[0].length && !in; k++) in = l[0][k] >= x0 - STEP && l[0][k] <= x1 + STEP && l[1][k] >= z0 - STEP && l[1][k] <= z1 + STEP;
                if (in) all.add(l);
            }
        }
        if (squares.size() > 16384) squares.clear();
        found = all.isEmpty() ? NONE : all.toArray(NONE);
        squares.put(key, found);
        return found;
    }

    /** A canyon from the edge of the shelf down the slope, always away from the coast, with a little sway. */
    private double[][] line(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        double[][] l = lines.get(key);
        if (l != null) return l;
        if (lines.size() > 32768) lines.clear();
        l = trace(i, j);
        lines.put(key, l);
        return l;
    }

    private double[][] trace(int i, int j) {
        long h = Hash.mix(Hash.cell(seed, i, j) + 77);
        if (Hash.unit(h) > 0.62) return NO_LINE;
        Macro.Sample m = new Macro.Sample();
        double x = 0, z = 0, c = 1;
        for (int q = 0; q < 8 && (c > -0.08 || c < -0.16); q++) {
            x = (i + Hash.unit(Hash.mix(h + 1 + 2 * q))) * HEAD;
            z = (j + Hash.unit(Hash.mix(h + 2 + 2 * q))) * HEAD;
            c = macro.value(Macro.CONTINENT, x, z, m);
        }
        if (c > -0.08 || c < -0.16) return NO_LINE;
        double[][] l = new double[2][STEPS + 1];
        int n = 0;
        double px = 0, pz = 0;
        for (; n <= STEPS; n++) {
            l[0][n] = x;
            l[1][n] = z;
            double gx = macro.value(Macro.CONTINENT, x - 90, z, m) - macro.value(Macro.CONTINENT, x + 90, z, m);
            double gz = macro.value(Macro.CONTINENT, x, z - 90, m) - macro.value(Macro.CONTINENT, x, z + 90, m), g = Math.hypot(gx, gz);
            // (Only down the long slope of a coast, not from the flat top of a swell.)
            if (g < (n == 0 ? 0.045 : 0.012)) break;
            double sway = 0.75 * fine.sample(x / 260.0 + 8.8, z / 260.0 - 31.4), cos = Math.cos(sway), sin = Math.sin(sway), ux = (gx * cos - gz * sin) / g, uz = (gx * sin + gz * cos) / g;
            if (n > 0) {
                ux = 0.6 * ux + 0.4 * px;
                uz = 0.6 * uz + 0.4 * pz;
            }
            px = ux;
            pz = uz;
            x += ux * STEP;
            z += uz * STEP;
        }
        if (n < 9) return NO_LINE;
        return new double[][]{java.util.Arrays.copyOf(l[0], n), java.util.Arrays.copyOf(l[1], n)};
    }

    /** Old volcanoes, one by one: steep cones, and guyots, whose tops the waves once planed off. */
    private double mounts(int x, int z, double g, double deep) {
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        for (int i = -1; i <= 1; i++) {
            for (int j = -1; j <= 1; j++) {
                long h = Hash.cell(seed, cx + i, cz + j);
                double px = (cx + i + 0.15 + 0.7 * Hash.unit(Hash.mix(h + 1))) * CELL, pz = (cz + j + 0.15 + 0.7 * Hash.unit(Hash.mix(h + 2))) * CELL;
                double dx = x - px, dz = z - pz, d = Math.hypot(dx, dz);
                if (d > WIDE || Hash.unit(h) > 0.34) continue;
                double wide = 170 + 190 * Hash.unit(Hash.mix(h + 3)), high = wide * (0.24 + 0.12 * Hash.unit(Hash.mix(h + 4)));
                // Ribs run down from the top, and no two sides are alike.
                double a = d < 1 ? 0 : 1 / d, round = 1 + 0.2 * fine.sample(px + dx * a * 0.75, pz + dz * a * 0.75) + (0.07 * fine.sample(px - dx * a * 1.9, pz - dz * a * 1.9) + 0.1 * fine.fbm(x, z, 1.0 / 120, 2)) * Math.min(1, d / 60);
                double q = d / (wide * round);
                if (q >= 1.15) continue;
                double up = high * Math.pow(Math.max(0, 1 - q / 1.15), 1.35);
                if (Hash.unit(Hash.mix(h + 5)) < 0.4) {
                    double top = high * (0.42 + 0.2 * Hash.unit(Hash.mix(h + 6)));
                    if (up > top) up = top + 0.06 * (up - top);
                }
                g += deep * up;
            }
        }
        return g;
    }
}
