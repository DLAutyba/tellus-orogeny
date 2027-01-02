package dev.tellus.engine;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What water and frost do to the sides of mountains: gullies that run down the slope and join,
 * rain that carries rock down them and drops it at their feet, chutes in steep walls and cones of scree under them.
 *
 * <p>The land is worked out in tiles. Every step of the work only looks a limited way around (a drop
 * runs {@link #STEPS} cells and no further, and never sees what other drops did), and a tile is made
 * with a margin wider than all of them together: so neighbouring tiles agree exactly, whichever was
 * made first, and nothing has to be blended. Drops start from places given by the world, not the tile.
 */
final class Erosion {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();

    /** Size of a cell and of a tile in cells: 256 blocks. */
    private static final int CELL = 2, TILE = 128;
    private static final int STEPS = 34, SCREE = 8, MARGIN = STEPS + SCREE + 38, WIDE = TILE + 2 * MARGIN, ROW = TILE + 1;
    /** Width of the three sizes of gullies in blocks, and their depth where they are deepest. */
    private static final double[] SIZE = {54, 27, 13.5}, DEEP = {7.5, 4, 1.8};
    /** How far hard layers of rock stand forward out of a wall, and the depth of the cracks in it. */
    private static final double LEDGE = 4.6, CRACK = 6;
    /** What a wall without ledges counts as. */
    private static final float CALM = 0.6f;
    /** Width of the three sizes of blocks that joints cut a wall into, and how far one stands before the next. */
    private static final double[] BLOCK = {44, 21, 9}, FORWARD = {6.4, 4.4, 0.8};
    /** One chute, at most, to so many cells of a wall each way, and how many cells it is followed up and down; highest cone under one in blocks. */
    private static final int CHUTE = 22, FOLLOW = 20;
    private static final double CONE = 30;
    /** How much of the difference to its neighbours every place gives up at the end: a drop of smoothing, against ragged edges. */
    private static final float SMOOTH = 0.1f;
    /** What a drop moves, for there are fewer of them than cells. */
    private static final double DROP = 5 / 3.0;
    /** Tiles kept: about 200 KB each. */
    private static final int KEEP = 128;

    private final TerrainEngine engine;
    private final long seed;
    private final Noise kinds;

    /** The most recently used tiles. */
    private final Map<Long, float[]> tiles = new LinkedHashMap<>(KEEP * 2, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, float[]> eldest) {
            return size() > KEEP;
        }
    };
    private final Teams<float[]> teams = new Teams<>();

    /** For flat land. */
    private static final float[] NOTHING = new float[3 * ROW * ROW];

    void release() {
        synchronized (tiles) {
            tiles.clear();
        }
    }

    Erosion(long seed, TerrainEngine engine) {
        this.seed = seed;
        this.engine = engine;
        this.kinds = new Noise(Hash.derive(seed, 1));
    }

    /**
     * How much higher (or lower, mostly) the ground at a column of the mountains is than without
     * erosion. Into {@code out} goes how much loose rock came down to it and how much of a wall it is.
     */
    double at(int x, int z, TerrainEngine.Column out) {
        int tx = Math.floorDiv(x, TILE * CELL), tz = Math.floorDiv(z, TILE * CELL);
        long key = (long) tx << 32 | tz & 0xffffffffL;
        if (out.wornOwner != mark || out.wornKey != key) {
            out.wornTile = tile(tx, tz, key);
            out.wornKey = key;
            out.wornOwner = mark;
        }
        float[] c = out.wornTile;
        double u = (x + 0.5) / CELL - (double) tx * TILE, v = (z + 0.5) / CELL - (double) tz * TILE;
        int i = Math.min(TILE - 1, (int) u), j = Math.min(TILE - 1, (int) v), k = j * ROW + i;
        u -= i;
        v -= j;
        out.loose = between(c, k + ROW * ROW, u, v);
        out.face = between(c, k + 2 * ROW * ROW, u, v);
        return between(c, k, u, v);
    }

    private static double between(float[] c, int k, double u, double v) {
        return (c[k] * (1 - u) + c[k + 1] * u) * (1 - v) + (c[k + ROW] * (1 - u) + c[k + ROW + 1] * u) * v;
    }

    private float[] tile(int tx, int tz, long key) {
        float[] c = kept(key);
        return c != null ? c : teams.get(key, () -> kept(key), team -> {
            float[] made = make(tx, tz, team);
            synchronized (tiles) {
                tiles.put(key, made);
            }
            return made;
        });
    }

    private float[] kept(long key) {
        synchronized (tiles) {
            return tiles.get(key);
        }
    }

    /** Change of the ground at the corners of the cells of a tile, and after that the loose rock there. */
    private float[] make(int tx, int tz, Teams.Team<float[]> team) {
        int n = WIDE, ox = tx * TILE - MARGIN, oz = tz * TILE - MARGIN;
        float[] first = ground(n, ox, oz, team), hard = new float[n * n];
        if (!steep(first, n)) return NOTHING;
        team.rows(n, 8, (from, to) -> {
            for (int j = from; j < to; j++) {
                for (int i = 0; i < n; i++) hard[j * n + i] = (float) hardness((ox + i) * CELL, (oz + j) * CELL, first[j * n + i]);
            }
        });
        float[] h = first.clone();
        gullies(h, n, ox, oz, team);
        float[] loose = rain(h, hard, n, ox, oz), before = h.clone();
        scree(h, hard, n);
        float[] smooth = new float[n * n], t = new float[n * n], cone = new float[n * n];
        chutes(first, h, cone, n, ox, oz);
        float[] steep = new float[n * n];
        blur(h, steep, t, n, 2);
        joints(h, steep, n, ox, oz);
        for (int k = 0; k < n * n; k++) h[k] = Math.max(h[k], cone[k]);
        blur(h, smooth, t, n, 1);
        for (int k = 0; k < n * n; k++) h[k] += SMOOTH * (smooth[k] - h[k]);
        float[] wall = walls(h, steep, cone, n, ox, oz);
        float[] out = new float[3 * ROW * ROW];
        for (int j = 0; j < ROW; j++) {
            for (int i = 0; i < ROW; i++) {
                int k = (j + MARGIN) * n + i + MARGIN;
                out[j * ROW + i] = h[k] - first[k];
                out[ROW * ROW + j * ROW + i] = loose[k] + Math.max(0, h[k] - before[k]);
                out[2 * ROW * ROW + j * ROW + i] = wall[k];
            }
        }
        return out;
    }

    /**
     * How far the layers of rock may stand out of the ground, in blocks: not on slopes, and more or
     * less from place to place on walls. Those are split by cracks, too.
     */
    private float[] walls(float[] h, float[] s, float[] cone, int n, int ox, int oz) {
        float[] wall = new float[n * n];
        int a = 2;
        for (int j = MARGIN - 3; j < n - MARGIN + 4; j++) {
            for (int i = MARGIN - 3; i < n - MARGIN + 4; i++) {
                int k = j * n + i;
                double gx = (s[k + a] - s[k - a]) / (2.0 * a * CELL), gz = (s[k + a * n] - s[k - a * n]) / (2.0 * a * CELL);
                double g = Math.sqrt(gx * gx + gz * gz), on = MathUtil.smoothstep(0.8, 1.5, g);
                if (on <= 0) continue;
                // Scree is no rock. (Where it is steeper than stones can lie the wall looks out of it.)
                if (cone[k] > h[k] - 1 && Math.max(Math.max(Math.abs(h[k + 1] - h[k]), Math.abs(h[k - 1] - h[k])), Math.max(Math.abs(h[k + n] - h[k]), Math.abs(h[k - n] - h[k]))) < 1.1 * CELL) continue;
                wall[k] = CALM;
                double x = (ox + i) * CELL, z = (oz + j) * CELL;
                double own = MathUtil.clamp(0.75 + 1.1 * kinds.sample(x / 95 + 13.1, z / 95 - 40.4), 0.2, 1.5);
                // (Where they would come forward by less than a block or two it is calm: else the wall was full of dashes.)
                own *= MathUtil.smoothstep(0.35, 0.75, own);
                // (Large flat faces stay flat.)
                own *= 0.3 + 0.7 * ledges(x, z);
                // (Up and down it is the more the steeper the wall is: only so a ledge comes forward.)
                wall[k] = (float) Math.max(CALM, LEDGE * on * own * MathUtil.clamp(g, 1, 4));
                double crack = Math.abs(kinds.sample(x / 52 + 0.5 * own, z / 52 + 71.3)) / 0.075;
                if (crack < 1) h[k] -= (float) (CRACK * on * (1 - crack) * MathUtil.smoothstep(-0.25, 0.35, kinds.sample(x / 170 - 5.2, z / 170 + 8.8)));
            }
        }
        // A ledge is held by the rock behind it: on the very top of a wall there is none, and slabs hung in the air.
        for (int j = MARGIN - 1; j < n - MARGIN + 2; j++) {
            for (int i = MARGIN - 1; i < n - MARGIN + 2; i++) {
                int k = j * n + i;
                if (wall[k] <= 0) continue;
                float next = Math.max(Math.max(h[k - 1], h[k + 1]), Math.max(h[k - n], h[k + n])), behind = Math.max(Math.max(h[k - 2], h[k + 2]), Math.max(h[k - 2 * n], h[k + 2 * n]));
                // (A wall is known as one also where nothing stands out of it: its joints are no seams.)
                wall[k] = Math.max(CALM, Math.min(wall[k], Math.min(0.75f * (behind - h[k]), 1.4f * (next - h[k]))));
            }
        }
        return wall;
    }

    /**
     * Rock falls down a wall by the same ways again and again: these grow into chutes, and under each lies a cone of what
     * came down, some thirty-five degrees steep. Side by side the cones are the skirt of scree along the foot of the wall. The
     * ways are looked for on the land before erosion. The chutes are cut into h, the tops of the cones go into {@code cone} (far
     * below the ground where there is none).
     */
    private void chutes(float[] first, float[] h, float[] cone, int n, int ox, int oz) {
        Arrays.fill(cone, -9999);
        float[] f = new float[n * n], cut = new float[n * n];
        blur(first, f, new float[n * n], n, 1);
        int edge = FOLLOW + 3;
        double[] px = new double[2 * FOLLOW + 1], pz = new double[2 * FOLLOW + 1];
        for (int gz = Math.floorDiv(oz + edge, CHUTE); gz * CHUTE < oz + n - edge; gz++) {
            for (int gx = Math.floorDiv(ox + edge, CHUTE); gx * CHUTE < ox + n - edge; gx++) {
                long e = Hash.cell(seed + 55, gx, gz);
                double x = gx * CHUTE + CHUTE * Hash.unit(e) - ox, z = gz * CHUTE + CHUTE * Hash.unit(Hash.mix(e + 1)) - oz;
                if (x < edge || z < edge || x >= n - edge || z >= n - edge || slope(f, n, x, z) < 1.3) continue;
                // Down to the foot of the wall, then up to its top.
                double fx = x, fz = z;
                int step = 0;
                for (; step < FOLLOW && slope(f, n, fx, fz) > 0.62; step++) {
                    int k = (int) fz * n + (int) fx;
                    double a = f[k + 1] - f[k - 1], b = f[k + n] - f[k - n], l = Math.sqrt(a * a + b * b);
                    fx -= a / l;
                    fz -= b / l;
                }
                if (step == FOLLOW) continue;
                double foot = f[(int) fz * n + (int) fx];
                int count = 0;
                double tx = fx, tz = fz, wide = 2 + 1.7 * Hash.unit(Hash.mix(e + 3)), deep = 2.2 + 2.6 * Hash.unit(Hash.mix(e + 4));
                // (Out of the level ground first: the way up begins at the wall.)
                // (And never far from where it was found, or the next tile would not know of it.)
                for (int q = 0; q < FOLLOW + 4; q++) {
                    int k = (int) tz * n + (int) tx;
                    double a = f[k + 1] - f[k - 1], b = f[k + n] - f[k - n], l = Math.sqrt(a * a + b * b);
                    if (l < 1e-3 || q > 3 && slope(f, n, tx, tz) < 0.8) break;
                    px[count] = tx;
                    pz[count++] = tz;
                    // (Not straight as a ruler.)
                    double turn = 0.5 * kinds.sample((ox + tx) / 5.0 + 9.4, (oz + tz) / 5.0 - 3.3);
                    double nx = tx + (a - turn * b) / l, nz = tz + (b + turn * a) / l;
                    if (Math.abs(nx - x) > FOLLOW || Math.abs(nz - z) > FOLLOW) break;
                    tx = nx;
                    tz = nz;
                }
                double fall = f[(int) tz * n + (int) tx] - foot;
                if (fall < 24) continue;
                // Low rubble all along the foot, and here and there a cone out of it: one big one to two or three small, and
                // for a long way none. Its tip lies inside the chute. (Alike and out in the open they were molehills.)
                double sort = Hash.unit(Hash.mix(e + 2)), many = kinds.sample((ox + x) * CELL / 150 + 15.2, (oz + z) * CELL / 150 - 27.9);
                heap(h, cone, n, ox, oz, fx, fz, foot, 4.5 + 5 * sort, 2.6);
                if (many < -0.12) continue;
                int tip = Math.min(count - 1, 3);
                double high = sort < 0.36 ? MathUtil.clamp((0.22 + 0.3 * sort) * fall, 9, CONE) : MathUtil.clamp((0.06 + 0.1 * sort) * fall, 6, 14);
                heap(h, cone, n, ox, oz, px[tip], pz[tip], foot, high, 1);
                for (int q = 0; q < count; q++) {
                    // Narrow over the cone, wider and shallower towards the rim, where it dies out.
                    double part = q / (double) count, w = wide * (0.75 + 0.6 * part), d = deep * (1 - part * part);
                    // (Close to the edge of what is worked out it may reach over it.)
                    for (int j = Math.max(0, (int) (pz[q] - w)); j <= Math.min(n - 1, pz[q] + w + 1); j++) {
                        for (int i = Math.max(0, (int) (px[q] - w)); i <= Math.min(n - 1, px[q] + w + 1); i++) {
                            double ax = i - px[q], az = j - pz[q], r = (ax * ax + az * az) / (w * w);
                            if (r < 1) cut[j * n + i] = Math.max(cut[j * n + i], (float) (d * (1 - r)));
                        }
                    }
                }
            }
        }
        for (int j = 3; j < n - 3; j++) {
            for (int i = 3; i < n - 3; i++) {
                int k = j * n + i;
                if (cut[k] > 0) h[k] -= (float) (cut[k] * MathUtil.clamp(slope(f, n, i, j), 0, 3.5));
            }
        }
    }

    /** Lays a cone of scree with its top at (fx, fz) into {@code cone}: only below that top, so it leans against the wall and runs out on the ground. */
    private void heap(float[] h, float[] cone, int n, int ox, int oz, double fx, double fz, double foot, double high, double flat) {
        double wide = 1.87 * flat * high / CELL;
        int reach = (int) Math.ceil(wide);
        for (int j = Math.max(0, (int) fz - reach); j <= Math.min(n - 1, (int) fz + reach); j++) {
            for (int i = Math.max(0, (int) fx - reach); i <= Math.min(n - 1, (int) fx + reach); i++) {
                double ax = i - fx, az = j - fz, r = Math.sqrt(ax * ax + az * az) / wide;
                r *= 1.12 + 0.3 * kinds.sample((ox + i) / 9.0 - 20.3, (oz + j) / 9.0 + 6.1);
                if (r >= 1) continue;
                int k = j * n + i;
                double up = high * Math.pow(1 - r * r / (r + 0.12) * 1.12, 1.25), top = Math.min(h[k] + up, foot + up);
                if (top > h[k] + 0.3) cone[k] = Math.max(cone[k], (float) top);
            }
        }
    }

    /** Steepness of f at a cell. */
    private static double slope(float[] f, int n, double x, double z) {
        int k = (int) z * n + (int) x;
        double a = (f[k + 1] - f[k - 1]) / (2.0 * CELL), b = (f[k + n] - f[k - n]) / (2.0 * CELL);
        return Math.sqrt(a * a + b * b);
    }

    /**
     * Joints cut a wall into blocks: one stands forward as a buttress, the next draws back, and some of the
     * gaps between them are chimneys. (The ground is taken from a little further up or down the wall.)
     */
    private void joints(float[] h, float[] s, int n, int ox, int oz) {
        float[] from = h.clone();
        double[] at = new double[4];
        int a = 2;
        for (int j = MARGIN - 9; j < n - MARGIN + 10; j++) {
            for (int i = MARGIN - 9; i < n - MARGIN + 10; i++) {
                int k = j * n + i;
                double gx = (s[k + a] - s[k - a]) / (2.0 * a * CELL), gz = (s[k + a * n] - s[k - a * n]) / (2.0 * a * CELL);
                double g = Math.sqrt(gx * gx + gz * gz), on = MathUtil.smoothstep(1.1, 1.8, g);
                if (on <= 0) continue;
                double x = (ox + i) * CELL, z = (oz + j) * CELL, push = 0;
                double wx = x + 5 * kinds.sample(x / 29 + 2.2, z / 29 - 8.1), wz = z + 5 * kinds.sample(x / 29 - 6.4, z / 29 + 3.7);
                // (Shattered here, whole and calm there: cut up evenly everywhere, it looked like knitting.)
                double broken = MathUtil.smoothstep(-0.12, 0.3, kinds.sample(x / 83 - 17.7, z / 83 + 5.9));
                for (int o = 0; o < BLOCK.length; o++) push += FORWARD[o] * (o == 0 ? 1 : broken) * block(o, wx / BLOCK[o], wz / BLOCK[o]);
                push *= on / (g * CELL);
                facet(i, j, ox, oz, wx, wz, s, n, at);
                // (Not where a block reaches over an edge: its flat face cut off the crest.)
                // (Less on the steepest walls: a step there took nearly thirty blocks at once.)
                double flat = on * MathUtil.smoothstep(0.45, 0.85, (at[2] * gx + at[3] * gz) / g) * (1 - 0.75 * MathUtil.smoothstep(2.2, 5, g));
                double u = i + flat * (at[0] - i) + push * gx, v = j + flat * (at[1] - j) + push * gz;
                int p = (int) Math.floor(u), q = (int) Math.floor(v), m = q * n + p;
                u -= p;
                v -= q;
                h[k] = (float) ((from[m] * (1 - u) + from[m + 1] * u) * (1 - v) + (from[m + n] * (1 - u) + from[m + n + 1] * u) * v);
            }
        }
        // What would be left standing as a needle, thinner than a dozen blocks, has broken off.
        System.arraycopy(h, 0, from, 0, n * n);
        for (int j = MARGIN - 6; j < n - MARGIN + 7; j++) {
            for (int i = MARGIN - 6; i < n - MARGIN + 7; i++) {
                int k = j * n + i, b = 3 * n;
                float round = Math.max(Math.max(Math.max(from[k - 3], from[k + 3]), Math.max(from[k - b], from[k + b])),
                        Math.max(Math.max(from[k - 2 * n - 2], from[k - 2 * n + 2]), Math.max(from[k + 2 * n - 2], from[k + 2 * n + 2])));
                h[k] = Math.min(h[k], round + 3);
            }
        }
    }

    /** Width of the blocks whose faces are flat, how deep the steps of a wall of large faces and of one with many ledges are, and how upright the steps (less is more). */
    private static final double FACE = 21, TALL = 15, LOW = 6.5, UPRIGHT = 0.2;

    /** Whether the walls around here have many ledges, 1, or large flat faces, 0. */
    private double ledges(double x, double z) {
        return MathUtil.smoothstep(-0.1, 0.12, kinds.sample(x / 290 + 31.4, z / 290 - 12.6));
    }

    /**
     * Rock breaks along planes: every block of a wall has a flat face, turned one of eight ways, and goes up in steps. Into at:
     * the cell (not a whole one) whose height the ground at cell (i, j) takes for that. The height hardly changes along the face.
     */
    private void facet(int i, int j, int ox, int oz, double wx, double wz, float[] s, int n, double[] at) {
        double x = wx / FACE, z = wz / FACE, best = 99, cx = 0, cz = 0;
        long own = 0;
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long e = Hash.cell(seed + 97, ix + dx, iz + dz);
                double px = ix + dx + 0.15 + 0.7 * Hash.unit(e), pz = iz + dz + 0.15 + 0.7 * Hash.unit(Hash.mix(e + 1)), d = (px - x) * (px - x) + (pz - z) * (pz - z);
                if (d < best) {
                    best = d;
                    own = e;
                    cx = px;
                    cz = pz;
                }
            }
        }
        cx = cx * FACE / CELL - ox;
        cz = cz * FACE / CELL - oz;
        int k = (int) Math.round(cz) * n + (int) Math.round(cx), a = 3;
        double gx = s[k + a] - s[k - a], gz = s[k + a * n] - s[k - a * n];
        double turn = Math.round(Math.atan2(gz, gx) / (Math.PI / 4)) * (Math.PI / 4), nx = Math.cos(turn), nz = Math.sin(turn);
        double many = ledges((ox + cx) * CELL, (oz + cz) * CELL), deep = MathUtil.lerp(many, TALL, LOW) / CELL;
        double out = (i - cx) * nx + (j - cz) * nz, along = (j - cz) * nx - (i - cx) * nz;
        double q = out / deep + Hash.unit(Hash.mix(own + 5)), step = Math.floor(q);
        q = step + MathUtil.smoothstep(0.5 - UPRIGHT, 0.5 + UPRIGHT, q - step) - Hash.unit(Hash.mix(own + 5));
        out = MathUtil.lerp(0.85, out, q * deep);
        along *= 0.2;
        at[2] = nx;
        at[3] = nz;
        at[0] = MathUtil.clamp(cx + out * nx - along * nz, i - 9, i + 9);
        at[1] = MathUtil.clamp(cz + out * nz + along * nx, j - 9, j + 9);
    }

    /** How far the block of rock at (x, z) stands forward, -1..1, measured in widths of blocks; -1 in a chimney between two. */
    private double block(int o, double x, double z) {
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double first = 9, second = 9;
        long own = 0, next = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long e = Hash.cell(seed + 91 + o, ix + dx, iz + dz);
                double px = ix + dx + 0.15 + 0.7 * Hash.unit(e) - x, pz = iz + dz + 0.15 + 0.7 * Hash.unit(Hash.mix(e + 1)) - z, d = Math.sqrt(px * px + pz * pz);
                if (d < first) {
                    second = first;
                    next = own;
                    first = d;
                    own = e;
                } else if (d < second) {
                    second = d;
                    next = e;
                }
            }
        }
        double out = 2 * Hash.unit(Hash.mix(own + 2)) - 1;
        return (Hash.mix(own ^ next) & 3) == 0 ? MathUtil.lerp(MathUtil.smoothstep(0.03, 0.14, second - first), -1, out) : out;
    }

    /** Whether there is a slope at all that water or frost would work on. (The least one is below what the steps ask for.) */
    private static boolean steep(float[] h, int n) {
        for (int j = 1; j < n; j++) {
            for (int k = j * n + 1; k < (j + 1) * n; k++) {
                double a = h[k] - h[k - 1], b = h[k] - h[k - n];
                if (a * a + b * b > 0.06) return true;
            }
        }
        return false;
    }

    /** The land before erosion, worked out at every other cell (it has nothing finer) and drawn smoothly between. */
    private float[] ground(int n, int ox, int oz, Teams.Team<float[]> team) {
        int m = n / 2 + 3;
        float[] few = new float[m * m], rows = new float[m * n], all = new float[n * n];
        team.rows(m, 12, (from, to) -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int j = from; j < to; j++) {
                for (int i = 0; i < m; i++) {
                    engine.sampleBase((ox + 2 * (i - 1)) * CELL, (oz + 2 * (j - 1)) * CELL, c);
                    few[j * m + i] = (float) (c.height + c.hills);
                }
            }
        });
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < n; i++) {
                int k = j * m + i / 2 + 1;
                rows[j * n + i] = (i & 1) == 0 ? few[k] : 0.5625f * (few[k] + few[k + 1]) - 0.0625f * (few[k - 1] + few[Math.min(j * m + m - 1, k + 2)]);
            }
        }
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int k = (j / 2 + 1) * n + i;
                all[j * n + i] = (j & 1) == 0 ? rows[k] : 0.5625f * (rows[k] + rows[k + n]) - 0.0625f * (rows[k - n] + rows[Math.min((m - 1) * n + i, k + 2 * n)]);
            }
        }
        return all;
    }

    /** Soft rock 0 to hard rock 1: in tilted layers some twenty blocks thick, and harder or softer as a whole from massif to massif. */
    private double hardness(int x, int z, double y) {
        double here = Strata.hard(y + Strata.fold(x, z));
        return MathUtil.clamp(0.5 + 0.7 * (here - 0.5) + 0.9 * kinds.sample(x / 1900.0 + 7.3, z / 1900.0 - 2.9), 0, 1);
    }

    /**
     * Gullies side by side down the slope, sharp ribs between them; the smaller ones follow the sides
     * of the bigger. (Stripes across the slope around scattered points, blended: where the slope
     * turns they fork and join.) Every massif has its own mixture of sizes. The idea of stripes along the fall
     * of the land is known from Clay John and from the erosion filter of Rune Skovbo Johansen (runevision, MPL-2.0);
     * the code here is our own.
     */
    private void gullies(float[] h, int n, int ox, int oz, Teams.Team<float[]> team) {
        float[] s = new float[n * n], t = new float[n * n];
        for (int o = 0; o < SIZE.length; o++) {
            double size = SIZE[o];
            blur(h, s, t, n, (int) Math.round(size / 12));
            int a = Math.max(1, (int) Math.round(size / 16));
            int octave = o;
            team.rows(n - 2 * a, 8, (from, to) -> strip(s, t, n, ox, oz, octave, a, a + from, a + to));
            for (int k = 0; k < n * n; k++) h[k] += t[k];
        }
    }

    /** The gullies of size o in the rows from {@code from} to {@code to} - 1, drawn on the slopes of s into t. */
    private void strip(float[] s, float[] t, int n, int ox, int oz, int o, int a, int from, int to) {
        double size = SIZE[o];
        for (int j = from; j < to; j++) {
            for (int i = a; i < n - a; i++) {
                int k = j * n + i;
                double gx = (s[k + a] - s[k - a]) / (2.0 * a * CELL), gz = (s[k + a * n] - s[k - a * n]) / (2.0 * a * CELL);
                double g = Math.sqrt(gx * gx + gz * gz), on = MathUtil.smoothstep(0.3, 0.95, g);
                if (on <= 0) continue;
                // (On walls they would be stripes from top to bottom.)
                on *= 1 - 0.6 * MathUtil.smoothstep(1.1, 2.1, g);
                int wx = (ox + i) * CELL, wz = (oz + j) * CELL;
                double own = 0.7 + 1.0 * kinds.sample(wx / 1300.0 + 31.7 * o, wz / 1300.0 - 17.9 * o) + 0.9 * kinds.sample(wx / (3.4 * size) - 9.1 * o, wz / (3.4 * size) + 4.4);
                if (own <= 0) continue;
                // (Bent, or they would stand side by side like the teeth of a comb.)
                double x = wx / size + 0.42 * kinds.sample(wx / (2.8 * size) + 3.1, wz / (2.8 * size) + 60.2 * o);
                double z = wz / size + 0.42 * kinds.sample(wx / (2.8 * size) - 44.7, wz / (2.8 * size) + 21.5 * o);
                double ax = -gz / g, az = gx / g, p = 0, q = 0, w = 0;
                int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        long e = Hash.cell(seed + o, ix + dx, iz + dz);
                        double px = x - ix - dx - Hash.unit(e), pz = z - iz - dz - Hash.unit(Hash.mix(e + 1)), r = px * px + pz * pz;
                        if (r >= 1.6) continue;
                        double f = 1 - r / 1.6;
                        f *= f * f;
                        double phase = 2 * Math.PI * (px * ax + pz * az);
                        p += f * Math.cos(phase);
                        q += f * Math.sin(phase);
                        w += f;
                    }
                }
                double len = Math.sqrt(p * p + q * q);
                if (len < 1e-6) continue;
                double half = Math.sqrt(0.5 * (1 + p / len)), sure = MathUtil.smoothstep(0, 0.35, len / w);
                t[k] = (float) (-DEEP[o] * Math.min(1.5, own) * on * sure * (half - 0.35));
            }
        }
    }

    /** Rain: every drop runs down the slope, takes rock with it where it is fast and leaves it where the slope ends. Returns how much it left. */
    private float[] rain(float[] h, float[] hard, int n, int ox, int oz) {
        float[] take = new float[n * n], put = new float[n * n], t = new float[n * n];
        for (int j = 2; j < n - 2; j++) {
            for (int i = 2; i < n - 2; i++) {
                long e = Hash.cell(seed + 77, ox + i, oz + j);
                if ((e & 7) > 2) continue; // three drops to eight cells
                double x = i + Hash.unit(Hash.mix(e + 1)), z = j + Hash.unit(Hash.mix(e + 2)), dx = 0, dz = 0, v = 1, w = 1, load = 0;
                for (int step = 0; step < STEPS; step++) {
                    int a = (int) x, b = (int) z, k = b * n + a;
                    double fx = x - a, fz = z - b;
                    double p = h[k], q = h[k + 1], r = h[k + n], s = h[k + n + 1];
                    double gx = (q - p) * (1 - fz) + (s - r) * fz, gz = (r - p) * (1 - fx) + (s - q) * fx;
                    dx = 0.2 * dx - gx;
                    dz = 0.2 * dz - gz;
                    double l = Math.sqrt(dx * dx + dz * dz);
                    if (l < 0.02) break;
                    dx /= l;
                    dz /= l;
                    x += dx;
                    z += dz;
                    if (x < 1 || z < 1 || x >= n - 2 || z >= n - 2) break;
                    double fall = -(gx * dx + gz * dz);
                    double can = 1.1 * Math.max(0, fall - 0.3) * v * w;
                    if (load > can) {
                        double d = (load - can) * 0.075;
                        load -= d;
                        put[k] += (float) (DROP * d);
                    } else {
                        double d = Math.min(can - load, 0.4 * Math.max(0, fall)) * 0.2 * (1.5 - hard[k]);
                        load += d;
                        take[k] += (float) (DROP * d);
                    }
                    v = Math.min(3, Math.sqrt(Math.max(0.1, 0.85 * v * v + 0.35 * fall)));
                    w *= 0.975;
                    dx *= l;
                    dz *= l;
                }
            }
        }
        blur(take, take, t, n, 1);
        // (A cone, not a heap: what comes out of a gully spreads to all sides.)
        for (int q = 0; q < 3; q++) blur(put, put, t, n, 3);
        for (int k = 0; k < n * n; k++) {
            put[k] = (float) (17 * (1 - Math.exp(-2.2 * put[k] / 17)));
            h[k] += (float) (put[k] - 12 * (1 - Math.exp(-take[k] / 12)));
        }
        return put;
    }

    /** Loose rock slides until no slope is steeper than it can lie: hard rock stands as a cliff, soft rock comes down as scree. */
    private static void scree(float[] h, float[] hard, int n) {
        float[] move = new float[n * n];
        for (int round = 0; round < SCREE; round++) {
            Arrays.fill(move, 0);
            for (int j = 1; j < n - 1; j++) {
                for (int i = 1; i < n - 1; i++) {
                    int k = j * n + i;
                    for (int q = 0; q < 2; q++) {
                        int m = q == 0 ? k + 1 : k + n;
                        double d = h[k] - h[m], top = d > 0 ? hard[k] : hard[m];
                        double most = CELL * (0.9 + 1.5 * top * top), over = Math.abs(d) - most;
                        if (over <= 0) continue;
                        float s = (float) (Math.signum(d) * Math.min(1.5, 0.16 * over));
                        move[k] -= s;
                        move[m] += s;
                    }
                }
            }
            for (int k = 0; k < n * n; k++) h[k] += move[k];
        }
    }

    /** Mean of the square of 2 rad + 1 cells around each cell. (from and to may be the same.) */
    private static void blur(float[] from, float[] to, float[] t, int n, int rad) {
        for (int j = 0; j < n; j++) line(from, t, j * n, 1, n, rad);
        for (int i = 0; i < n; i++) line(t, to, i, n, n, rad);
        Arrays.fill(t, 0);
    }

    private static void line(float[] from, float[] to, int at, int step, int n, int rad) {
        for (int i = 0; i < n; i++) {
            float sum = 0;
            for (int q = -rad; q <= rad; q++) sum += from[at + Math.max(0, Math.min(n - 1, i + q)) * step];
            to[at + i * step] = sum / (2 * rad + 1);
        }
    }
}
