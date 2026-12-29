package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The big shapes of the land: plates, coasts, great valleys, mountain ranges. They change little
 * over a few dozen blocks and cost much to work out, so they are computed once at points 64 blocks
 * apart, kept, and joined smoothly in between (in value and in slope).
 */
final class Macro {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();

    static final int STEP = 64;
    /** Cells per tile side: a tile covers 2048 x 2048 blocks. */
    private static final int CELLS = 32, SIDE = CELLS + 3, COARSE = CELLS / 2 + 3;
    /** Tiles kept: about 93 KB each, 24 or 48 MB in all. Fewer where the game has little memory. */
    private static final int SLOTS = Runtime.getRuntime().maxMemory() < 2600L << 20 ? 256 : 512;

    // What is known at each point.
    static final int CONTINENT = 0, UPLIFT = 1, RIFT = 2, FORELAND = 3, HIGH = 4, VALLEY = 5, WARP_X = 6, WARP_Z = 7,
            MOUNTAIN = 8, OLD = 9, TABLELAND = 10, SWELL = 11, STEEP_COAST = 12, ROUGH = 13, PLATEAU = 14, EDGE = 15,
            TABLE_TOP = 16, HILL_TOPS = 17, CREST = 18, ICE = 19, FRONT = 20, APRON = 21, KIND = 22, FIELDS = 23;

    /** Computes the fields at one point, given the plates there and the lines around. */
    interface Source {
        void fields(double x, double z, Plates.Sample plates, Lines.Near[] lines, float[] out, int at);
    }

    private record Tile(int i, int j, float[] v) {}

    private final Source source;
    private final Plates plates;
    private final Lines[] lines;
    private final AtomicReferenceArray<Tile> tiles = new AtomicReferenceArray<>(SLOTS);
    private final Teams<Tile> teams = new Teams<>();

    void release() {
        for (int i = 0; i < SLOTS; i++) tiles.set(i, null);
        for (Lines l : lines) l.release();
    }

    /** lines: noises whose zero lines the source wants to know the distance to. */
    Macro(Plates plates, Source source, Lines... lines) {
        this.plates = plates;
        this.source = source;
        this.lines = lines;
    }

    /**
     * What a thread worked with lately: tiles, 4 x 4 side by side, and the lines around 2 x 2
     * squares. Threads busy in places far apart push each other's things out of the common
     * stores; without this each of them would work out the same few over and over.
     */
    private static final class Recent {
        final Tile[] tiles = new Tile[16];
        final Lines.Near[][] lines = new Lines.Near[4][];
        final long[] square = new long[4];
        Object owner;

        void of(Macro m) {
            if (owner == m.mark) return;
            java.util.Arrays.fill(tiles, null);
            java.util.Arrays.fill(lines, null);
            owner = m.mark;
        }
    }

    /** Values at one place. Reused, never shared. */
    static final class Sample {
        final double[] v = new double[FIELDS];
        private final float[] exact = new float[FIELDS];
        private final Recent recent;

        Sample() {
            this.recent = new Recent();
        }

        /** Another one for the same thread, which shares the tiles with the first. */
        Sample(Sample other) {
            this.recent = other.recent;
        }
    }

    private Tile tile(int i, int j) {
        // Any 32 x 16 tiles (16 x 16 with little memory) side by side have slots of their own.
        int slot = SLOTS == 512 ? (j & 15) << 5 | i & 31 : (j & 15) << 4 | i & 15;
        Tile t = kept(slot, i, j);
        return t != null ? t : teams.get((long) i << 32 | j & 0xffffffffL, () -> kept(slot, i, j), team -> {
            Tile made = make(i, j, team);
            tiles.set(slot, made);
            return made;
        });
    }

    private Tile kept(int slot, int i, int j) {
        Tile t = tiles.get(slot);
        return t != null && t.i == i && t.j == j ? t : null;
    }

    private Tile make(int i, int j, Teams.Team<Tile> team) {
        float[] v = new float[SIDE * SIDE * FIELDS];
        // Plates change slowest of all: known at every second point, halfway between them the mean.
        double[][] coarse = new double[COARSE * COARSE][];
        int i0 = i * CELLS / 2 - 1, j0 = j * CELLS / 2 - 1;
        team.rows(COARSE, 5, (from, to) -> {
            Plates.Sample here = new Plates.Sample();
            for (int k = from * COARSE; k < to * COARSE; k++) {
                plates.sample(2.0 * (i0 + k / COARSE) * STEP, 2.0 * (j0 + k % COARSE) * STEP, here);
                coarse[k] = here.keep();
            }
        });
        double x0 = (i * CELLS - 1) * (double) STEP, z0 = (j * CELLS - 1) * (double) STEP, size = (SIDE - 1) * (double) STEP;
        team.rows(SIDE, 7, (from, to) -> {
            Plates.Sample here = new Plates.Sample();
            Lines.Near[] around = around(x0, z0, size);
            for (int a = from; a < to; a++) {
                for (int b = 0; b < SIDE; b++) {
                    plates(i * CELLS + a - 1, j * CELLS + b - 1, i0, j0, coarse, here);
                    source.fields(x0 + a * (double) STEP, z0 + b * (double) STEP, here, around, v, (a * SIDE + b) * FIELDS);
                }
            }
        });
        return new Tile(i, j, v);
    }

    /** The plates at point (i, j) of the whole lattice; coarse begins at (i0, j0), counted in double steps. */
    private static void plates(int i, int j, int i0, int j0, double[][] coarse, Plates.Sample out) {
        int di = i & 1, dj = j & 1;
        double share = 1.0 / ((1 + di) * (1 + dj));
        double[] sum = new double[Plates.Sample.KEPT];
        for (int u = i >> 1; u <= (i >> 1) + di; u++) {
            for (int w = j >> 1; w <= (j >> 1) + dj; w++) {
                int at = (u - i0) * COARSE + w - j0;
                for (int q = 0; q < sum.length; q++) sum[q] += share * coarse[at][q];
            }
        }
        out.restore(sum);
    }

    /**
     * The fields worked out for one place alone, without keeping anything: for places far apart,
     * each of which would otherwise need a tile of its own. (Between the points of a tile
     * {@link #sample} is a little smoother than this.)
     */
    void single(double x, double z, Lines.Near[] around, Plates.Sample plates, Sample out) {
        this.plates.sample(x, z, plates);
        source.fields(x, z, plates, around, out.exact, 0);
        for (int q = 0; q < FIELDS; q++) out.v[q] = out.exact[q];
    }

    /** The same for places that are not known beforehand. */
    void single(double x, double z, Plates.Sample plates, Sample out) {
        single(x, z, near(x, z, out), plates, out);
    }

    /** True distance to the nearest of the lines number {@code line}: between the points of a tile everything else is rounded. */
    double distance(int line, double x, double z, Sample by) {
        return near(x, z, by)[line].distance(lines[line], x, z);
    }

    private Lines.Near[] near(double x, double z, Sample by) {
        int size = CELLS * STEP, i = (int) Math.floor(x / size), j = (int) Math.floor(z / size), slot = (i & 1) << 1 | j & 1;
        long square = (long) i << 32 | j & 0xffffffffL;
        Recent recent = by.recent;
        recent.of(this);
        if (recent.lines[slot] == null || recent.square[slot] != square) {
            recent.lines[slot] = around(i * (double) size, j * (double) size, size);
            recent.square[slot] = square;
        }
        return recent.lines[slot];
    }

    Lines line(int n) {
        return lines[n];
    }

    /** The lines around a square, for {@link #single}. */
    Lines.Near[] around(double x0, double z0, double size) {
        Lines.Near[] around = new Lines.Near[lines.length];
        for (int q = 0; q < around.length; q++) around[q] = lines[q].near(x0, z0, size);
        return around;
    }

    void sample(double x, double z, Sample out) {
        double px = x / STEP, pz = z / STEP;
        int ci = (int) Math.floor(px), cj = (int) Math.floor(pz);
        int ti = Math.floorDiv(ci, CELLS), tj = Math.floorDiv(cj, CELLS);
        Recent recent = out.recent;
        recent.of(this);
        int slot = (ti & 3) << 2 | tj & 3;
        Tile t = recent.tiles[slot];
        if (t == null || t.i != ti || t.j != tj) recent.tiles[slot] = t = tile(ti, tj);
        double u = px - ci, w = pz - cj;
        int row = (ci - ti * CELLS) * SIDE + (cj - tj * CELLS);
        double[] v = out.v;
        java.util.Arrays.fill(v, 0);
        float[] f = t.v;
        for (int a = 0; a < 4; a++) {
            double wa = weight(a, u);
            for (int b = 0; b < 4; b++) {
                double k = wa * weight(b, w);
                int at = (row + a * SIDE + b) * FIELDS;
                for (int q = 0; q < FIELDS; q++) v[q] += k * f[at + q];
            }
        }
    }

    /** One field alone at a place near the one last given to {@link #sample}. */
    double value(int field, double x, double z, Sample out) {
        double px = x / STEP, pz = z / STEP, sum = 0;
        int ci = (int) Math.floor(px), cj = (int) Math.floor(pz);
        int ti = Math.floorDiv(ci, CELLS), tj = Math.floorDiv(cj, CELLS);
        Tile t = out.recent.tiles[(ti & 3) << 2 | tj & 3];
        if (t == null || t.i != ti || t.j != tj) t = tile(ti, tj);
        int row = (ci - ti * CELLS) * SIDE + (cj - tj * CELLS);
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) sum += t.v[(row + a * SIDE + b) * FIELDS + field] * weight(a, px - ci) * weight(b, pz - cj);
        }
        return sum;
    }

    /** How fast one field changes at the place last given to {@link #sample}, per block. */
    double slope(int field, double x, double z, Sample out) {
        double px = x / STEP, pz = z / STEP;
        int ci = (int) Math.floor(px), cj = (int) Math.floor(pz);
        int ti = Math.floorDiv(ci, CELLS), tj = Math.floorDiv(cj, CELLS);
        Tile t = out.recent.tiles[(ti & 3) << 2 | tj & 3];
        if (t == null || t.i != ti || t.j != tj) t = tile(ti, tj);
        float[] f = t.v;
        double u = px - ci, w = pz - cj, dx = 0, dz = 0;
        int row = (ci - ti * CELLS) * SIDE + (cj - tj * CELLS);
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                double value = f[(row + a * SIDE + b) * FIELDS + field];
                dx += value * lean(a, u) * weight(b, w);
                dz += value * weight(a, u) * lean(b, w);
            }
        }
        return Math.sqrt(dx * dx + dz * dz) / STEP;
    }

    /** Slope of {@link #weight}. */
    private static double lean(int a, double t) {
        double s = 1 - t;
        return switch (a) {
            case 0 -> -s * s / 2;
            case 1 -> t * (1.5 * t - 2);
            case 2 -> s * (2 - 1.5 * s);
            default -> t * t / 2;
        };
    }

    /** Cubic B-spline: passes close by the points and is smooth in value, slope and bend. */
    private static double weight(int a, double t) {
        double s = 1 - t;
        return switch (a) {
            case 0 -> s * s * s / 6;
            case 1 -> (4 - 3 * t * t * (2 - t)) / 6;
            case 2 -> (4 - 3 * s * s * (2 - s)) / 6;
            default -> t * t * t / 6;
        };
    }
}
