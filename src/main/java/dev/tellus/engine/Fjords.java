package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fjords: valleys that a glacier dug far below the sea, drowned since. They are cut into the land before any river is known, so
 * that the rivers find the sea there and come down their walls. One is there only if
 * <ul><li>it is cold at the coast,
 * <li>high ground comes close to the sea and goes on on both sides of it, thousands of blocks inland.</ul>
 * It runs in long straight reaches with few firm bends, always where the ground between the heights is lowest, with arms at
 * some of the bends. It is shallow at the mouth, where the glacier left its rubble, and deepest inside; at its head a flat
 * valley goes on inland.
 */
final class Fjords {
    /** One place for a fjord in so many blocks each way; most of them do not suit. */
    private static final int CELL = 1500;
    /** So far from its cell the farthest part of one can lie, and so far from its line it can reach. */
    private static final int FAR = 5600, REACH = 430;
    /** Blocks between the points of a line, and the side of the squares in which it is known what lies there. */
    private static final int STEP = 60, SQUARE = 512;
    private static final int SEA = EngineSettings.SEA_LEVEL;
    private static final Line[] NONE = new Line[0];
    /** So near to another fjord there is no second one, and to another line no arm. */
    private static final int APART = 900, ARM_APART = 520;
    private static final Trunk NO_TRUNK = new Trunk(null, null, 0, 0, 0);

    /** The line of a fjord before its form is known, its bends (x, z, the way before the bend, the turn), width, depth and rank among its neighbours. */
    private record Trunk(double[][] line, List<double[]> bends, double wide, double deep, double rank) {}

    /** A line from the mouth inland: at every point the floor, half the width of the water and how steep the walls are; and the box around it. */
    record Line(double[] x, double[] z, double[] floor, double[] half, double[] wall, double x0, double z0, double x1, double z1) {}

    private final TerrainEngine engine;
    private final long seed;
    private final Noise rough;
    private final ConcurrentHashMap<Long, Line[]> made = new ConcurrentHashMap<>(), squares = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<Long, Trunk> trunks = new ConcurrentHashMap<>();

    Fjords(long seed, TerrainEngine engine) {
        this.seed = Hash.derive(seed, 1);
        this.engine = engine;
        this.rough = new Noise(Hash.derive(seed, 2));
    }

    void release() {
        made.clear();
        trunks.clear();
        squares.clear();
    }

    /** All that reach into the square of a place. */
    Line[] near(int x, int z) {
        if (engine.settings().country().fjords() <= 0) return NONE;
        int i = Math.floorDiv(x, SQUARE), j = Math.floorDiv(z, SQUARE);
        long key = (long) i << 32 | j & 0xffffffffL;
        Line[] l = squares.get(key);
        if (l != null) return l;
        double x0 = i * (double) SQUARE - REACH, z0 = j * (double) SQUARE - REACH, x1 = x0 + SQUARE + 2 * REACH, z1 = z0 + SQUARE + 2 * REACH;
        List<Line> all = new ArrayList<>();
        for (int a = Math.floorDiv((int) x0 - FAR, CELL); a <= Math.floorDiv((int) x1 + FAR, CELL); a++) {
            for (int b = Math.floorDiv((int) z0 - FAR, CELL); b <= Math.floorDiv((int) z1 + FAR, CELL); b++) {
                for (Line f : of(a, b)) if (f.x1 >= x0 && f.x0 <= x1 && f.z1 >= z0 && f.z0 <= z1) all.add(f);
            }
        }
        if (squares.size() > 16384) squares.clear();
        l = all.isEmpty() ? NONE : all.toArray(NONE);
        squares.put(key, l);
        return l;
    }

    /** The lines that begin in a cell: the fjord first, then its arms. */
    Line[] of(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        Line[] l = made.get(key);
        if (l != null) return l;
        if (made.size() > 16384) made.clear();
        l = make(i, j);
        made.put(key, l); // the same whoever makes it
        return l;
    }

    /** Height over the sea of the big shapes of the land, without any fjord. */
    private double land(double x, double z, TerrainEngine.Column c) {
        return engine.rough((int) Math.round(x), (int) Math.round(z), c) - SEA;
    }

    /** What a reach from (x, z) in direction a would be like: the heights beside it less the ground on it; very low where it comes out into the sea again. */
    private double promise(double x, double z, double a, double length, boolean first, TerrainEngine.Column c) {
        double vx = StrictMath.cos(a), vz = StrictMath.sin(a), sum = 0;
        int n = 4;
        // (All of the middle first: most ways end in the sea, and the land beside them need not be known.)
        double[] ground = new double[n + 1];
        for (int k = n; k > 0; k--) {
            ground[k] = land(x + vx * length * k / n, z + vz * length * k / n, c);
            if (c.continent < (first && k < 3 ? -0.05 : 0.02)) return -1e9;
        }
        for (int k = 1; k <= n; k++) {
            double px = x + vx * length * k / n, pz = z + vz * length * k / n, on = ground[k];
            double left = land(px - vz * 280, pz + vx * 280, c), right = land(px + vz * 280, pz - vx * 280, c);
            sum += Math.min(160, Math.min(left, right)) + 0.35 * Math.min(220, Math.max(left, right)) - 0.45 * Math.max(0, on - 60) - 1.2 * Math.max(0, on - 260);
        }
        return sum / n;
    }

    private Trunk trunk(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        Trunk t = trunks.get(key);
        if (t != null) return t;
        if (trunks.size() > 32768) trunks.clear();
        t = lay(i, j);
        trunks.put(key, t);
        return t;
    }

    private Trunk lay(int i, int j) {
        long h = Hash.cell(seed, i, j);
        TerrainEngine.Column c = new TerrainEngine.Column();
        double often = engine.settings().country().fjords(), more = Math.max(0, often - 1), warmest = 10.5 + 1.5 * more, least = 55 - 25 * more;
        if (Hash.unit(Hash.mix(h + 9)) >= often) return NO_TRUNK;
        if (engine.climate().seaLevelTemperature((i + 0.5) * CELL, (j + 0.5) * CELL) > warmest + 1) return NO_TRUNK;
        // From the coast in this cell inland: of a few places at the shoreline and all ways from there the one that promises most.
        double sx = 0, sz = 0, way = 0, most = least;
        for (int q = 0; q < 36; q++) {
            double x = (i + (q % 6 + Hash.unit(Hash.mix(h + 10 + q))) / 6) * CELL, z = (j + (q / 6 + Hash.unit(Hash.mix(h + 50 + q))) / 6) * CELL;
            land(x, z, c);
            if (Math.abs(c.continent + 0.01) > 0.04 || engine.climate().seaLevelTemperature(x, z) > warmest) continue;
            for (int k = 0; k < 16; k++) {
                double a = k * Math.PI / 8, p = promise(x, z, a, 760, true, c);
                if (p <= most) continue;
                most = p;
                sx = x;
                sz = z;
                way = a;
            }
        }
        if (most == least) return NO_TRUNK;
        List<double[]> bends = new ArrayList<>();
        double[][] line = grow(sx, sz, way, 1100 + 2700 * Hash.unit(Hash.mix(h + 4)), least, h, bends, c);
        if (line == null || line[0].length * STEP < 960) return NO_TRUNK;
        // Out to where the sea is deep: else a strip of land lay across the mouth.
        double ux = StrictMath.cos(way), uz = StrictMath.sin(way);
        int out = 2;
        // (By the ground, not by the distance to the coast alone: hills and mountains stand out in the sea, too.)
        for (int open = 0; out < 16 && open < 3; out++) open = land(sx - ux * out * STEP, sz - uz * out * STEP, c) < -9 ? open + 1 : 0;
        if (out == 16) return NO_TRUNK;
        int n = line[0].length;
        double[][] all = new double[2][n + out];
        for (int k = 0; k < n + out; k++) {
            all[0][k] = k < out ? sx - ux * (out - k) * STEP : line[0][k - out];
            all[1][k] = k < out ? sz - uz * (out - k) * STEP : line[1][k - out];
        }
        return new Trunk(all, bends, 62 + 46 * Hash.unit(Hash.mix(h + 2)), 36 + 20 * Hash.unit(Hash.mix(h + 3)), n + Hash.unit(Hash.mix(h + 7)));
    }

    private Line[] make(int i, int j) {
        Trunk t = trunk(i, j);
        if (t == NO_TRUNK) return NONE;
        long h = Hash.cell(seed, i, j);
        TerrainEngine.Column c = new TerrainEngine.Column();
        // Of two that come near each other the longer one stays.
        int far = 2 * FAR / CELL;
        List<double[][]> others = new ArrayList<>();
        for (int a = i - far; a <= i + far; a++) {
            for (int b = j - far; b <= j + far; b++) {
                Trunk o = a == i && b == j ? NO_TRUNK : trunk(a, b);
                if (o == NO_TRUNK) continue;
                if (o.rank > t.rank && close(t.line, 0, o.line, APART)) return NONE;
                others.add(o.line);
            }
        }
        List<Line> all = new ArrayList<>();
        all.add(finish(t.line, t.wide, t.deep, true, h));
        // Arms at the bends, to the side away from which the fjord turns, narrower than it.
        int arms = 0;
        others.add(t.line);
        for (int k = 0; k < t.bends.size() && arms < 3; k++) {
            double[] b = t.bends.get(k);
            long g = Hash.mix(h + 200 + k);
            // (Not from the shallow head, where the fjord itself is narrow already.)
            double[] end = {t.line[0][t.line[0].length - 1], t.line[1][t.line[0].length - 1]};
            if (Hash.unit(g) > 0.7 || Math.hypot(end[0] - b[0], end[1] - b[1]) < 900) continue;
            double[][] arm = grow(b[0], b[1], b[2] - Math.signum(b[3]) * (0.8 + 0.45 * Hash.unit(Hash.mix(g + 1))), 420 + 900 * Hash.unit(Hash.mix(g + 2)), 45, g, null, c);
            if (arm == null || arm[0].length * STEP < 420) continue;
            boolean free = true;
            // (Its first blocks lie by the fjord itself, of course.)
            for (double[][] o : others) free &= !close(arm, ARM_APART / STEP + 2, o, o == t.line ? ARM_APART - 160 : ARM_APART);
            if (!free) continue;
            all.add(finish(arm, 0.62 * t.wide, 0.7 * t.deep, false, g));
            others.add(arm);
            arms++;
        }
        for (int k = all.size() - 1; k >= 0; k--) hang(all, all.get(k), Hash.mix(h + 500 + k), c);
        return all.toArray(NONE);
    }

    /**
     * Side valleys whose small glaciers dug less deep than the great one: they come out high in the wall, and their brooks fall
     * into the fjord. Only where the land behind the wall is high enough.
     */
    private void hang(List<Line> all, Line l, long h, TerrainEngine.Column c) {
        for (int k = 14, q = 0; k < l.x.length - 8; q++) {
            long g = Hash.mix(h + q);
            double vx = l.x[k + 1] - l.x[k - 1], vz = l.z[k + 1] - l.z[k - 1], len = Math.sqrt(vx * vx + vz * vz), side = Hash.unit(g) < 0.5 ? 1 : -1, lean = 0.5 * Hash.unit(Hash.mix(g + 1));
            double ux = (-vz * side + lean * vx) / len, uz = (vx * side + lean * vz) / len, high = 34 + 50 * Hash.unit(Hash.mix(g + 2)), x = l.x[k], z = l.z[k];
            int n = 0;
            for (int m = 4; m <= 13; m++) if (land(x + ux * m * STEP, z + uz * m * STEP, c) > high + 22 + 4 * m) n = m;
                else if (m > 4) break;
            k += n < 7 ? 4 : 8 + (int) (8 * Hash.unit(Hash.mix(g + 3)));
            if (n < 7) continue;
            double[] px = new double[n], pz = new double[n], floor = new double[n], half = new double[n], wall = new double[n];
            double x0 = 1e18, z0 = 1e18, x1 = -1e18, z1 = -1e18;
            for (int m = 0; m < n; m++) {
                double s = m * STEP, off = 70 * MathUtil.smoothstep(150, 500, s) * rough.sample((x + ux * s) / 330 + 5.5, (z + uz * s) / 330 - 71.3);
                px[m] = x + ux * s - uz * off;
                pz[m] = z + uz * s + ux * off;
                floor[m] = SEA + high + 0.07 * s;
                half[m] = 24 - 1.2 * m;
                wall[m] = 0.95;
                x0 = Math.min(x0, px[m]);
                x1 = Math.max(x1, px[m]);
                z0 = Math.min(z0, pz[m]);
                z1 = Math.max(z1, pz[m]);
            }
            all.add(new Line(px, pz, floor, half, wall, x0, z0, x1, z1));
        }
    }

    /** Whether a line, from its point {@code from} on, comes nearer to another than so many blocks. */
    private static boolean close(double[][] a, int from, double[][] b, double least) {
        for (int k = from; k < a[0].length; k++) {
            for (int q = 0; q < b[0].length; q++) {
                double dx = a[0][k] - b[0][q], dz = a[1][k] - b[1][q];
                if (dx * dx + dz * dz < least * least) return true;
            }
        }
        return false;
    }

    /** Lays a line reach by reach; null if there is no good way. {@code bends} takes x, z, the way before the bend and the turn. */
    private double[][] grow(double x, double z, double way, double longest, double least, long h, List<double[]> bends, TerrainEngine.Column c) {
        List<double[]> p = new ArrayList<>();
        p.add(new double[]{x, z});
        double gone = 0;
        for (int r = 0; gone < longest; r++) {
            double length = Math.min(330 + 480 * Hash.unit(Hash.mix(h + 300 + r)), Math.max(300, longest - gone)), most = least, turn = 0;
            for (int q = -3; q <= 3; q++) {
                // (A firm bend or none: many small ones would be a river.)
                double t = q == 0 ? 0 : Math.signum(q) * (0.18 + 0.26 * Math.abs(q)), v = promise(x, z, way + t, length, r == 0 && bends != null, c) - 6 * Math.abs(q);
                if (v > most) {
                    most = v;
                    turn = t;
                }
            }
            if (most == least) break;
            if (bends != null && r > 0 && turn != 0) bends.add(new double[]{x, z, way, turn});
            way += turn;
            int n = (int) Math.round(length / STEP);
            for (int k = 0; k < n; k++) {
                x += STEP * StrictMath.cos(way);
                z += STEP * StrictMath.sin(way);
                p.add(new double[]{x, z});
            }
            gone += n * STEP;
        }
        if (p.size() < 5) return null;
        // The bends are round, and between them it sways a little: a ruler was no glacier.
        int n = p.size();
        double[][] out = new double[2][n];
        for (int k = 0; k < n; k++) {
            double sum = 0;
            for (int q = -4; q <= 4; q++) {
                double[] b = p.get(Math.max(0, Math.min(n - 1, k + q)));
                double w = 5 - Math.abs(q);
                out[0][k] += w * b[0];
                out[1][k] += w * b[1];
                sum += w;
            }
            double x1 = out[0][k] /= sum, z1 = out[1][k] /= sum, much = 62 * MathUtil.smoothstep(0, 6, k);
            out[0][k] += much * rough.sample(x1 / 560 + 11.3, z1 / 560 - 27.9);
            out[1][k] += much * rough.sample(x1 / 560 - 45.1, z1 / 560 + 8.2);
        }
        return out;
    }

    private Line finish(double[][] line, double wide, double deep, boolean main, long h) {
        int n = line[0].length;
        double[] x = line[0], z = line[1], floor = new double[n], half = new double[n], wall = new double[n];
        double length = (n - 1) * (double) STEP, valley = Math.min(0.3 * length, main ? 260 + 320 * Hash.unit(Hash.mix(h + 5)) : 130 + 160 * Hash.unit(Hash.mix(h + 5)));
        double sill = Math.min(deep, 13 + 7 * Hash.unit(Hash.mix(h + 6))), x0 = 1e18, z0 = 1e18, x1 = -1e18, z1 = -1e18;
        for (int k = 0; k < n; k++) {
            double t = k * (double) STEP, left = length - t;
            // Shallow at the mouth, deepest inside, rising to the valley at the head.
            double d = (main ? MathUtil.lerp(MathUtil.smoothstep(180, 620, t), sill, deep) : deep) * MathUtil.smoothstep(valley, valley + 420, left);
            floor[k] = left > valley ? SEA - 1 - d : SEA + 1 + 0.03 * (valley - left);
            if (left <= valley + 420 && left > valley) floor[k] = Math.min(floor[k], MathUtil.lerp((left - valley) / 60, SEA + 1, SEA - 4));
            half[k] = wide * (1 + 0.22 * rough.sample(x[k] / 520, z[k] / 520)) * MathUtil.lerp(MathUtil.smoothstep(0, valley + 300, left), 0.45, 1) * (main ? 1 + 0.35 * MathUtil.smoothstep(300, 0, t) : 1);
            wall[k] = 1.0 + 0.45 * rough.sample(x[k] / 900 + 31.7, z[k] / 900 - 8.3);
            x0 = Math.min(x0, x[k]);
            x1 = Math.max(x1, x[k]);
            z0 = Math.min(z0, z[k]);
            z1 = Math.max(z1, z[k]);
        }
        return new Line(x, z, floor, half, wall, x0, z0, x1, z1);
    }

    /**
     * The ground at (x, z) with the fjords in it that reach there. {@code out.fjord} becomes how far the place lies from the water of
     * the nearest one, in blocks (negative on the water, 999 far away).
     */
    double cut(int x, int z, double land, Line[] near, TerrainEngine.Column out) {
        out.fjord = 999;
        double ground = land, wavy = Double.NaN, side = 0, shoulder = 0, ribs = 0, spikes = 0, shelf = 0, shelves = 0, apart = 24, cliff = 0;
        // Where a side valley comes out high in the wall, the wall is a cliff: its brook falls clear into the water.
        double sheer = 0;
        for (Line l : near) {
            if (l.floor[0] < SEA + 20) continue;
            for (int k = 0; k < 6; k++) {
                double vx = l.x[k + 1] - l.x[k], vz = l.z[k + 1] - l.z[k], t = MathUtil.clamp(((x - l.x[k]) * vx + (z - l.z[k]) * vz) / (vx * vx + vz * vz), 0, 1);
                sheer = Math.max(sheer, MathUtil.smoothstep(72, 34, Math.hypot(x - l.x[k] - t * vx, z - l.z[k] - t * vz)));
            }
        }
        for (Line l : near) {
            if (x < l.x0 - REACH || x > l.x1 + REACH || z < l.z0 - REACH || z > l.z1 + REACH) continue;
            // The lowest that any part of the line gives: the nearest part alone changes in a jump inside of a bend.
            for (int k = 0; k + 1 < l.x.length; k++) {
                double vx = l.x[k + 1] - l.x[k], vz = l.z[k + 1] - l.z[k], dx = x - l.x[k], dz = z - l.z[k];
                double t = MathUtil.clamp((dx * vx + dz * vz) / (vx * vx + vz * vz), 0, 1), ex = dx - t * vx, ez = dz - t * vz, d = ex * ex + ez * ez;
                if (d > REACH * REACH) continue;
                if (Double.isNaN(wavy)) {
                    // Spurs come forward and bays draw back, on each side in their own way; here the side is a cliff, there a slope that woods can hold on to.
                    side = rough.sample(x / 310.0 - 52.6, z / 310.0 + 17.4) + 0.3 * rough.sample(x / 120.0 + 9.9, z / 120.0 - 33.3);
                    // Ribs and gullies down the wall, and shelves across it: without them its steps ran side by side like combed hair.
                    ribs = 13 * rough.sample(x / 41.0 + 2.2, z / 41.0 - 88.1);
                    spikes = 6 * rough.sample(x / 17.0 - 14.7, z / 17.0 + 5.9) + 2.5 * rough.sample(x / 7.5 + 31.3, z / 7.5 + 12.2);
                    // (Either a cliff or a green slope, little between them: of middling steepness all of it was bare grey rock.)
                    cliff = MathUtil.smoothstep(-0.18, 0.24, side);
                    apart = 26 + 11 * rough.sample(x / 420.0 - 61.2, z / 420.0 + 12.7);
                    shelf = 0.9 * rough.sample(x / 170.0 - 7.7, z / 170.0 + 29.4);
                    shelves = 0.9 * MathUtil.smoothstep(-0.25, 0.25, rough.sample(x / 260.0 + 44.8, z / 260.0 + 3.6));
                    shoulder = 95 + 55 * rough.sample(x / 640.0 + 3.1, z / 640.0 + 62.8);
                    wavy = 36 * rough.sample(x / 330.0 + 25.5, z / 330.0 - 11.6) + 11 * rough.sample(x / 150.0 + 7.1, z / 150.0 - 3.9) + 5 * rough.sample(x / 47.0 - 21.3, z / 47.0 + 14.8) + 2 * rough.sample(x / 17.0, z / 17.0 + 40.2);
                }
                double plain = MathUtil.lerp(t, l.half[k], l.half[k + 1]), half = plain + wavy * Math.min(1, plain / 80), low = MathUtil.lerp(t, l.floor[k], l.floor[k + 1]), gap = Math.sqrt(d) - half, y;
                if (gap <= 0) {
                    // A trough: level in the middle, steep towards the sides, also under water.
                    double s = Math.sqrt(d) / half, foot = Math.max(low, SEA - 1);
                    y = low + (foot - low) * s * s * s * s;
                } else {
                    // The wall begins a little gently (fallen rock), stands, and leans back above.
                    double lean = 0.66 * MathUtil.lerp(t, l.wall[k], l.wall[k + 1]), high = 75 * cliff;
                    gap = Math.max(0, gap + (1 - 0.25 * sheer) * MathUtil.lerp(cliff, 0.3, 1) * (ribs + spikes * MathUtil.lerp(MathUtil.smoothstep(25, 60, gap), 1, 0.25)) * Math.min(1, gap / 34));
                    // (The cliff ends some way up, and from there the land goes on like the slopes beside it: else it ran on into the country as a rampart.)
                    double up = lean * (gap - 7 * (1 - Math.exp(-gap / 7))) + (high < 1 ? 0 : high * (1 - Math.exp(-1.9 * gap / high))) + 0.35 * Math.min(gap, 20);
                    // (By the water only: further back the slope is higher than it.)
                    if (sheer > 0) up = Math.max(up, sheer * 95 * (1 - Math.exp(-gap / 20)));
                    double w = up / apart + shelf, f = Math.floor(w), part = w - f;
                    up = Math.max(0, up + apart * shelves * MathUtil.lerp(cliff, 0.2, 1) * (1 - sheer) * MathUtil.smoothstep(4, 22, up) * (MathUtil.smoothstep(0.5, 0.95, part) - part));
                    // (Above the ice that filled it the land leans back: the shoulder. Far from the water the wall has to have met the land.)
                    if (up > shoulder) up = shoulder + 0.5 * (up - shoulder);
                    y = Math.max(low, SEA - 1) + up + 0.35 * MathUtil.smoothstep(SEA + 6, SEA + 34, low) * Math.min(0, ribs) * Math.min(1, gap / 34) + 0.011 * Math.max(0, gap - 130) * (gap - 130);
                }
                if (low < SEA - 1) out.fjord = Math.min(out.fjord, gap);
                if (y < ground + 10) ground = under(ground, y);
            }
        }
        return ground;
    }

    /** The lower of two heights, rounded where they meet: the rim of the wall is no knife. */
    private static double under(double a, double b) {
        double k = 1 - Math.min(1, Math.abs(a - b) / 10);
        return Math.min(a, b) - 10 * k * k / 4;
    }
}
