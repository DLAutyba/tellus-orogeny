package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The chief summits of high mountains. In every square of the world there is room for one, on the highest place of a crest in
 * it: a sharp tip on the mountain as it is, and one or two long spurs that leave it where the land falls most, on a winding way
 * with a saddle and a lower summit on it; some fork. Beside them are hollows where small glaciers lay, see {@link Tarns}.
 */
final class Peaks {
    private static final int CELL = 820;
    /** Kept: any 32 x 32 squares side by side. */
    private static final int WINDOW = 5;
    /** Nothing of a peak is further from it than this. */
    private static final double FAR = 1150;
    /** Parts of a spur and of a fork of it. */
    private static final int PARTS = 6, FORK = 3;
    /** Height of a spur over the range at the end of each part. */
    private static final double[] ALONG = {0.7, 1, 0.6, 0.8, 0.4};
    /** Steepness of the sides of a spur right below its edge; and how many widths from it nothing is left of it. */
    private static final double SIDE = 0.4, WIDTHS = 4;

    /** What a peak needs to know of the mountains at a place. */
    interface Range {
        /** Into out: height of the range, closeness of its crest (0..1), and how much a sharp peak fits there (0..1). */
        void at(double x, double z, double[] out);

        /** How high a peak may stand on a range of this height. */
        double room(double height);
    }

    /** Lines of the spurs: ax, az, bx, bz and the height over the range at both ends, for each part. */
    record Peak(double x, double z, double high, double reach, double[] parts, Bowl[] bowls) {}

    /** Ground beside a spur where a small glacier may have lain, see {@link Tarns}; (ux, uz) points away from the summit. No two meet. */
    record Bowl(double x, double z, double size, double ux, double uz, long own) {}

    private record Cell(int i, int j, Peak peak) {}

    private record Site(int i, int j, double x, double z, double high) {}

    private final long seed;
    private final Range range;
    private final Noise bends;
    /** How much broader the ranges of this world are than usual. */
    private final double broad;
    private final int cell;
    private final AtomicReferenceArray<Cell> cells = new AtomicReferenceArray<>(1 << 2 * WINDOW);
    private final AtomicReferenceArray<Site> sites = new AtomicReferenceArray<>(1 << 2 * WINDOW);

    Peaks(long seed, double broad, Range range) {
        this.seed = seed;
        this.broad = broad;
        this.cell = (int) (CELL * broad);
        this.range = range;
        this.bends = new Noise(Hash.derive(seed, 1));
    }

    void release() {
        for (int k = 0; k < cells.length(); k++) {
            cells.set(k, null);
            sites.set(k, null);
        }
    }

    /**
     * How much higher the land is at (x, z) for the peaks around, in blocks.
     *
     * @param edge into edge[0] goes how close the edge of a spur is, 1 on it near the summit
     */
    double at(double x, double z, double[] edge) {
        edge[0] = 0;
        double far = FAR * broad, px = Double.NaN, pz = 0, most = 0;
        for (int i = floor((x - far) / cell); i <= floor((x + far) / cell); i++) {
            for (int j = floor((z - far) / cell); j <= floor((z + far) / cell); j++) {
                Peak p = peak(i, j);
                if (p == null) continue;
                double dx = x - p.x, dz = z - p.z;
                if (dx * dx + dz * dz >= p.reach * p.reach) continue;
                if (Double.isNaN(px)) {
                    // (The edges wind, and are broken a little, like those of the crest.)
                    px = x + 20 * bends.sample(x / 118.0 + 4.1, z / 118.0) + 6 * bends.sample(x / 37.0, z / 37.0 + 8.3);
                    pz = z + 20 * bends.sample(x / 118.0 - 9.6, z / 118.0 + 2.2) + 6 * bends.sample(x / 37.0 + 5.7, z / 37.0);
                }
                double[] s = p.parts;
                for (int k = 0; k < s.length; k += 6) {
                    double ux = s[k + 2] - s[k], uz = s[k + 3] - s[k + 1], t = MathUtil.clamp(((px - s[k]) * ux + (pz - s[k + 1]) * uz) / (ux * ux + uz * uz), 0, 1);
                    double ax = px - s[k] - t * ux, az = pz - s[k + 1] - t * uz, d2 = ax * ax + az * az;
                    double high = s[k + 4] + t * (s[k + 5] - s[k + 4]), wide = Math.max(46, high / SIDE);
                    if (d2 > WIDTHS * WIDTHS * wide * wide) continue;
                    // (A sharp edge on a broad foot: without the foot a peak in open country was a lone needle.)
                    double off = Math.sqrt(d2 + 16) - 4, side = Math.exp(-off / wide), up = high * (0.5 * side + 0.5 * Math.exp(-0.5 * off / wide));
                    up *= 1 - Math.sqrt(d2) / (WIDTHS * wide);
                    if (up > most) most = up;
                    edge[0] = Math.max(edge[0], side * Math.min(1, 1.6 * high / p.high));
                }
            }
        }
        return most;
    }

    /** The hollow around (x, z), or null. */
    Bowl bowl(double x, double z) {
        double far = FAR * broad;
        for (int i = floor((x - far) / cell); i <= floor((x + far) / cell); i++) {
            for (int j = floor((z - far) / cell); j <= floor((z + far) / cell); j++) {
                Peak p = peak(i, j);
                if (p == null) continue;
                for (Bowl b : p.bowls) {
                    double dx = x - b.x, dz = z - b.z;
                    if (dx * dx + dz * dz < b.size * b.size) return b;
                }
            }
        }
        return null;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    private static int slot(int i, int j) {
        int mask = (1 << WINDOW) - 1;
        return (i & mask) << WINDOW | j & mask;
    }

    /** The one of a square, or null. */
    Peak peak(int i, int j) {
        int slot = slot(i, j);
        Cell c = cells.get(slot);
        if (c == null || c.i != i || c.j != j) cells.set(slot, c = new Cell(i, j, grow(i, j)));
        return c.peak;
    }

    /** The best place of a square: high 0 where there is none. */
    private Site site(int i, int j) {
        int slot = slot(i, j);
        Site s = sites.get(slot);
        if (s != null && s.i == i && s.j == j) return s;
        double[] v = new double[3];
        int n = 7;
        double bx = 0, bz = 0, best = 0, step = cell / (double) n;
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                double x = i * (double) cell + (a + 0.5) * step, z = j * (double) cell + (b + 0.5) * step;
                range.at(x, z, v);
                double good = v[0] * v[1] * v[2];
                if (good > best) {
                    best = good;
                    bx = x;
                    bz = z;
                }
            }
        }
        for (double d = step / 2; best > 0 && d > 8; d /= 2) {
            double cx = bx, cz = bz;
            for (int q = 0; q < 8; q++) {
                double a = q * Math.PI / 4, x = cx + d * Math.cos(a), z = cz + d * Math.sin(a);
                range.at(x, z, v);
                double good = v[0] * v[1] * v[2];
                if (good > best) {
                    best = good;
                    bx = x;
                    bz = z;
                }
            }
        }
        double high = 0;
        if (best > 0) {
            range.at(bx, bz, v);
            double u = Hash.unit(Hash.cell(seed + 3, i, j));
            high = v[0] * (0.14 + 0.07 * u) / broad * v[2] * MathUtil.smoothstep(0.4, 0.7, v[1]) * MathUtil.smoothstep(70, 150, v[0]);
            high = Math.min(high, range.room(v[0]));
        }
        s = new Site(i, j, bx, bz, high < 25 ? 0 : high);
        sites.set(slot, s);
        return s;
    }

    private Peak grow(int i, int j) {
        Site s = site(i, j);
        if (s.high == 0) return null;
        // (Where the highest place lies on the edge of its square, the one beside it found nearly the same.)
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                if (a == 0 && b == 0) continue;
                Site o = site(i + a, j + b);
                double dx = o.x - s.x, dz = o.z - s.z;
                if (dx * dx + dz * dz < 0.5 * cell * cell && (o.high > s.high || o.high == s.high && (a > 0 || a == 0 && b > 0))) return null;
            }
        }
        long h = Hash.cell(seed + 7, i, j);
        // (Across the range, where it falls most; the second one to another side.)
        double[] v = new double[3], way = new double[2];
        int spurs = Hash.unit(Hash.mix(h + 1)) < 0.6 ? 2 : 1;
        for (int q = 0; q < spurs; q++) {
            double low = Double.MAX_VALUE;
            for (int k = 0; k < 16; k++) {
                double a = (k + 0.6 * (Hash.unit(Hash.mix(h + 2)) - 0.5)) * Math.PI / 8;
                if (q == 1 && Math.cos(a - way[0]) > -0.3) continue;
                range.at(s.x + 170 * broad * Math.cos(a), s.z + 170 * broad * Math.sin(a), v);
                if (v[0] < low) {
                    low = v[0];
                    way[q] = a;
                }
            }
        }
        double tip = (20 + 12 * Hash.unit(Hash.mix(h + 3))) * Math.min(1, s.high / 45), reach = 0;
        double[] parts = new double[6 * spurs * (PARTS + FORK)];
        Bowl[] bowls = new Bowl[2 * spurs];
        int n = 0;
        for (int q = 0; q < spurs; q++) {
            long e = Hash.mix(h + 31L * q + 11);
            double a = way[q], length = broad * (270 + 190 * Hash.unit(Hash.mix(e + 1))), bend = Hash.unit(Hash.mix(e + 5)) < 0.5 ? 1 : -1;
            double x = s.x, z = s.z, high = tip, one = length / PARTS;
            for (int k = 0; k < 2; k++) {
                long f = Hash.mix(e + 60 + k);
                double b = a + (k == 0 ? 1 : -1) * (0.8 + 0.1 * Hash.unit(f)), d = 190 * broad, bx = s.x + d * Math.cos(b), bz = s.z + d * Math.sin(b), size = 130 * broad;
                boolean free = true;
                for (Bowl o : bowls) if (o != null && Math.hypot(o.x - bx, o.z - bz) < o.size + size) free = false;
                if (free) bowls[2 * q + k] = new Bowl(bx, bz, size, Math.cos(b), Math.sin(b), Hash.mix(f + 3));
            }
            int fork = Hash.unit(Hash.mix(e + 2)) < 0.65 ? 1 + (int) (2 * Hash.unit(Hash.mix(e + 3))) : -1;
            for (int k = 0; k < PARTS; k++) {
                long f = Hash.mix(e + 100 + k);
                // (It bends twice.)
                a += bend * (k == 1 || k == 2 ? 0.34 : k == 4 ? -0.55 : 0) + 0.3 * (Hash.unit(f) - 0.5);
                double nx = x + one * Math.cos(a), nz = z + one * Math.sin(a);
                // (Out as a shoulder, down to a saddle, over a lower summit, and down in steps.)
                double next = k == PARTS - 1 ? 0 : s.high * ALONG[k] * (0.85 + 0.3 * Hash.unit(Hash.mix(f + 1)));
                n = part(parts, n, x, z, nx, nz, high, next);
                x = nx;
                z = nz;
                high = next;
                if (k == fork) {
                    double fa = a + (Hash.unit(Hash.mix(f + 2)) < 0.5 ? -0.75 : 0.75), fx = x, fz = z, fh = high;
                    for (int w = 0; w < FORK; w++) {
                        fa += 0.5 * (Hash.unit(Hash.mix(f + 3 + w)) - 0.5);
                        double mx = fx + 0.8 * one * Math.cos(fa), mz = fz + 0.8 * one * Math.sin(fa), low = high * (1 - (w + 1.0) / FORK);
                        n = part(parts, n, fx, fz, mx, mz, fh, low);
                        fx = mx;
                        fz = mz;
                        fh = low;
                    }
                }
            }
        }
        for (int k = 0; k < n; k += 6) reach = Math.max(reach, Math.hypot(parts[k + 2] - s.x, parts[k + 3] - s.z));
        return new Peak(s.x, s.z, s.high, Math.min(FAR * broad, reach + 40 + WIDTHS * Math.max(46, 1.15 * s.high / SIDE)), java.util.Arrays.copyOf(parts, n), java.util.Arrays.stream(bowls).filter(java.util.Objects::nonNull).toArray(Bowl[]::new));
    }

    private static int part(double[] to, int n, double x, double z, double nx, double nz, double high, double next) {
        to[n] = x;
        to[n + 1] = z;
        to[n + 2] = nx;
        to[n + 3] = nz;
        to[n + 4] = high;
        to[n + 5] = next;
        return n + 6;
    }
}
